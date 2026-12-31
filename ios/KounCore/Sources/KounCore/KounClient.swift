import Foundation
import HTTPTypes
import OpenAPIRuntime
import OpenAPIURLSession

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

/// Foreground requests to the koun API, through the client generated from server/openapi.json. Uploads
/// go through `Uploader`, with a background session; the live updates and the audio are plain requests.
public struct KounClient: Sendable {
    public let config: ServerConfig
    private let session: URLSession
    private let client: Client

    public init(config: ServerConfig, session: URLSession = .koun) {
        self.init(config: config, session: session, transport: URLSessionTransport(configuration: .init(session: session)))
    }

    /// `transport` stands in for the server in the tests.
    init(config: ServerConfig, session: URLSession = .koun, transport: some ClientTransport) {
        self.config = config
        self.session = session
        client = Client(
            serverURL: config.baseURL, configuration: .init(dateTranscoder: KounDateTranscoder()),
            transport: transport, middlewares: [KounMiddleware(apiKey: config.apiKey)]
        )
    }

    public func captures() async throws -> [Capture] {
        try await call { try await $0.listCaptures().ok.body.json.map(Capture.init) }
    }

    public func capture(_ id: UUID) async throws -> CaptureDetail {
        try await call { try CaptureDetail(try await $0.getCapture(path: .init(id: id.koun)).ok.body.json) }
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
        try await call { _ = try await $0.completeItem(path: .init(id: Int64(item)), body: .json(.init())).ok }
    }

    public func cancel(item: Int) async throws {
        try await call { _ = try await $0.cancelItem(path: .init(id: Int64(item)), body: .json(.init())).ok }
    }

    public func reopen(item: Int) async throws {
        try await call { _ = try await $0.reopenItem(path: .init(id: Int64(item)), body: .json(.init())).ok }
    }

    /// "C'est réglé": clears the reviewer's question.
    public func clearQuestion(capture: UUID) async throws {
        try await call {
            _ = try await $0.setQuestion(path: .init(id: capture.koun), body: .json(.init(question: nil))).noContent
        }
    }

    /// Deletes a capture whose processing failed, with its audio; the server refuses the others.
    public func delete(capture: UUID) async throws {
        try await call { _ = try await $0.deleteCapture(path: .init(id: capture.koun)).noContent }
    }

    public func retry(capture: UUID) async throws {
        try await call { _ = try await $0.retryCapture(path: .init(id: capture.koun)).accepted }
    }

    /// Writes to the reviewer about a capture: an answer to its question, a correction, a request. It reads
    /// it right away and replies.
    public func send(message text: String, capture: UUID) async throws {
        try await call {
            _ = try await $0.sendMessage(path: .init(id: capture.koun), body: .json(.init(text: text))).accepted
        }
    }

    public func now() async throws -> NowPlan {
        try await call { try NowPlan(try await $0.getNow().ok.body.json) }
    }

    /// Items dated between `from` and `to` included, active or done.
    public func items(from: Day, to: Day) async throws -> [ItemRecord] {
        try await call {
            try await $0.listItems(query: .init(from: from.description, to: to.description)).ok.body.json
                .map(ItemRecord.init)
        }
    }

    public func reviewer() async throws -> ReviewerStatus {
        try await call { ReviewerStatus(try await $0.getReviewer().ok.body.json) }
    }

    public func review(_ id: Int) async throws -> ReviewBatch {
        try await call { try ReviewBatch(try await $0.getReview(path: .init(id: Int64(id))).ok.body.json) }
    }

    /// Reviews the waiting captures now instead of at the next batch.
    public func runReview() async throws {
        try await call { _ = try await $0.runReview().accepted }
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

    /// Runs a call of the generated client, with its failures as `KounError`.
    private func call<T>(_ operation: (Client) async throws -> T) async throws -> T {
        do {
            return try await operation(client)
        } catch let error as ClientError {
            switch error.underlyingError {
            case let error as KounError: throw error
            case let error as URLError: throw KounError.network(error.localizedDescription)
            default: throw KounError.invalidResponse
            }
        } catch let error as KounError {
            throw error
        } catch {
            throw KounError.invalidResponse
        }
    }

    private func request(_ path: String) -> URLRequest {
        var request = URLRequest(url: config.url(path))
        request.setValue("Bearer \(config.apiKey)", forHTTPHeaderField: "Authorization")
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

/// Adds the key, and turns any answer but a success into a `KounError` with the server's message: the
/// schema's error statuses all have a plain-text body, except 401, whose body is empty.
private struct KounMiddleware: ClientMiddleware {
    let apiKey: String

    func intercept(
        _ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String,
        next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
    ) async throws -> (HTTPResponse, HTTPBody?) {
        var request = request
        request.headerFields[.authorization] = "Bearer \(apiKey)"
        let (response, body) = try await next(request, body, baseURL)
        switch response.status.code {
        case 200..<300: return (response, body)
        case 401: throw KounError.unauthorized
        case let status:
            var message = ""
            if let body { message = try await String(collecting: body, upTo: 1 << 20) }
            throw KounError.server(status: status, message: message.trimmingCharacters(in: .whitespacesAndNewlines))
        }
    }
}

extension URLSession {
    /// Fails a request that gets no answer for 20 s.
    public static let koun: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 20
        return URLSession(configuration: configuration)
    }()

    /// Waits up to a minute for the network instead of failing at once. While iOS asks the user for
    /// local network access, it refuses the request that triggered the question (TN3179); with this
    /// session, the request goes through once they allow it.
    public static let waitingForNetwork: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.waitsForConnectivity = true
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 60
        return URLSession(configuration: configuration)
    }()
}

extension UUID {
    /// The form the server uses: lowercase, hyphenated.
    public var koun: String { uuidString.lowercased() }
}
