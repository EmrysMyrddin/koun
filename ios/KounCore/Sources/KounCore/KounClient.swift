import Foundation

public enum KounError: LocalizedError, Sendable {
    case notConfigured
    case unauthorized
    /// The server's plain-text message, shown as is.
    case server(status: Int, message: String)
    case network(String)
    case invalidResponse

    public var errorDescription: String? {
        switch self {
        case .notConfigured: "Le serveur n'est pas configuré (Réglages)."
        case .unauthorized: "Clé API refusée."
        case .server(let status, let message): message.isEmpty ? "Erreur du serveur (\(status))." : message
        case .network(let message): message
        case .invalidResponse: "Réponse du serveur illisible."
        }
    }
}

/// Foreground requests to the koun API. Uploads go through `Uploader`, with a background session.
public struct KounClient: Sendable {
    public let config: ServerConfig
    private let session: URLSession

    public init(config: ServerConfig, session: URLSession = .shared) {
        self.config = config
        self.session = session
    }

    public func captures() async throws -> [Capture] {
        try await decode([Capture].self, request("api/captures"))
    }

    public func capture(_ id: UUID) async throws -> CaptureDetail {
        try await decode(CaptureDetail.self, request("api/captures/\(id.koun)"))
    }

    /// Downloads the recording into `directory` and returns the file.
    public func downloadAudio(_ id: UUID, to directory: URL) async throws -> URL {
        let (data, response) = try await send(request("api/captures/\(id.koun)/audio"))
        let mime = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Type") ?? ""
        let file = directory.appending(path: "\(id.koun).\(Self.fileExtension(mime: mime))")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try data.write(to: file, options: .atomic)
        return file
    }

    public func complete(item: Int) async throws {
        _ = try await send(request("api/items/\(item)/complete", json: "{}"))
    }

    public func cancel(item: Int) async throws {
        _ = try await send(request("api/items/\(item)/cancel", json: "{}"))
    }

    public func reopen(item: Int) async throws {
        _ = try await send(request("api/items/\(item)/reopen", json: "{}"))
    }

    /// "C'est réglé": clears the reviewer's question.
    public func clearQuestion(capture: UUID) async throws {
        _ = try await send(request("api/captures/\(capture.koun)/question", json: #"{"question": null}"#))
    }

    /// Deletes a capture whose processing failed, with its audio; the server refuses the others.
    public func delete(capture: UUID) async throws {
        _ = try await send(request("api/captures/\(capture.koun)", method: "DELETE"))
    }

    public func retry(capture: UUID) async throws {
        _ = try await send(request("api/captures/\(capture.koun)/retry", json: ""))
    }

    /// Writes to the reviewer about a capture: an answer to its question, a correction, a request. It reads
    /// it right away and replies.
    public func send(message text: String, capture: UUID) async throws {
        let body = try JSONEncoder().encode(["text": text])
        _ = try await send(request("api/captures/\(capture.koun)/messages", json: String(decoding: body, as: UTF8.self)))
    }

    public func now() async throws -> NowPlan {
        try await decode(NowPlan.self, request("api/now"))
    }

    /// Items dated between `from` and `to` included, active or done.
    public func items(from: Day, to: Day) async throws -> [ItemRecord] {
        let range = [URLQueryItem(name: "from", value: from.description), URLQueryItem(name: "to", value: to.description)]
        return try await decode([ItemRecord].self, request("api/items", query: range))
    }

    public func reviewer() async throws -> ReviewerStatus {
        try await decode(ReviewerStatus.self, request("api/reviewer"))
    }

    public func review(_ id: Int) async throws -> ReviewBatch {
        try await decode(ReviewBatch.self, request("api/reviews/\(id)"))
    }

    /// Reviews the waiting captures now instead of at the next batch.
    public func runReview() async throws {
        _ = try await send(request("api/reviews/run", json: ""))
    }

    /// What changes on the server, as it happens: the name of each event (`capture`, `item`, `review`,
    /// `resync`). Ends with an error when the connection drops; reconnecting is up to the caller.
    public func changes() -> AsyncThrowingStream<String, Error> {
        var events = request("api/events")
        events.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        // The server sends a keep-alive every 15 s.
        events.timeoutInterval = 45
        let request = events
        let session = session
        return AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let (bytes, response) = try await session.bytes(for: request)
                    switch (response as? HTTPURLResponse)?.statusCode {
                    case 200: break
                    case 401: throw KounError.unauthorized
                    case let status: throw KounError.server(status: status ?? 0, message: "")
                    }
                    for try await line in bytes.lines where line.hasPrefix("event:") {
                        continuation.yield(line.dropFirst(6).trimmingCharacters(in: .whitespaces))
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    // MARK: -

    private func request(_ path: String, query: [URLQueryItem] = [], json body: String? = nil, method: String? = nil) -> URLRequest {
        var request = URLRequest(url: config.url(path, query: query))
        request.setValue("Bearer \(config.apiKey)", forHTTPHeaderField: "Authorization")
        request.timeoutInterval = 20
        if let method { request.httpMethod = method }
        if let body {
            request.httpMethod = "POST"
            if !body.isEmpty {
                request.setValue("application/json", forHTTPHeaderField: "Content-Type")
                request.httpBody = Data(body.utf8)
            }
        }
        return request
    }

    private func send(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let data: Data, response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch let error as URLError {
            throw KounError.network(error.localizedDescription)
        }
        guard let http = response as? HTTPURLResponse else { throw KounError.invalidResponse }
        switch http.statusCode {
        case 200..<300: return (data, response)
        case 401: throw KounError.unauthorized
        default:
            let message = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
            throw KounError.server(status: http.statusCode, message: message)
        }
    }

    private func decode<T: Decodable>(_ type: T.Type, _ request: URLRequest) async throws -> T {
        let (data, _) = try await send(request)
        do {
            return try KounJSON.decoder().decode(type, from: data)
        } catch {
            throw KounError.invalidResponse
        }
    }

    static func fileExtension(mime: String) -> String {
        switch mime.split(separator: ";").first?.trimmingCharacters(in: .whitespaces) {
        case "audio/wav", "audio/x-wav", "audio/wave": "wav"
        case "audio/mpeg": "mp3"
        case "audio/ogg": "ogg"
        case "audio/webm": "webm"
        default: "m4a"
        }
    }
}

extension URLSession {
    /// Waits up to a minute for the network instead of failing at once. While iOS asks the user for
    /// local network access, it refuses the request that triggered the question (TN3179); with this
    /// session, the request goes through once they allow it.
    public static let waitingForNetwork: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.waitsForConnectivity = true
        configuration.timeoutIntervalForResource = 60
        return URLSession(configuration: configuration)
    }()
}

extension UUID {
    /// The form the server uses: lowercase, hyphenated.
    public var koun: String { uuidString.lowercased() }
}
