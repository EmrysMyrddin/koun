package com.pixelbrew.koun.model

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Recording writes AAC frames to an ADTS file (`.aac`), which stays readable if the app dies mid-recording (an
 * MPEG-4 file is only valid once closed). Once the recording stops, the same frames go into an `.m4a`, without
 * encoding them again.
 */
object AudioFiles {
    const val SAMPLE_RATE = 22_050

    /** AAC, mono, 22 kHz, 48 kbit/s: ≈ 22 MB per hour, under the server's 50 MB limit for 2 h. */
    const val BIT_RATE = 48_000

    /** The recording stops before its upload would go over the server's 50 MB. */
    const val MAX_BYTES = 48L * 1000 * 1000

    /** The recording holds no audio at all: nothing to keep. */
    class NoAudio : IOException("pas d'audio")

    /** Writes the frames of [recording] into [output] (`.m4a`), replacing it, and returns the duration in seconds. */
    fun remux(recording: File, output: File): Double {
        if (!recording.exists() || recording.length() == 0L) throw NoAudio()
        val extractor = MediaExtractor()
        val temporary = File(output.parentFile, ".${output.name}.tmp")
        try {
            extractor.setDataSource(recording.path)
            if (extractor.trackCount == 0) throw NoAudio()
            val format = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)

            val muxer = MediaMuxer(temporary.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var frames = 0
            var last = 0L
            try {
                val track = muxer.addTrack(format)
                muxer.start()
                val buffer = ByteBuffer.allocate(64 * 1024)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    last = extractor.sampleTime
                    info.set(0, size, last, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(track, buffer, info)
                    frames += 1
                    extractor.advance()
                }
                if (frames == 0) throw NoAudio()
                muxer.stop()
            } finally {
                muxer.release()
            }
            if (!temporary.renameTo(output)) throw IOException("rename")
            // An AAC frame is 1024 samples.
            return (last + 1024 * 1_000_000L / sampleRate) / 1_000_000.0
        } finally {
            extractor.release()
            temporary.delete()
        }
    }
}
