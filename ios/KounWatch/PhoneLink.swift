import Foundation
import KounCore
import WatchConnectivity

/// Hands recordings to the iPhone with `transferFile`: the system queues them, survives restarts, and
/// delivers them when the iPhone is reachable.
final class PhoneLink: NSObject, WCSessionDelegate, Sendable {
    static let shared = PhoneLink()

    func activate() {
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self
        WCSession.default.activate()
    }

    func send(_ capture: LocalCapture) {
        let session = WCSession.default
        guard session.activationState == .activated else { return }  // `resendPending` runs on activation
        let store = CaptureStore.standard
        guard store.hasAudio(capture.id) else { return }
        session.transferFile(store.audioURL(capture.id), metadata: WatchTransfer.metadata(for: capture))
    }

    /// Pending recordings without a transfer in progress (e.g. cancelled when the app was reinstalled).
    func resendPending() {
        let session = WCSession.default
        let inFlight = Set(session.outstandingFileTransfers.compactMap { $0.file.metadata?[WatchTransfer.idKey] as? String })
        for capture in CaptureStore.standard.all() where capture.state == .pending && !inFlight.contains(capture.id.koun) {
            send(capture)
        }
    }

    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: (any Error)?) {
        if let error { log.error("WCSession activation failed: \(error)") }
        guard activationState == .activated else { return }
        resendPending()
    }

    func session(_ session: WCSession, didFinish fileTransfer: WCSessionFileTransfer, error: (any Error)?) {
        guard let id = (fileTransfer.file.metadata?[WatchTransfer.idKey] as? String).flatMap(UUID.init(uuidString:)) else { return }
        if let error {
            log.error("Transfer of \(id.koun) failed: \(error)")
            return  // Still pending: sent again at the next activation.
        }
        DispatchQueue.main.async {
            MainActor.assumeIsolated { WatchRecorder.shared.delivered(id) }
        }
    }
}
