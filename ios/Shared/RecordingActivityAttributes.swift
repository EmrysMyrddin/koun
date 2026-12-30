import ActivityKit
import Foundation

/// The Live Activity shown while recording. `AudioRecordingIntent` requires one to record from the
/// background, and it is also the feedback on the Lock Screen and in the Dynamic Island.
struct RecordingActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var startedAt: Date
        /// Set when the recording stopped and is safe on the device.
        var savedAt: Date?
    }
}
