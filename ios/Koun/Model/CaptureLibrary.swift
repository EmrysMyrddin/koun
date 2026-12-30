import Foundation
import KounCore
import Observation
import os

let log = Logger(subsystem: "koun", category: "app")

/// A line of the capture list: what the device has, what the server has, or both.
struct CaptureRow: Identifiable, Hashable {
    let id: UUID
    let local: LocalCapture?
    let server: Capture?

    var recordedAt: Date { server?.recordedAt ?? local?.recordedAt ?? .distantPast }
}

/// The captures on the device and the server's list, merged. Everything here runs on the main actor;
/// the files involved are small.
@MainActor @Observable
final class CaptureLibrary {
    static let shared = CaptureLibrary()

    let store = CaptureStore.standard
    private(set) var local: [LocalCapture] = []
    private(set) var server: [Capture] = [] {
        didSet { recorded = Self.recordedTimes(server) }
    }
    /// When each capture of the list was recorded, to say which message an item comes from.
    private var recorded: [UUID: Date] = [:]
    private(set) var refreshError: String?
    private(set) var config: ServerConfig?

    private let cacheURL = URL.applicationSupportDirectory.appending(path: "server-captures.json")

    private init() {
        config = ServerConfigStore().load()
        reloadLocal()
        if let data = try? Data(contentsOf: cacheURL) {
            server = (try? KounJSON.decoder().decode([Capture].self, from: data)) ?? []
            recorded = Self.recordedTimes(server)
        }
    }

    var client: KounClient? { config.map { KounClient(config: $0) } }

    var rows: [CaptureRow] {
        var locals = Dictionary(local.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var rows = server.map { capture in
            CaptureRow(id: capture.id, local: locals.removeValue(forKey: capture.id), server: capture)
        }
        // Confirmed captures the list does not show yet stay visible until the next refresh.
        rows += locals.values.map { CaptureRow(id: $0.id, local: $0, server: nil) }
        return rows.sorted { $0.recordedAt > $1.recordedAt }
    }

    private static func recordedTimes(_ captures: [Capture]) -> [UUID: Date] {
        Dictionary(captures.map { ($0.id, $0.recordedAt) }, uniquingKeysWith: { first, _ in first })
    }

    func recordedAt(_ id: UUID) -> Date? {
        recorded[id]
    }

    func row(_ id: UUID) -> CaptureRow? {
        rows.first { $0.id == id }
    }

    func reloadConfig() {
        config = ServerConfigStore().load()
    }

    func reloadLocal() {
        local = store.all()
    }

    func update(_ capture: LocalCapture) {
        do {
            try store.save(capture)
        } catch {
            log.error("Saving capture \(capture.id.koun) failed: \(error)")
        }
        reloadLocal()
    }

    func delete(_ id: UUID) {
        store.delete(id)
        reloadLocal()
    }

    /// A failed capture, deleted from the server and from the phone.
    func deleteFailed(_ id: UUID) async throws {
        guard let client else { throw KounError.notConfigured }
        try await client.delete(capture: id)
        server.removeAll { $0.id == id }
        saveCache()
        delete(id)
    }

    /// A capture the server just returned (upload or detail), merged into the list.
    func merge(_ capture: Capture) {
        if let index = server.firstIndex(where: { $0.id == capture.id }) {
            server[index] = capture
        } else {
            server.append(capture)
        }
        saveCache()
    }

    func refresh() async {
        guard let client else {
            refreshError = KounError.notConfigured.localizedDescription
            return
        }
        do {
            server = try await client.captures()
            refreshError = nil
            saveCache()
        } catch {
            refreshError = error.localizedDescription
        }
    }

    private func saveCache() {
        try? KounJSON.encoder().encode(server).write(to: cacheURL, options: .atomic)
    }
}
