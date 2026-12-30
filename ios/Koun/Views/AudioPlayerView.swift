import AVFAudio
import KounCore
import SwiftUI

/// Plays the local file when the device still has it, otherwise the server's copy.
struct AudioPlayerView: View {
    let id: UUID
    @Environment(CaptureLibrary.self) private var library
    @State private var playback = AudioPlayback()
    @State private var loading = false
    @State private var error: String?

    var body: some View {
        HStack(spacing: 14) {
            Button {
                Task { await togglePlay() }
            } label: {
                Image(systemName: playback.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 36))
            }
            .buttonStyle(.plain)
            .disabled(loading)

            if loading {
                ProgressView()
            } else if let error {
                Text(error).font(.caption).foregroundStyle(.red)
            } else {
                TimelineView(.periodic(from: .now, by: 0.25)) { _ in
                    VStack(alignment: .leading, spacing: 4) {
                        ProgressView(value: playback.progress)
                        Text("\(formatDuration(playback.currentTime)) / \(formatDuration(playback.duration))")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .onDisappear { playback.stop() }
    }

    private func togglePlay() async {
        if playback.isLoaded {
            playback.toggle()
            return
        }
        loading = true
        defer { loading = false }
        do {
            playback.load(try await audioFile())
            playback.toggle()
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func audioFile() async throws -> URL {
        if library.store.hasAudio(id) { return library.store.audioURL(id) }
        let cache = URL.cachesDirectory.appending(path: "audio", directoryHint: .isDirectory)
        let files = (try? FileManager.default.contentsOfDirectory(at: cache, includingPropertiesForKeys: nil)) ?? []
        if let cached = files.first(where: { $0.deletingPathExtension().lastPathComponent == id.koun }) {
            return cached
        }
        guard let client = library.client else { throw KounError.notConfigured }
        return try await client.downloadAudio(id, to: cache)
    }
}

@MainActor @Observable
private final class AudioPlayback: NSObject, AVAudioPlayerDelegate {
    private(set) var isPlaying = false
    @ObservationIgnored private var player: AVAudioPlayer?

    var isLoaded: Bool { player != nil }
    var duration: TimeInterval { player?.duration ?? 0 }
    var currentTime: TimeInterval { player?.currentTime ?? 0 }
    var progress: Double { duration > 0 ? currentTime / duration : 0 }

    func load(_ url: URL) {
        do {
            player = try AVAudioPlayer(contentsOf: url)
            player?.delegate = self
        } catch {
            log.error("Cannot play \(url.lastPathComponent): \(error)")
        }
    }

    func toggle() {
        guard let player, !Recorder.shared.isRecording else { return }
        if player.isPlaying {
            player.pause()
            isPlaying = false
        } else {
            try? AVAudioSession.sharedInstance().setCategory(.playback)
            try? AVAudioSession.sharedInstance().setActive(true)
            isPlaying = player.play()
        }
    }

    func stop() {
        player?.stop()
        isPlaying = false
        deactivate()
    }

    private func deactivate() {
        guard !Recorder.shared.isRecording else { return }
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor in
            self.isPlaying = false
            self.deactivate()
        }
    }
}
