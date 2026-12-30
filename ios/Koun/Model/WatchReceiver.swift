import Foundation
import KounCore
import WatchConnectivity

/// Receives the watch's recordings (`WatchTransfer`) and queues them like the phone's own.
final class WatchReceiver: NSObject, WCSessionDelegate, Sendable {
    static let shared = WatchReceiver()

    func activate() {
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self
        WCSession.default.activate()
    }

    func session(_ session: WCSession, didReceive file: WCSessionFile) {
        // The file is deleted when this method returns: move it now.
        guard let capture = WatchTransfer.capture(from: file.metadata) else {
            log.error("Watch file without valid metadata: \(String(describing: file.metadata))")
            return
        }
        let store = CaptureStore.standard
        if store.get(capture.id) == nil || !store.hasAudio(capture.id) {
            do {
                try FileManager.default.createDirectory(at: store.directory, withIntermediateDirectories: true)
                try? FileManager.default.removeItem(at: store.audioURL(capture.id))
                try FileManager.default.moveItem(at: file.fileURL, to: store.audioURL(capture.id))
                try store.save(capture)
            } catch {
                log.error("Receiving watch capture \(capture.id.koun) failed: \(error)")
                return
            }
        }
        DispatchQueue.main.async {
            MainActor.assumeIsolated {
                CaptureLibrary.shared.reloadLocal()
                Task { await Uploader.shared.sync(now: true) }
            }
        }
    }

    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: (any Error)?) {
        if let error { log.error("WCSession activation failed: \(error)") }
    }

    func sessionDidBecomeInactive(_ session: WCSession) {}

    func sessionDidDeactivate(_ session: WCSession) {
        // The user switched to another watch.
        WCSession.default.activate()
    }
}
