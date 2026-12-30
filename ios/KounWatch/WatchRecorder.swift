import AVFAudio
import KounCore
import Observation
import WatchKit
import os

let log = Logger(subsystem: "koun", category: "watch")

/// Records on the watch, the same way as on the iPhone (`<id>.caf`, then `<id>.m4a`), then hands the
/// recording to the iPhone, which uploads it.
@MainActor @Observable
final class WatchRecorder {
    static let shared = WatchRecorder()

    let store = CaptureStore.standard
    private(set) var capture: LocalCapture?
    private(set) var captures: [LocalCapture] = []
    private(set) var error: String?
    @ObservationIgnored private var recorder: AVAudioRecorder?

    var isRecording: Bool { capture != nil }
    var waiting: Int { captures.filter { $0.state == .pending || $0.state == .recording }.count }

    private init() {
        reload()
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { notification in
            let type = (notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt)
                .flatMap(AVAudioSession.InterruptionType.init(rawValue:))
            guard type == .began else { return }
            Task { @MainActor in await WatchRecorder.shared.stop() }
        }
    }

    func reload() {
        captures = store.all()
    }

    func toggle() async {
        if isRecording {
            await stop()
        } else {
            await start()
        }
    }

    func start() async {
        guard !isRecording else { return }
        error = nil
        guard await AVAudioApplication.requestRecordPermission() else {
            error = "Autorisez le micro dans Réglages > Confidentialité > Micro."
            return
        }
        let capture = LocalCapture(origin: .watch, state: .recording)
        do {
            try store.save(capture)
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            let recorder = try AVAudioRecorder(url: store.recordingURL(capture.id), settings: AudioFiles.recordingSettings)
            guard recorder.record() else { throw CocoaError(.fileWriteUnknown) }
            self.recorder = recorder
            self.capture = capture
            WKInterfaceDevice.current().play(.start)
        } catch {
            log.error("Recording failed to start: \(error)")
            store.delete(capture.id)
            try? AVAudioSession.sharedInstance().setActive(false)
            self.error = "L'enregistrement n'a pas pu démarrer."
        }
        reload()
    }

    func stop() async {
        guard let capture, let recorder else { return }
        let duration = recorder.currentTime
        recorder.stop()
        self.recorder = nil
        self.capture = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)

        if duration < 1 {
            store.delete(capture.id)
            WKInterfaceDevice.current().play(.failure)
        } else {
            WKInterfaceDevice.current().play(.success)
            await finish(capture)
        }
        reload()
    }

    /// Recordings a crash interrupted, compressed now.
    func recoverInterrupted() async {
        for capture in store.all() where capture.state == .recording && capture.id != self.capture?.id {
            if FileManager.default.fileExists(atPath: store.recordingURL(capture.id).path) {
                await finish(capture)
            } else {
                store.delete(capture.id)
            }
        }
        store.purgeConfirmed(olderThan: 24 * 3600)
        reload()
    }

    private func finish(_ capture: LocalCapture) async {
        let store = store
        let id = capture.id
        do {
            let duration = try await Task.detached(priority: .userInitiated) {
                try AudioFiles.encode(store.recordingURL(id), to: store.audioURL(id))
            }.value
            var capture = capture
            capture.duration = duration
            capture.state = .pending
            try store.save(capture)
            try? FileManager.default.removeItem(at: store.recordingURL(id))
            PhoneLink.shared.send(capture)
        } catch {
            log.error("Compressing \(id.koun) failed: \(error)")
        }
        reload()
    }

    /// The iPhone has the recording: the watch can forget it (after a day, to show it was delivered).
    func delivered(_ id: UUID) {
        guard var capture = store.get(id) else { return }
        capture.state = .confirmed
        capture.confirmedAt = .now
        try? store.save(capture)
        try? FileManager.default.removeItem(at: store.audioURL(id))
        reload()
    }
}
