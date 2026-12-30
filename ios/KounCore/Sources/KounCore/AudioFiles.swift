import AVFAudio
import Foundation

/// Recording writes uncompressed audio to a CAF file, which stays readable if the app dies mid-recording
/// (an MPEG-4 file is only valid once closed). It is compressed to AAC (`.m4a`) once the recording stops.
public enum AudioFiles {
    /// For `AVAudioRecorder`, with a `.caf` URL: 16 kHz mono, 16-bit PCM (≈ 115 MB per hour).
    public static var recordingSettings: [String: Any] { [
        AVFormatIDKey: kAudioFormatLinearPCM,
        AVSampleRateKey: 16_000,
        AVNumberOfChannelsKey: 1,
        AVLinearPCMBitDepthKey: 16,
        AVLinearPCMIsFloatKey: false,
        AVLinearPCMIsBigEndianKey: false,
    ] }

    /// AAC, mono, 16 kHz, 32 kbit/s (≈ 14 MB per hour, under the server's 50 MB limit for 3 h).
    static var uploadSettings: [String: Any] { [
        AVFormatIDKey: kAudioFormatMPEG4AAC,
        AVSampleRateKey: 16_000,
        AVNumberOfChannelsKey: 1,
        AVEncoderBitRateKey: 32_000,
    ] }

    /// Compresses `recording` into `output` (`.m4a`), replacing it, and returns the duration in seconds.
    /// A recording cut short by a crash is repaired first.
    @discardableResult
    public static func encode(_ recording: URL, to output: URL) throws -> TimeInterval {
        try repairCAF(recording)
        let input = try AVAudioFile(forReading: recording)
        let format = input.processingFormat
        let temporary = output.deletingLastPathComponent().appending(path: ".\(UUID().koun).m4a")
        defer { try? FileManager.default.removeItem(at: temporary) }

        var settings = uploadSettings
        settings[AVSampleRateKey] = min(format.sampleRate, 16_000)
        let writer = try AVAudioFile(
            forWriting: temporary, settings: settings,
            commonFormat: format.commonFormat, interleaved: format.isInterleaved
        )
        guard writer.processingFormat.sampleRate == format.sampleRate,
              writer.processingFormat.channelCount == format.channelCount,
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16_384)
        else { throw CocoaError(.fileReadCorruptFile) }

        while input.framePosition < input.length {
            try input.read(into: buffer)
            if buffer.frameLength == 0 { break }
            try writer.write(from: buffer)
        }
        writer.close()

        _ = try? FileManager.default.removeItem(at: output)
        try FileManager.default.moveItem(at: temporary, to: output)
        return Double(input.length) / format.sampleRate
    }

    /// A CAF file whose writer died keeps a stale size for its `data` chunk. Marks the chunk as running to
    /// the end of the file (size -1, which the format allows) and drops a trailing partial frame.
    /// Returns whether the file was changed.
    @discardableResult
    public static func repairCAF(_ url: URL) throws -> Bool {
        let handle = try FileHandle(forUpdating: url)
        defer { try? handle.close() }
        let length = try handle.seekToEnd()
        try handle.seek(toOffset: 0)
        guard let header = try handle.read(upToCount: 8), header.prefix(4) == Data("caff".utf8) else {
            return false
        }

        var offset: UInt64 = 8
        var bytesPerFrame: UInt64 = 0
        while offset + 12 <= length {
            try handle.seek(toOffset: offset)
            guard let chunk = try handle.read(upToCount: 12), chunk.count == 12 else { return false }
            let type = String(decoding: chunk.prefix(4), as: UTF8.self)
            let size = Int64(bigEndian: chunk.dropFirst(4).withUnsafeBytes { $0.loadUnaligned(as: Int64.self) })
            let start = offset + 12

            if type == "desc", let desc = try handle.read(upToCount: 32), desc.count == 32 {
                // mSampleRate(8) mFormatID(4) mFormatFlags(4) mBytesPerPacket(4)…
                bytesPerFrame = UInt64(UInt32(bigEndian: desc.dropFirst(16).withUnsafeBytes { $0.loadUnaligned(as: UInt32.self) }))
            }
            if type == "data" {
                let available = length - start
                if size >= 0 {
                    if UInt64(size) == available { return false }
                    if UInt64(size) < available, try startsChunk(handle, at: start + UInt64(size)) { return false }
                }

                var changed = false
                if size != -1 {
                    try handle.seek(toOffset: offset + 4)
                    try handle.write(contentsOf: withUnsafeBytes(of: Int64(-1).bigEndian) { Data($0) })
                    changed = true
                }
                // The chunk starts with a 4-byte edit count, then whole frames.
                if bytesPerFrame > 0, available > 4 {
                    let extra = (available - 4) % bytesPerFrame
                    if extra > 0 {
                        try handle.truncate(atOffset: length - extra)
                        changed = true
                    }
                }
                return changed
            }
            guard size >= 0 else { return false }
            offset = start + UInt64(size)
        }
        return false
    }

    /// Whether a chunk header (four ASCII letters) starts at `offset`.
    private static func startsChunk(_ handle: FileHandle, at offset: UInt64) throws -> Bool {
        try handle.seek(toOffset: offset)
        guard let type = try handle.read(upToCount: 4), type.count == 4 else { return false }
        return type.allSatisfy { (0x61...0x7A).contains($0) || (0x41...0x5A).contains($0) }
    }
}
