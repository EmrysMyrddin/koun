import AVFAudio
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing
@testable import KounCore

@Suite struct DatesTests {
    @Test func formatsRecordedAtWithOffset() {
        let date = Date(timeIntervalSince1970: 1_798_497_000)  // 2026-12-28T22:30:00Z
        #expect(KounDates.rfc3339(date, utcOffset: 3600) == "2026-12-28T23:30:00+01:00")
        #expect(KounDates.rfc3339(date, utcOffset: 0) == "2026-12-28T22:30:00Z")
    }

    @Test func parsesServerTimestamps() throws {
        let nanos = try #require(KounDates.parse("2026-12-28T22:28:09.377997246Z"))
        #expect(abs(nanos.timeIntervalSince1970 - 1_798_496_889.377997) < 0.001)
        let offset = try #require(KounDates.parse("2026-12-28T23:30:00+01:00"))
        #expect(offset.timeIntervalSince1970 == 1_798_497_000)
        #expect(KounDates.parse("hier") == nil)
    }

    @Test func transcodesDatesForTheGeneratedClient() throws {
        let transcoder = KounDateTranscoder(timeZone: TimeZone(identifier: "Europe/Paris")!)
        let nanos = try transcoder.decode("2026-12-28T22:28:09.377997246Z")
        #expect(abs(nanos.timeIntervalSince1970 - 1_798_496_889.377997) < 0.001)
        #expect(try transcoder.decode("2026-12-28T23:30:00+01:00").timeIntervalSince1970 == 1_798_497_000)
        #expect(try transcoder.encode(Date(timeIntervalSince1970: 1_798_497_000)) == "2026-12-28T23:30:00+01:00")
        #expect(try transcoder.encode(Date(timeIntervalSince1970: 1_783_200_000)) == "2026-07-04T23:20:00+02:00")
        #expect(throws: DecodingError.self) { try transcoder.decode("hier") }
    }

    @Test func readsItemDates() {
        #expect(KounDates.itemDate("vendredi 2027-01-01") == DateComponents(year: 2027, month: 1, day: 1))
        #expect(KounDates.itemDate("vendredi 2027-01-01 13:30")
            == DateComponents(year: 2027, month: 1, day: 1, hour: 13, minute: 30))
        #expect(KounDates.displayItemDate("vendredi 2027-01-01 13:30") == "ven. 1 janv. à 13:30")
        #expect(KounDates.displayItemDate("lundi 2027-01-04", time: "09:05") == "lun. 4 janv. à 09:05")
        #expect(KounDates.displayItemDate("n'importe quoi") == "n'importe quoi")
        #expect(KounDates.itemDay("vendredi 2027-01-01 13:30")! == (Day(year: 2027, month: 1, day: 1), "13:30"))
        #expect(KounDates.itemDay("lundi 2027-01-04")?.time == nil)
    }
}

@Suite struct ModelTests {
    @Test func decodesCaptureDetail() async throws {
        let json = """
        {
          "id": "58925cdd-1c5e-4a22-98b5-785da604a823",
          "recorded_at": "2026-12-28T23:30:00+01:00",
          "received_at": "2026-12-28T22:28:09.377997246Z",
          "audio_mime": "audio/mp4",
          "status": "needs_review",
          "transcript": "Rappelle-moi demain.",
          "error": null,
          "review_id": 6,
          "question": "Quel médecin ?",
          "items": [{
            "id": 72, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823", "kind": "reminder",
            "item": {"type": "reminder", "excerpt": "préviens-moi", "title": "Rappel médecin",
                     "at": "vendredi 2027-01-01 13:30", "insistence": "normal", "doubt": null},
            "doubt": null, "state": "active", "user_locked": false, "task_ref": null,
            "due_date": "2027-01-01", "due_time": "13:30",
            "created_at": "2026-12-28T18:00:22.073416498Z", "updated_at": "2026-12-28T18:00:22.073416498Z"
          }, {
            "id": 73, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823", "kind": "hologram",
            "item": {"type": "hologram", "excerpt": "plus tard", "title": "Plus tard", "doubt": null, "depth": 3},
            "doubt": "?", "state": "done", "user_locked": true, "task_ref": "KOU-2",
            "due_date": null, "due_time": null,
            "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z"
          }],
          "changes": [{"id": 7, "item_id": 72, "at": "2026-12-28T18:00:22.073416498Z", "actor": "classifier",
                       "action": "created", "reason": null,
                       "item": {"type": "event", "excerpt": "z", "title": "x", "date": "vendredi 2027-01-01",
                                "time": "14:30", "duration_minutes": 90, "location": null, "doubt": null}},
                      {"id": 8, "item_id": 72, "at": "2026-12-28T18:01:00Z", "actor": "reviewer",
                       "action": "completed", "item": null, "reason": "Fait."}],
          "events": [{"id": 5, "at": "2026-12-28T18:00:22.073416498Z", "kind": "error", "message": "Oups",
                      "data": {"anything": [1, 2]}}],
          "messages": [{"id": 1, "at": "2026-12-28T22:30:00Z", "author": "reviewer", "question": true,
                        "text": "Quel médecin ?", "review_id": 6},
                       {"id": 2, "at": "2026-12-28T22:31:00Z", "author": "user", "question": false,
                        "text": "Le dentiste", "review_id": null}]
        }
        """
        let id = try #require(UUID(uuidString: "58925cdd-1c5e-4a22-98b5-785da604a823"))
        let server = FakeServer(json) { request in
            #expect(request.path == "/api/captures/58925cdd-1c5e-4a22-98b5-785da604a823")
            #expect(request.headerFields[.authorization] == "Bearer secret")
        }
        let detail = try await server.client.capture(id)
        #expect(detail.capture.id == id)
        #expect(detail.capture.status == .needsReview)
        #expect(detail.capture.question == "Quel médecin ?")
        #expect(abs(detail.capture.receivedAt.timeIntervalSince1970 - 1_798_496_889.377997) < 0.001)
        #expect(detail.items[0].item.type == .reminder)
        #expect(detail.items[0].item.at == "vendredi 2027-01-01 13:30")
        #expect(detail.items[0].dueDate == Day(year: 2027, month: 1, day: 1))
        #expect(detail.items[1].item.type == .unknown("hologram"))
        #expect(detail.items[1].title == "Plus tard")
        #expect(detail.items[1].userLocked)
        #expect(detail.changes[0].actor == .classifier)
        #expect(detail.changes[0].item?.durationMinutes == 90)
        #expect(detail.changes[1].item == nil)
        #expect(detail.events[0].isError)
        #expect(detail.events[0].data?["anything"] == .array([.number(1), .number(2)]))
        #expect(detail.messages.map(\.author) == [.reviewer, .user])
        #expect(detail.messages[0].question)
        #expect(detail.messages[1].reviewId == nil)
        #expect(detail.isWaitingForReply(review: nil), "the user's last message, unread")
    }

    @Test func roundTripsCaptureThroughCache() throws {
        let json = """
        [{"id": "9a86f079-7d89-4ec3-8629-4183328f66a1", "recorded_at": "2026-12-28T23:30:00+01:00",
          "received_at": "2026-12-28T22:28:09.377Z", "audio_mime": null, "status": "teleporting",
          "transcript": null, "error": null, "review_id": null, "question": null}]
        """
        let captures = try KounJSON.decoder().decode([Capture].self, from: Data(json.utf8))
        #expect(captures[0].status == .unknown("teleporting"))
        let again = try KounJSON.decoder().decode([Capture].self, from: KounJSON.encoder().encode(captures))
        #expect(again == captures)
    }

    @Test func keepsValuesANewerServerAdds() async throws {
        let json = """
        [{"id": "9a86f079-7d89-4ec3-8629-4183328f66a1", "recorded_at": "2026-12-28T23:30:00+01:00",
          "received_at": "2026-12-28T22:28:09.377Z", "audio_mime": "audio/mp4", "status": "teleporting",
          "transcript": null, "error": null, "review_id": null, "question": null,
          "items": [{"id": 1, "capture_id": null, "kind": "hologram",
                     "item": {"type": "hologram", "excerpt": "x", "title": "Plus tard", "doubt": null},
                     "doubt": null, "state": "active", "user_locked": false, "task_ref": null,
                     "due_date": null, "due_time": null,
                     "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z"}]}]
        """
        let captures = try await FakeServer(json).client.captures()
        #expect(captures[0].status == .unknown("teleporting"))
        #expect(captures[0].items?[0].kind == .unknown("hologram"))
        #expect(captures[0].items?[0].title == "Plus tard")
    }

    @Test func turnsFailuresIntoKounErrors() async throws {
        let id = UUID()
        await #expect {
            try await FakeServer("Capture inconnue\n", status: 404, contentType: "text/plain").client.capture(id)
        } throws: { error in
            if case KounError.server(status: 404, message: "Capture inconnue") = error { true } else { false }
        }
        await #expect {
            try await FakeServer("", status: 401).client.retry(capture: id)
        } throws: { error in
            if case KounError.unauthorized = error { true } else { false }
        }
        await #expect {
            try await FakeServer("", status: 500).client.complete(item: 1)
        } throws: { error in
            if case KounError.server(status: 500, message: "") = error { true } else { false }
        }
        await #expect {
            try await FakeServer(#"{"date": "hier"}"#).client.now()
        } throws: { error in
            if case KounError.invalidResponse = error { true } else { false }
        }
    }
}

#if os(macOS)
@Suite struct GeneratedClientTests {
    /// The first run builds the generator, which takes a minute or two.
    @Test func matchesTheSchema() throws {
        let package = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let fresh = try temporaryDirectory()
        let generate = Process()
        generate.executableURL = package.appending(path: "generate.sh")
        generate.arguments = [fresh.path]
        generate.standardError = FileHandle.nullDevice
        try generate.run()
        generate.waitUntilExit()
        try #require(generate.terminationStatus == 0)

        let committed = package.appending(path: "Sources/KounCore/Generated")
        let files = try FileManager.default.contentsOfDirectory(atPath: committed.path).sorted()
        #expect(try FileManager.default.contentsOfDirectory(atPath: fresh.path).sorted() == files)
        for file in files {
            #expect(try Data(contentsOf: fresh.appending(path: file)) == Data(contentsOf: committed.appending(path: file)),
                    "\(file) is out of date: run ios/KounCore/generate.sh")
        }
    }
}
#endif

/// Answers every request with `body`, after `check` looked at it.
private struct FakeServer: ClientTransport {
    let body: String
    let status: Int
    let contentType: String
    let check: @Sendable (HTTPRequest) -> Void

    init(_ body: String, status: Int = 200, contentType: String = "application/json",
         check: @escaping @Sendable (HTTPRequest) -> Void = { _ in }) {
        self.body = body
        self.status = status
        self.contentType = contentType
        self.check = check
    }

    var client: KounClient {
        KounClient(config: ServerConfig(baseURL: URL(string: "https://koun.example/base")!, apiKey: "secret"), transport: self)
    }

    func send(_ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String) async throws -> (HTTPResponse, HTTPBody?) {
        check(request)
        var fields = HTTPFields()
        fields[.contentType] = contentType
        return (HTTPResponse(status: .init(code: status), headerFields: fields), HTTPBody(self.body))
    }
}

@Suite struct ServerConfigTests {
    @Test func readsSetupLink() throws {
        // As the server builds it (form-encoded).
        let link = URL(string: "koun://setup?url=https%3A%2F%2Fkoun.example%3A8443%2F&key=a%2Bb%3D")!
        let config = try #require(ServerConfig(setupLink: link))
        #expect(config.baseURL.absoluteString == "https://koun.example:8443")
        #expect(config.apiKey == "a+b=")

        #expect(config.url("api/items", query: [URLQueryItem(name: "from", value: "2026-12-28")]).absoluteString
            == "https://koun.example:8443/api/items?from=2026-12-28")

        #expect(ServerConfig(setupLink: URL(string: "koun://record")!) == nil)
        #expect(ServerConfig(setupLink: URL(string: "koun://setup?url=ftp%3A%2F%2Fx&key=k")!) == nil)
        #expect(ServerConfig(setupLink: URL(string: "koun://setup?url=http%3A%2F%2Fx")!) == nil)
    }
}

@Suite struct UploadTests {
    @Test func classifiesResponses() {
        #expect(UploadOutcome.classify(status: 201, body: nil, error: nil) == .confirmed)
        #expect(UploadOutcome.classify(status: 200, body: nil, error: nil) == .confirmed)
        #expect(UploadOutcome.classify(status: 401, body: nil, error: nil) == .retry("Clé API refusée."))
        #expect(UploadOutcome.classify(status: 429, body: Data("slow down".utf8), error: nil) == .retry("slow down"))
        #expect(UploadOutcome.classify(status: 503, body: nil, error: nil) == .retry("Erreur du serveur (503)."))
        #expect(UploadOutcome.classify(status: 413, body: Data("too large\n".utf8), error: nil) == .rejected("too large"))
        if case .retry = UploadOutcome.classify(status: nil, body: nil, error: URLError(.notConnectedToInternet)) {
        } else {
            Issue.record("a network error must be retried")
        }
    }

    @Test func backsOff() {
        #expect(UploadBackoff.delay(afterAttempts: 1) == 30)
        #expect(UploadBackoff.delay(afterAttempts: 3) == 120)
        #expect(UploadBackoff.delay(afterAttempts: 50) == 3600)
    }

    @Test func writesMultipartBody() throws {
        let directory = try temporaryDirectory()
        let audio = directory.appending(path: "a.m4a")
        try Data([0, 1, 2, 255]).write(to: audio)
        let capture = LocalCapture(
            id: UUID(uuidString: "9A86F079-7D89-4EC3-8629-4183328F66A1")!,
            recordedAt: Date(timeIntervalSince1970: 1_798_497_000), utcOffset: 3600, origin: .phone, state: .pending
        )
        let body = directory.appending(path: "body")
        let config = ServerConfig(baseURL: URL(string: "https://koun.example/base")!, apiKey: "secret")
        let request = try CaptureUpload.prepare(capture, audio: audio, body: body, config: config)

        #expect(request.url?.absoluteString == "https://koun.example/base/api/captures")
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer secret")
        let contentType = try #require(request.value(forHTTPHeaderField: "Content-Type"))
        let boundary = String(try #require(contentType.split(separator: "=").last))

        let data = try Data(contentsOf: body)
        let text = String(decoding: data, as: UTF8.self)
        #expect(text.hasPrefix("--\(boundary)\r\nContent-Disposition: form-data; name=\"id\"\r\n\r\n9a86f079-7d89-4ec3-8629-4183328f66a1\r\n"))
        #expect(text.contains("name=\"recorded_at\"\r\n\r\n2026-12-28T23:30:00+01:00\r\n"))
        #expect(text.contains("Content-Type: audio/mp4\r\n\r\n"))
        #expect(data.suffix(4 + boundary.utf8.count + 8) == Data([0, 1, 2, 255]) + Data("\r\n--\(boundary)--\r\n".utf8))
    }
}

@Suite struct StoreTests {
    @Test func savesListsAndPurges() throws {
        let store = CaptureStore(directory: try temporaryDirectory())
        var old = LocalCapture(recordedAt: .now.addingTimeInterval(-100), origin: .phone, state: .confirmed)
        old.confirmedAt = .now.addingTimeInterval(-8 * 24 * 3600)
        // Whole seconds: the store keeps milliseconds.
        let recent = LocalCapture(recordedAt: Date(timeIntervalSince1970: Date.now.timeIntervalSince1970.rounded()), origin: .watch, state: .pending)
        try store.save(old)
        try store.save(recent)
        try Data([1]).write(to: store.audioURL(old.id))

        #expect(store.all().map(\.id) == [recent.id, old.id])
        #expect(store.get(recent.id) == recent)

        store.purgeConfirmed()
        #expect(store.all().map(\.id) == [recent.id])
        #expect(!store.hasAudio(old.id))
    }

    @Test func watchMetadataRoundTrips() {
        var capture = LocalCapture(origin: .watch, state: .pending)
        capture.duration = 4.5
        let back = WatchTransfer.capture(from: WatchTransfer.metadata(for: capture))
        #expect(back?.id == capture.id)
        #expect(back?.recordedAtString == capture.recordedAtString)
        #expect(back?.duration == 4.5)
        #expect(back?.origin == .watch)
    }
}

@Suite struct AudioTests {
    /// One second of a 440 Hz tone, written like `AVAudioRecorder` does.
    private func writeTone(to url: URL, seconds: Double = 1, close: Bool = true) throws -> AVAudioFile {
        let file = try AVAudioFile(forWriting: url, settings: AudioFiles.recordingSettings)
        let format = file.processingFormat
        let frames = AVAudioFrameCount(format.sampleRate * seconds)
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames))
        buffer.frameLength = frames
        for frame in 0..<Int(frames) {
            buffer.floatChannelData![0][frame] = Float(sin(2 * .pi * 440 * Double(frame) / format.sampleRate)) * 0.5
        }
        try file.write(from: buffer)
        if close { file.close() }
        return file
    }

    @Test func encodesRecordingToM4A() throws {
        let directory = try temporaryDirectory()
        let caf = directory.appending(path: "r.caf")
        let m4a = directory.appending(path: "r.m4a")
        _ = try writeTone(to: caf, seconds: 2)

        #expect(try AudioFiles.repairCAF(caf) == false)
        let duration = try AudioFiles.encode(caf, to: m4a)
        #expect(abs(duration - 2) < 0.01)

        let encoded = try AVAudioFile(forReading: m4a)
        #expect(encoded.fileFormat.settings[AVFormatIDKey] as? UInt32 == kAudioFormatMPEG4AAC)
        #expect(encoded.fileFormat.channelCount == 1)
        #expect(abs(Double(encoded.length) / encoded.fileFormat.sampleRate - 2) < 0.1)
    }

    @Test func recoversRecordingCutShort() throws {
        let directory = try temporaryDirectory()
        let caf = directory.appending(path: "r.caf")
        let crashed = directory.appending(path: "crashed.caf")
        // Copying the file while the writer still has it open is what a crash leaves behind.
        let file = try writeTone(to: caf, seconds: 3, close: false)
        var bytes = try Data(contentsOf: caf)
        withExtendedLifetime(file) {}
        bytes.append(contentsOf: [7])  // half a frame
        try bytes.write(to: crashed)

        #expect(try AudioFiles.repairCAF(crashed))
        let duration = try AudioFiles.encode(crashed, to: directory.appending(path: "crashed.m4a"))
        #expect(duration > 2.5)
    }
}

/// Against a running server: `KOUN_TEST_URL=http://127.0.0.1:8090 KOUN_TEST_KEY=… swift test`.
@Suite(.enabled(if: ProcessInfo.processInfo.environment["KOUN_TEST_URL"] != nil))
struct ServerTests {
    let config = ServerConfig(
        baseURL: URL(string: ProcessInfo.processInfo.environment["KOUN_TEST_URL"] ?? "http://localhost")!,
        apiKey: ProcessInfo.processInfo.environment["KOUN_TEST_KEY"] ?? ""
    )

    @Test func uploadsIdempotentlyAndReadsBack() async throws {
        let directory = try temporaryDirectory()
        let caf = directory.appending(path: "r.caf")
        let m4a = directory.appending(path: "r.m4a")
        let file = try AVAudioFile(forWriting: caf, settings: AudioFiles.recordingSettings)
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 16_000))
        buffer.frameLength = 16_000
        try file.write(from: buffer)
        file.close()
        try AudioFiles.encode(caf, to: m4a)

        let capture = LocalCapture(origin: .phone, state: .pending)
        let body = directory.appending(path: "body")
        let request = try CaptureUpload.prepare(capture, audio: m4a, body: body, config: config)

        for expected in [201, 200] {
            let (data, response) = try await URLSession.shared.upload(for: request, fromFile: body)
            let status = (response as? HTTPURLResponse)?.statusCode
            #expect(status == expected, "\(String(decoding: data, as: UTF8.self))")
            let returned = try KounJSON.decoder().decode(Capture.self, from: data)
            #expect(returned.id == capture.id)
            #expect(KounDates.rfc3339(returned.recordedAt, utcOffset: capture.utcOffset) == capture.recordedAtString)
        }

        let client = KounClient(config: config)
        #expect(try await client.captures().contains { $0.id == capture.id })
        let detail = try await client.capture(capture.id)
        #expect(detail.capture.audioMime == "audio/mp4")
        let audio = try await client.downloadAudio(capture.id, to: directory.appending(path: "download"))
        #expect(try Data(contentsOf: audio) == Data(contentsOf: m4a))
        await #expect(throws: KounError.self) {
            try await KounClient(config: ServerConfig(baseURL: config.baseURL, apiKey: "wrong")).captures()
        }
    }
}

private func temporaryDirectory() throws -> URL {
    let url = FileManager.default.temporaryDirectory.appending(path: "koun-tests-\(UUID().koun)")
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    return url
}

@Suite struct DayTests {
    @Test func countsDaysAndWeeks() throws {
        let day = try #require(Day("2026-12-29"))
        #expect(day.description == "2026-12-29")
        #expect(day.weekdayFromMonday == 1)
        #expect(day.monday == Day(year: 2026, month: 12, day: 28))
        #expect(day.adding(days: 3) == Day(year: 2027, month: 1, day: 1))
        #expect(day.adding(weeks: -1) == Day(year: 2026, month: 12, day: 22))
        #expect(day.days(to: Day(year: 2027, month: 2, day: 5)) == 38)
        #expect(Day(year: 2027, month: 1, day: 3).isoWeek == 53)
        #expect(Day(year: 2027, month: 1, day: 4).isoWeek == 1)
        #expect(Day("2026-13-01") == nil)
        #expect(Day(year: 2026, month: 12, day: 31) < Day(year: 2027, month: 1, day: 1))
    }

    @Test func takesTheDayInATimeZone() throws {
        let date = try #require(KounDates.parse("2026-12-29T23:30:00Z"))
        #expect(Day(date, in: TimeZone(identifier: "Europe/Paris")!) == Day(year: 2026, month: 12, day: 30))
        #expect(Day(date, in: .gmt) == Day(year: 2026, month: 12, day: 29))
    }
}

@Suite struct FrenchTests {
    let today = Day(year: 2026, month: 12, day: 29)

    @Test func writesDatesLikeTheDashboard() {
        #expect(French.longDate(Day(year: 2027, month: 1, day: 1), today: today) == "vendredi 1er janvier")
        #expect(French.longDate(Day(year: 2027, month: 12, day: 3), today: today) == "vendredi 3 décembre 2027")
        #expect(French.weekdayDate(Day(year: 2026, month: 12, day: 30), today: today) == "Mer. 30 déc.")
        #expect(French.weekdayDay(Day(year: 2026, month: 12, day: 28)) == "Lun. 28")
        #expect(French.relativeDay(Day(year: 2026, month: 12, day: 28), today: today) == "hier")
        #expect(French.daysAway(21) == "dans 3 semaines")
        #expect(French.daysAgo(1) == "hier")
        #expect(French.duration(90) == "1 h 30")
        #expect(French.duration(60) == "1 h")
        #expect(French.minutesAgo(125) == "il y a 2 h")
        #expect(French.range(Day(year: 2026, month: 12, day: 28), Day(year: 2027, month: 2, day: 7), today: today) == "28 déc. – 7 févr.")
        #expect(French.range(Day(year: 2027, month: 1, day: 4), Day(year: 2027, month: 1, day: 10), today: today) == "4 janv. – 10 janv.")
    }

    @Test func writesMomentsAndSources() throws {
        let paris = TimeZone(identifier: "Europe/Paris")!
        let yesterday = try #require(KounDates.parse("2026-12-28T17:02:00Z"))
        #expect(French.moment(yesterday, today: today, in: paris) == "hier, 18:02")
        #expect(French.source(yesterday, today: today, in: paris) == "message d'hier, 18:02")
        let older = try #require(KounDates.parse("2026-12-26T08:00:00Z"))
        #expect(French.source(older, today: today, in: paris) == "message du 26 déc.")
    }
}

@Suite struct TimingTests {
    let clock = Clock(today: Day(year: 2026, month: 12, day: 29), time: "10:30")

    func record(_ kind: String, due: String?, time: String? = nil, state: String = "active") throws -> ItemRecord {
        let json = """
        {"id": 1, "capture_id": null, "kind": "\(kind)", "item": {"type": "\(kind)", "title": "x"},
         "doubt": null, "state": "\(state)", "user_locked": false, "task_ref": null,
         "due_date": \(due.map { "\"\($0)\"" } ?? "null"), "due_time": \(time.map { "\"\($0)\"" } ?? "null"),
         "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z"}
        """
        return try KounJSON.decoder().decode(ItemRecord.self, from: Data(json.utf8))
    }

    @Test func tellsWhatIsLate() throws {
        #expect(Timing.isLate(try record("todo", due: "2026-12-28"), clock: clock))
        #expect(Timing.isLate(try record("reminder", due: "2026-12-29", time: "10:00"), clock: clock))
        #expect(!Timing.isLate(try record("reminder", due: "2026-12-29", time: "11:00"), clock: clock))
        #expect(!Timing.isLate(try record("event", due: "2026-12-28"), clock: clock))
        #expect(!Timing.isLate(try record("todo", due: "2026-12-28", state: "done"), clock: clock))
        #expect(!Timing.isLate(try record("todo", due: nil), clock: clock))
    }

    @Test func writesTheTimeColumn() throws {
        #expect(When.time(try record("event", due: "2026-12-29")).text == "Toute la journée")
        #expect(When.time(try record("todo", due: "2026-12-29")).text == "Dans la journée")
        #expect(When.today(try record("reminder", due: "2026-12-29", time: "10:00"), clock: clock)
            == When(text: "10:00", sub: "il y a 30 min", late: true))
        #expect(When.overdue(try record("todo", due: "2026-12-26"), clock: clock)
            == When(text: "Sam. 26", sub: "il y a 3 jours", late: true))
        #expect(When.later(try record("reminder", due: "2027-01-20", time: "09:00"), clock: clock)
            == When(text: "Mer. 20 janv.", sub: "dans 3 semaines"))
        #expect(When.agenda(try record("event", due: "2026-12-27", time: "09:00"), clock: clock).sub == "passé")
        #expect(When.agenda(try record("todo", due: "2026-12-27"), clock: clock) == When(text: "En retard", late: true))
    }

    @Test func placesTheNowLine() throws {
        let ordered = Timing.timedFirst([
            try record("todo", due: "2026-12-29"),
            try record("reminder", due: "2026-12-29", time: "10:00"),
            try record("event", due: "2026-12-29", time: "14:00"),
        ])
        #expect(ordered.map(\.dueTime) == ["10:00", "14:00", nil])
        #expect(Timing.nowLineIndex(ordered, clock: clock) == 1)
        #expect(Timing.nowLineIndex([try record("todo", due: "2026-12-29")], clock: clock) == nil)
    }
}

@Suite struct PlanTests {
    @Test func decodesNowAndKeepsItInTheCache() async throws {
        let item = """
        "id": 4, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823", "kind": "reminder",
        "item": {"type": "reminder", "excerpt": "le garage", "title": "Garage", "at": "mardi 2026-12-29 10:00",
                 "insistence": "important", "doubt": null},
        "doubt": null, "state": "done", "user_locked": false, "task_ref": null,
        "due_date": "2026-12-29", "due_time": "10:00",
        "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-29T09:00:00Z"
        """
        let json = """
        {"date": "2026-12-29", "time": "10:30",
         "questions": [{"capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823",
                        "recorded_at": "2026-12-29T10:40:00+01:00", "question": "Ce samedi ?"}],
         "overdue": [], "today": [{\(item)}], "upcoming": [], "upcoming_until": "2027-01-05",
         "important_later": [], "later_count": 3, "undated": [], "agents": [],
         "done_today": [{\(item), "completed_by": "user", "completed_at": "2026-12-29T09:00:00Z"}]}
        """
        let plan = try await FakeServer(json).client.now()
        #expect(plan.upcomingUntil == Day(year: 2027, month: 1, day: 5))
        #expect(plan.today[0].dueTime == "10:00")
        #expect(plan.today[0].item.isImportant)
        #expect(plan.doneToday[0].completedBy == .user)
        #expect(plan.doneToday[0].record.title == "Garage")
        #expect(plan.questions[0].question == "Ce samedi ?")
        let again = try KounJSON.decoder().decode(NowPlan.self, from: KounJSON.encoder().encode(plan))
        #expect(again == plan)
    }

    @Test func readsEventData() throws {
        let json = #"{"reasoning": "Parce que.", "model_output": "{\"items\": []}", "applied": ["a", "b"]}"#
        let data = try JSONDecoder().decode(JSONValue.self, from: Data(json.utf8))
        #expect(data["reasoning"]?.string == "Parce que.")
        #expect(data["applied"]?.strings == ["a", "b"])
        #expect(data["model_output"]?.pretty == "{\n  \"items\" : [\n\n  ]\n}")
    }
}

@Suite struct LocalChangeTests {
    func record(_ id: Int, _ kind: String, due: String?, time: String? = nil) throws -> ItemRecord {
        let json = """
        {"id": \(id), "capture_id": null, "kind": "\(kind)", "item": {"type": "\(kind)", "title": "n\(id)"},
         "doubt": null, "state": "active", "user_locked": false, "task_ref": null,
         "due_date": \(due.map { "\"\($0)\"" } ?? "null"), "due_time": \(time.map { "\"\($0)\"" } ?? "null"),
         "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z"}
        """
        return try KounJSON.decoder().decode(ItemRecord.self, from: Data(json.utf8))
    }

    func plan(today: [ItemRecord], undated: [ItemRecord]) throws -> NowPlan {
        let encoder = KounJSON.encoder()
        let list = { (records: [ItemRecord]) in String(decoding: try encoder.encode(records), as: UTF8.self) }
        let json = """
        {"date": "2026-12-29", "time": "10:30", "questions": [], "overdue": [], "today": \(try list(today)),
         "upcoming": [], "upcoming_until": "2027-01-05", "important_later": [], "later_count": 0,
         "undated": \(try list(undated)), "agents": [], "done_today": []}
        """
        return try KounJSON.decoder().decode(NowPlan.self, from: Data(json.utf8))
    }

    @Test func movesAnItemWithoutTheServer() throws {
        let morning = try record(1, "reminder", due: "2026-12-29", time: "09:00")
        let evening = try record(2, "event", due: "2026-12-29", time: "19:00")
        let someday = try record(3, "todo", due: nil)
        let start = try plan(today: [morning, evening], undated: [someday])

        let done = start.setting(morning, to: .done)
        #expect(done.today.map(\.id) == [2])
        #expect(done.doneToday.map(\.id) == [1])
        #expect(done.doneToday[0].record.state == .done)
        #expect(done.doneToday[0].completedBy == .user)

        let reopened = done.setting(done.doneToday[0].record, to: .active)
        #expect(reopened.today.map(\.id) == [1, 2])
        #expect(reopened.today[0].state == .active)
        #expect(reopened.doneToday.isEmpty)

        let cancelled = start.setting(someday, to: .cancelled)
        #expect(cancelled.undated.isEmpty)
        #expect(cancelled.doneToday.isEmpty)
    }
}
