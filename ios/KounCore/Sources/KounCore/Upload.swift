import Foundation

/// `POST /api/captures`, prepared for a background `URLSession`, which only uploads from files.
public enum CaptureUpload {
    /// Writes the multipart body (`id`, `recorded_at`, `audio`) to `body` and returns the request to
    /// send it with.
    public static func prepare(_ capture: LocalCapture, audio: URL, body: URL, config: ServerConfig) throws -> URLRequest {
        let boundary = "koun-\(UUID().koun)"
        try writeBody(capture, audio: audio, to: body, boundary: boundary)

        var request = URLRequest(url: config.url("api/captures"))
        request.httpMethod = "POST"
        request.setValue("Bearer \(config.apiKey)", forHTTPHeaderField: "Authorization")
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        return request
    }

    static func writeBody(_ capture: LocalCapture, audio: URL, to body: URL, boundary: String) throws {
        let manager = FileManager.default
        try manager.createDirectory(at: body.deletingLastPathComponent(), withIntermediateDirectories: true)
        manager.createFile(atPath: body.path, contents: nil)
        let output = try FileHandle(forWritingTo: body)
        defer { try? output.close() }

        func field(_ name: String, _ value: String) -> String {
            "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n"
        }
        let head = field("id", capture.id.koun)
            + field("recorded_at", capture.recordedAtString)
            + "--\(boundary)\r\n"
            + "Content-Disposition: form-data; name=\"audio\"; filename=\"\(capture.id.koun).m4a\"\r\n"
            + "Content-Type: audio/mp4\r\n\r\n"
        try output.write(contentsOf: Data(head.utf8))

        let input = try FileHandle(forReadingFrom: audio)
        defer { try? input.close() }
        while let chunk = try input.read(upToCount: 1 << 20), !chunk.isEmpty {
            try output.write(contentsOf: chunk)
        }
        try output.write(contentsOf: Data("\r\n--\(boundary)--\r\n".utf8))
    }
}

public enum UploadOutcome: Equatable, Sendable {
    /// 201 (new) or 200 (already known): the server has it.
    case confirmed
    /// Worth trying again later: network, 5xx, 401 (key being fixed), 408, 429.
    case retry(String)
    /// A 4xx that will fail the same way every time.
    case rejected(String)

    /// `error` is the task's error, if any, for a task that got no response.
    public static func classify(status: Int?, body: Data?, error: URLError?) -> UploadOutcome {
        guard let status else {
            return .retry(error?.localizedDescription ?? "Pas de réponse du serveur.")
        }
        let message = body.map { String(decoding: $0, as: UTF8.self) }?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        switch status {
        case 200, 201: return .confirmed
        case 401: return .retry("Clé API refusée.")
        case 408, 429: return .retry(message.isEmpty ? "Serveur occupé (\(status))." : message)
        case 400..<500: return .rejected(message.isEmpty ? "Refusé par le serveur (\(status))." : message)
        default: return .retry(message.isEmpty ? "Erreur du serveur (\(status))." : message)
        }
    }
}

public enum UploadBackoff {
    /// 30 s, 1 min, 2 min… up to 1 h.
    public static func delay(afterAttempts attempts: Int) -> TimeInterval {
        let exponent = min(max(attempts - 1, 0), 7)
        return min(30 * pow(2, Double(exponent)), 3600)
    }
}
