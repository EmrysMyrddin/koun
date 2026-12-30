import Foundation
import KounCore
import Network
import Observation
import Synchronization

/// Sends pending captures with a background `URLSession`, so uploads go on after the app is closed and
/// wait for the network when there is none.
///
/// Invariant: every pending capture has one upload task. `sync` restores it (launch, foreground, network
/// back, background refresh); a failed attempt schedules the next one itself, later (`earliestBeginDate`).
/// The server is idempotent on the capture id, so a duplicate upload is harmless.
@MainActor @Observable
final class Uploader {
    static let shared = Uploader()

    /// Captures whose bytes are going out right now ("Envoi…").
    private(set) var sending: Set<UUID> = []
    @ObservationIgnored var backgroundEventsCompletion: (() -> Void)?

    @ObservationIgnored private let session: URLSession
    @ObservationIgnored private let monitor = NWPathMonitor()
    @ObservationIgnored private var syncing = false
    @ObservationIgnored private var syncAgain = false
    private let library = CaptureLibrary.shared
    private let bodies = URL.applicationSupportDirectory.appending(path: "uploads", directoryHint: .isDirectory)

    private init() {
        let configuration = URLSessionConfiguration.background(
            withIdentifier: (Bundle.main.bundleIdentifier ?? "koun") + ".uploads"
        )
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        session = URLSession(configuration: configuration, delegate: UploadDelegate(), delegateQueue: nil)
    }

    func start() {
        monitor.pathUpdateHandler = { path in
            guard path.status == .satisfied else { return }
            Task { @MainActor in await Uploader.shared.sync(now: true) }
        }
        monitor.start(queue: .main)
    }

    /// Makes sure every pending capture has an upload task. With `now`, attempts waiting out a back-off
    /// start again immediately.
    func sync(now: Bool) async {
        guard !syncing else {
            syncAgain = true
            return
        }
        syncing = true
        defer { syncing = false }

        repeat {
            syncAgain = false
            let tasks = await session.allTasks.filter { $0.state == .running || $0.state == .suspended }
            let scheduled = Dictionary(
                tasks.compactMap { task in task.captureID.map { ($0, task) } },
                uniquingKeysWith: { first, _ in first }
            )
            guard let config = library.config else { return }

            for capture in library.local where capture.state == .pending {
                if let task = scheduled[capture.id] {
                    guard now, let begin = task.earliestBeginDate, begin > .now else { continue }
                    task.cancel()
                }
                schedule(capture, config: config, at: now ? nil : capture.nextAttemptAt)
            }
            purgeBodies()
        } while syncAgain
    }

    /// The server URL or the key changed: tasks already scheduled carry the old ones.
    func restart() async {
        for task in await session.allTasks {
            task.cancel()
        }
        await sync(now: true)
    }

    private func schedule(_ capture: LocalCapture, config: ServerConfig, at date: Date?) {
        let store = library.store
        guard store.hasAudio(capture.id) else {
            var capture = capture
            capture.state = .rejected
            capture.lastError = "Le fichier audio est introuvable."
            library.update(capture)
            return
        }
        do {
            let body = bodyURL(capture.id)
            let request = try CaptureUpload.prepare(capture, audio: store.audioURL(capture.id), body: body, config: config)
            let task = session.uploadTask(with: request, fromFile: body)
            task.taskDescription = capture.id.koun
            if let date, date > .now { task.earliestBeginDate = date }
            task.resume()
        } catch {
            log.error("Preparing the upload of \(capture.id.koun) failed: \(error)")
        }
    }

    fileprivate func didSend(_ id: UUID) {
        sending.insert(id)
    }

    fileprivate func didComplete(_ id: UUID, status: Int?, body: Data?, error: URLError?) {
        if error?.code == .cancelled { return }
        sending.remove(id)
        // Already confirmed by an earlier upload of the same capture, or deleted.
        guard var capture = library.local.first(where: { $0.id == id }), capture.state == .pending else { return }

        switch UploadOutcome.classify(status: status, body: body, error: error) {
        case .confirmed:
            capture.state = .confirmed
            capture.confirmedAt = .now
            capture.lastError = nil
            capture.nextAttemptAt = nil
            library.update(capture)
            if let body, let server = try? KounJSON.decoder().decode(Capture.self, from: body) {
                library.merge(server)
            }
            try? FileManager.default.removeItem(at: bodyURL(id))
        case .retry(let message):
            capture.attempts += 1
            capture.lastError = message
            capture.nextAttemptAt = .now + UploadBackoff.delay(afterAttempts: capture.attempts)
            library.update(capture)
            if let config = library.config {
                schedule(capture, config: config, at: capture.nextAttemptAt)
            }
        case .rejected(let message):
            capture.state = .rejected
            capture.lastError = message
            library.update(capture)
            try? FileManager.default.removeItem(at: bodyURL(id))
        }
    }

    fileprivate func didFinishBackgroundEvents() {
        backgroundEventsCompletion?()
        backgroundEventsCompletion = nil
    }

    /// Sends a rejected capture again, e.g. after the server was fixed.
    func resend(_ id: UUID) async {
        guard var capture = library.local.first(where: { $0.id == id }) else { return }
        capture.state = .pending
        capture.attempts = 0
        capture.lastError = nil
        capture.nextAttemptAt = nil
        library.update(capture)
        await sync(now: true)
    }

    private func bodyURL(_ id: UUID) -> URL {
        bodies.appending(path: "\(id.koun).multipart")
    }

    /// Bodies of captures that are no longer pending.
    private func purgeBodies() {
        let pending = Set(library.local.filter { $0.state == .pending }.map(\.id.koun))
        let files = (try? FileManager.default.contentsOfDirectory(at: bodies, includingPropertiesForKeys: nil)) ?? []
        for file in files where !pending.contains(file.deletingPathExtension().lastPathComponent) {
            try? FileManager.default.removeItem(at: file)
        }
    }
}

extension URLSessionTask {
    fileprivate var captureID: UUID? { taskDescription.flatMap(UUID.init(uuidString:)) }
}

/// Receives the session's events on its own queue and hands them to the main actor, in order.
private final class UploadDelegate: NSObject, URLSessionDataDelegate, Sendable {
    private let responses = Mutex<[Int: Data]>([:])

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        responses.withLock { $0[dataTask.taskIdentifier, default: Data()].append(data) }
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64
    ) {
        guard let id = task.captureID else { return }
        DispatchQueue.main.async {
            MainActor.assumeIsolated { Uploader.shared.didSend(id) }
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        let body = responses.withLock { $0.removeValue(forKey: task.taskIdentifier) }
        guard let id = task.captureID else { return }
        let status = (task.response as? HTTPURLResponse)?.statusCode
        let urlError = error.map { ($0 as? URLError) ?? URLError(.unknown) }
        DispatchQueue.main.async {
            MainActor.assumeIsolated {
                Uploader.shared.didComplete(id, status: status, body: body, error: urlError)
            }
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        DispatchQueue.main.async {
            MainActor.assumeIsolated { Uploader.shared.didFinishBackgroundEvents() }
        }
    }
}
