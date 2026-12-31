package com.pixelbrew.koun.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** A capture as the device knows it, before and after the server confirmed it. */
@Serializable
data class LocalCapture(
    /** Lowercase, as the server writes it. */
    val id: String,
    /** When the person started speaking, in milliseconds since 1970, and the device's UTC offset then. */
    val recordedAt: Long,
    val utcOffset: Int,
    val state: State,
    /** In seconds. */
    val duration: Double? = null,
    val attempts: Int = 0,
    val lastError: String? = null,
    val confirmedAt: Long? = null,
) {
    @Serializable
    enum class State {
        /**
         * The microphone is writing `<id>.aac`. Found while nothing records, it means the app died while
         * recording: the audio is recovered.
         */
        Recording,

        /** `<id>.m4a` is ready and waits for the server. */
        Pending,

        /** The server answered 200 or 201. The audio is kept a few days to be replayed offline. */
        Confirmed,

        /** The server refused it with a 4xx that retrying will not fix; [lastError] says why. */
        Rejected,
    }

    /** The `recorded_at` field of the upload. */
    val recordedAtString: String get() = KounDates.rfc3339(Instant.ofEpochMilli(recordedAt), utcOffset)

    companion object {
        fun start(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) = LocalCapture(
            id = UUID.randomUUID().toString().lowercase(),
            recordedAt = now.toEpochMilli(),
            utcOffset = zone.rules.getOffset(now).totalSeconds,
            state = State.Recording,
        )
    }
}

/**
 * Captures on disk, one JSON file per capture next to its audio: `<directory>/<id>.json`, `<id>.m4a`, and
 * `<id>.aac` while recording.
 *
 * One file per capture: a write only ever touches the capture it is about, and is atomic.
 */
class CaptureStore(val directory: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun metadataFile(id: String) = File(directory, "$id.json")

    fun audioFile(id: String) = File(directory, "$id.m4a")

    fun recordingFile(id: String) = File(directory, "$id.aac")

    /** Newest first. */
    fun all(): List<LocalCapture> = (directory.listFiles { file -> file.extension == "json" } ?: emptyArray())
        .mapNotNull { file -> runCatching { json.decodeFromString<LocalCapture>(file.readText()) }.getOrNull() }
        .sortedByDescending { it.recordedAt }

    fun get(id: String): LocalCapture? =
        runCatching { json.decodeFromString<LocalCapture>(metadataFile(id).readText()) }.getOrNull()

    fun save(capture: LocalCapture) {
        directory.mkdirs()
        val temporary = File(directory, ".${capture.id}.json.tmp")
        // On disk before the rename: a crash must not leave an empty file in its place.
        FileOutputStream(temporary).use { output ->
            output.write(json.encodeToString(LocalCapture.serializer(), capture).toByteArray())
            output.fd.sync()
        }
        Files.move(temporary.toPath(), metadataFile(capture.id).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Changes the capture saved under [id], if it is still there. */
    fun update(id: String, change: (LocalCapture) -> LocalCapture): LocalCapture? =
        get(id)?.let(change)?.also(::save)

    fun hasAudio(id: String): Boolean = audioFile(id).exists()

    fun delete(id: String) {
        for (file in listOf(audioFile(id), recordingFile(id), metadataFile(id))) file.delete()
    }

    /** Forgets captures the server confirmed more than [age] ago (7 days by default). */
    fun purgeConfirmed(age: Duration = Duration.ofDays(7), now: Instant = Instant.now()) {
        for (capture in all()) {
            val confirmedAt = capture.confirmedAt ?: continue
            if (capture.state == LocalCapture.State.Confirmed && now.toEpochMilli() - confirmedAt > age.toMillis()) {
                delete(capture.id)
            }
        }
    }
}
