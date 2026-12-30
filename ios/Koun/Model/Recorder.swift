import ActivityKit
import AVFAudio
import KounCore
import Observation
import UIKit

enum RecorderError: LocalizedError {
    case microphoneDenied
    case liveActivitiesDisabled
    /// Recording cannot start from the background (permission to ask, refused by the system…).
    case needsForeground
    case failed(String)

    var errorDescription: String? {
        switch self {
        case .microphoneDenied: "Koun n'a pas accès au micro. Autorisez-le dans Réglages > Koun."
        case .liveActivitiesDisabled: "Activez les Activités en direct pour Koun (Réglages > Koun) pour enregistrer sans ouvrir l'app."
        case .needsForeground: "Ouvrez Koun pour enregistrer."
        case .failed(let message): "L'enregistrement n'a pas pu démarrer : \(message)"
        }
    }
}

/// Records one capture at a time.
///
/// The audio goes to `<id>.caf` (uncompressed, readable even if the app dies), and becomes `<id>.m4a`
/// when the recording stops. The capture's metadata is written before the first sample, so a recording
/// can always be found again: `recoverInterrupted()` finishes the ones a crash left behind.
@MainActor @Observable
final class Recorder: NSObject, AVAudioRecorderDelegate {
    static let shared = Recorder()

    private(set) var capture: LocalCapture?
    /// Feedback after stopping: incremented each time, with the message to show.
    private(set) var stopCount = 0
    private(set) var stopMessage = ""

    @ObservationIgnored private var recorder: AVAudioRecorder?
    @ObservationIgnored private var activity: Activity<RecordingActivityAttributes>?
    private let library = CaptureLibrary.shared

    var isRecording: Bool { capture != nil }

    private override init() {
        super.init()
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { notification in
            let type = (notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt)
                .flatMap(AVAudioSession.InterruptionType.init(rawValue:))
            guard type == .began else { return }
            // A call: keep what was recorded.
            Task { @MainActor in await Recorder.shared.stop() }
        }
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main
        ) { _ in
            Task { @MainActor in await Recorder.shared.stop() }
        }
    }

    /// The input level, 0…1, for the UI.
    func level() -> Float {
        guard let recorder else { return 0 }
        recorder.updateMeters()
        return max(0, min(1, (recorder.averagePower(forChannel: 0) + 50) / 50))
    }

    func toggle() async throws {
        if isRecording {
            await stop()
        } else {
            try await start(fromIntent: false)
        }
    }

    /// `fromIntent`: started by `ToggleCaptureIntent`, possibly with the app in the background. The system
    /// then requires a Live Activity for as long as the audio session is active.
    func start(fromIntent: Bool) async throws {
        guard !isRecording else { return }
        let inForeground = UIApplication.shared.applicationState == .active

        switch AVAudioApplication.shared.recordPermission {
        case .granted:
            break
        case .undetermined:
            guard inForeground else { throw RecorderError.needsForeground }
            guard await AVAudioApplication.requestRecordPermission() else { throw RecorderError.microphoneDenied }
        default:
            throw RecorderError.microphoneDenied
        }
        if fromIntent && !ActivityAuthorizationInfo().areActivitiesEnabled {
            throw RecorderError.liveActivitiesDisabled
        }

        let capture = LocalCapture(origin: .phone, state: .recording)
        library.update(capture)
        activity = startActivity(startedAt: capture.recordedAt)
        if fromIntent && activity == nil {
            library.delete(capture.id)
            throw RecorderError.needsForeground
        }

        do {
            let session = AVAudioSession.sharedInstance()
            // In the background, the session must mix with others to be allowed to start.
            let options: AVAudioSession.CategoryOptions = inForeground ? [.allowBluetoothHFP] : [.allowBluetoothHFP, .mixWithOthers]
            try session.setCategory(.playAndRecord, mode: .default, options: options)
            try session.setActive(true)
            let recorder = try AVAudioRecorder(url: library.store.recordingURL(capture.id), settings: AudioFiles.recordingSettings)
            recorder.delegate = self
            recorder.isMeteringEnabled = true
            guard recorder.record() else { throw RecorderError.failed("le micro n'a pas démarré") }
            self.recorder = recorder
            self.capture = capture
        } catch {
            log.error("Recording failed to start: \(error)")
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            await endActivity(saved: false)
            library.delete(capture.id)
            if !inForeground { throw RecorderError.needsForeground }
            throw (error as? RecorderError) ?? RecorderError.failed(error.localizedDescription)
        }
    }

    /// Stops, then compresses and queues the upload. The audio is safe on disk as soon as this returns
    /// from its first step, before the compression, so the feedback comes immediately.
    func stop() async {
        guard let capture, let recorder else { return }
        let backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "koun.save")

        let duration = recorder.currentTime
        recorder.stop()
        self.recorder = nil
        self.capture = nil
        // The session goes before the Live Activity: an `AudioRecordingIntent` must not end with an
        // active session and no Live Activity.
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)

        let tooShort = duration < 1
        await endActivity(saved: !tooShort)
        stopMessage = tooShort ? "Trop court, rien n'est gardé" : "Enregistré"
        stopCount += 1

        if tooShort {
            library.delete(capture.id)
        } else {
            await finish(capture)
        }
        UIApplication.shared.endBackgroundTask(backgroundTask)
    }

    /// Captures a crash or a kill interrupted while recording or compressing: their audio is on disk.
    func recoverInterrupted() async {
        let store = library.store
        for capture in library.local where capture.state == .recording && capture.id != self.capture?.id {
            if FileManager.default.fileExists(atPath: store.recordingURL(capture.id).path) {
                log.info("Recovering interrupted recording \(capture.id.koun)")
                await finish(capture)
            } else if store.hasAudio(capture.id) {
                var capture = capture
                capture.state = .pending
                library.update(capture)
            } else {
                library.delete(capture.id)
            }
        }
        // A Live Activity left over by a previous run.
        if !isRecording {
            for activity in Activity<RecordingActivityAttributes>.activities {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
    }

    private func finish(_ capture: LocalCapture) async {
        let store = library.store
        let id = capture.id
        do {
            let duration = try await Task.detached(priority: .userInitiated) {
                try AudioFiles.encode(store.recordingURL(id), to: store.audioURL(id))
            }.value
            var capture = capture
            capture.duration = duration
            capture.state = .pending
            library.update(capture)
            try? FileManager.default.removeItem(at: store.recordingURL(id))
            await Uploader.shared.sync(now: true)
        } catch {
            // Stays `recording`: the next launch tries again, and the raw audio is kept.
            log.error("Compressing \(id.koun) failed: \(error)")
        }
    }

    private func startActivity(startedAt: Date) -> Activity<RecordingActivityAttributes>? {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return nil }
        do {
            return try Activity.request(
                attributes: RecordingActivityAttributes(),
                content: ActivityContent(state: .init(startedAt: startedAt), staleDate: nil)
            )
        } catch {
            log.error("Live Activity failed: \(error)")
            return nil
        }
    }

    private func endActivity(saved: Bool) async {
        guard let current = activity else { return }
        self.activity = nil
        // No longer referenced by `self`: handing it to ActivityKit cannot race.
        nonisolated(unsafe) let activity = current
        var state = activity.content.state
        state.savedAt = saved ? .now : nil
        await activity.end(
            ActivityContent(state: state, staleDate: nil),
            dismissalPolicy: saved ? .after(.now + 4) : .immediate
        )
    }

    nonisolated func audioRecorderEncodeErrorDidOccur(_ recorder: AVAudioRecorder, error: (any Error)?) {
        Task { @MainActor in await Recorder.shared.stop() }
    }
}
