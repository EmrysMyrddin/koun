import Foundation

/// A capture as the device knows it, before and after the server confirmed it.
public struct LocalCapture: Codable, Hashable, Sendable, Identifiable {
    public enum State: String, Codable, Sendable {
        /// The microphone is writing `<id>.caf`. Found at launch, it means the app died while recording:
        /// the audio is recovered.
        case recording
        /// `<id>.m4a` is ready and waits for the server.
        case pending
        /// The server answered 200 or 201. The audio is kept a few days to be replayed offline.
        case confirmed
        /// The server refused it with a 4xx that retrying will not fix; `lastError` says why.
        case rejected
    }

    public enum Origin: String, Codable, Sendable {
        case phone, watch
    }

    public let id: UUID
    /// When the person started speaking, with the device's UTC offset at that moment.
    public let recordedAt: Date
    public let utcOffset: Int
    public var origin: Origin
    public var state: State
    public var duration: TimeInterval?
    public var attempts: Int = 0
    public var lastError: String?
    public var nextAttemptAt: Date?
    public var confirmedAt: Date?

    public init(id: UUID = UUID(), recordedAt: Date = .now, utcOffset: Int? = nil, origin: Origin, state: State) {
        self.id = id
        self.recordedAt = recordedAt
        self.utcOffset = utcOffset ?? TimeZone.current.secondsFromGMT(for: recordedAt)
        self.origin = origin
        self.state = state
    }

    /// The `recorded_at` field of the upload.
    public var recordedAtString: String { KounDates.rfc3339(recordedAt, utcOffset: utcOffset) }
}

/// Captures on disk, one JSON file per capture next to its audio:
/// `<directory>/<id>.json`, `<id>.m4a`, and `<id>.caf` while recording.
///
/// One file per capture: a write only ever touches the capture it is about, and is atomic.
public struct CaptureStore: Sendable {
    public let directory: URL

    public init(directory: URL) {
        self.directory = directory
    }

    /// `Application Support/captures`.
    public static var standard: CaptureStore {
        let support = URL.applicationSupportDirectory
        return CaptureStore(directory: support.appending(path: "captures", directoryHint: .isDirectory))
    }

    public func metadataURL(_ id: UUID) -> URL { directory.appending(path: "\(id.koun).json") }
    public func audioURL(_ id: UUID) -> URL { directory.appending(path: "\(id.koun).m4a") }
    public func recordingURL(_ id: UUID) -> URL { directory.appending(path: "\(id.koun).caf") }

    // Dates as seconds since 1970, which round-trips exactly.
    private static let encoder = {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        return encoder
    }()

    private static let decoder = {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return decoder
    }()

    public func all() -> [LocalCapture] {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        let decoder = Self.decoder
        return files
            .filter { $0.pathExtension == "json" }
            .compactMap { try? decoder.decode(LocalCapture.self, from: Data(contentsOf: $0)) }
            .sorted { $0.recordedAt > $1.recordedAt }
    }

    public func get(_ id: UUID) -> LocalCapture? {
        guard let data = try? Data(contentsOf: metadataURL(id)) else { return nil }
        return try? Self.decoder.decode(LocalCapture.self, from: data)
    }

    public func save(_ capture: LocalCapture) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Self.encoder.encode(capture).write(to: metadataURL(capture.id), options: .atomic)
    }

    public func hasAudio(_ id: UUID) -> Bool {
        FileManager.default.fileExists(atPath: audioURL(id).path)
    }

    public func delete(_ id: UUID) {
        for url in [audioURL(id), recordingURL(id), metadataURL(id)] {
            try? FileManager.default.removeItem(at: url)
        }
    }

    /// Forgets captures the server confirmed more than `age` ago (7 days by default).
    public func purgeConfirmed(olderThan age: TimeInterval = 7 * 24 * 3600, now: Date = .now) {
        for capture in all() where capture.state == .confirmed {
            if let confirmedAt = capture.confirmedAt, now.timeIntervalSince(confirmedAt) > age {
                delete(capture.id)
            }
        }
    }
}
