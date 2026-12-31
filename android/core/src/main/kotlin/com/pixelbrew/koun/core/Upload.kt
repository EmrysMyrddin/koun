package com.pixelbrew.koun.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.UUID

/**
 * `POST /api/captures`, written by hand: the generated `createCapture` guesses the audio's content type from
 * the file name, and Android says `audio/mpeg` for `.m4a`, which the server would take for an MP3.
 */
object CaptureUpload {
    fun request(capture: LocalCapture, audio: File, config: ServerConfig): Request {
        val body = MultipartBody.Builder("koun-${UUID.randomUUID()}")
            .setType(MultipartBody.FORM)
            .addFormDataPart("id", capture.id)
            .addFormDataPart("recorded_at", capture.recordedAtString)
            .addFormDataPart("audio", "${capture.id}.m4a", audio.asRequestBody("audio/mp4".toMediaType()))
            .build()
        return Request.Builder()
            .url(config.url("api/captures"))
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(body)
            .build()
    }
}

sealed interface UploadOutcome {
    /** 201 (new) or 200 (already known): the server has it. */
    data object Confirmed : UploadOutcome

    /** Worth trying again later: network, 5xx, 401 (key being fixed), 408, 429. */
    data class Retry(val message: String) : UploadOutcome

    /** A 4xx that will fail the same way every time, such as 413 (over 50 MB). */
    data class Rejected(val message: String) : UploadOutcome

    companion object {
        /** [status] is null when the request got no response. */
        fun classify(status: Int?, body: String?): UploadOutcome {
            if (status == null) return Retry("Pas de réponse du serveur.")
            val message = body?.trim().orEmpty()
            return when (status) {
                200, 201 -> Confirmed
                401 -> Retry("Clé API refusée.")
                408, 429 -> Retry(message.ifEmpty { "Serveur occupé ($status)." })
                in 400..499 -> Rejected(message.ifEmpty { "Refusé par le serveur ($status)." })
                else -> Retry(message.ifEmpty { "Erreur du serveur ($status)." })
            }
        }
    }
}
