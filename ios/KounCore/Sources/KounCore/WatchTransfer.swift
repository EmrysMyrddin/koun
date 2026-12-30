import Foundation

/// The watch hands each recording to the iPhone with `WCSession.transferFile(_:metadata:)`, which the
/// system queues and delivers even if the iPhone app is not running. The iPhone then uploads it like
/// its own recordings.
public enum WatchTransfer {
    public static let idKey = "id"
    public static let recordedAtKey = "recorded_at"
    public static let utcOffsetKey = "utc_offset"
    public static let durationKey = "duration"

    public static func metadata(for capture: LocalCapture) -> [String: Any] {
        var metadata: [String: Any] = [
            idKey: capture.id.koun,
            recordedAtKey: capture.recordedAt.timeIntervalSince1970,
            utcOffsetKey: capture.utcOffset,
        ]
        if let duration = capture.duration { metadata[durationKey] = duration }
        return metadata
    }

    /// The capture described by `metadata`, as a pending iPhone capture.
    public static func capture(from metadata: [String: Any]?) -> LocalCapture? {
        guard let metadata,
              let id = (metadata[idKey] as? String).flatMap(UUID.init(uuidString:)),
              let recordedAt = metadata[recordedAtKey] as? TimeInterval,
              let utcOffset = metadata[utcOffsetKey] as? Int
        else { return nil }
        var capture = LocalCapture(
            id: id, recordedAt: Date(timeIntervalSince1970: recordedAt), utcOffset: utcOffset,
            origin: .watch, state: .pending
        )
        capture.duration = metadata[durationKey] as? TimeInterval
        return capture
    }
}
