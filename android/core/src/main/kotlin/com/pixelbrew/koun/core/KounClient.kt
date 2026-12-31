package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.apis.DefaultApi
import com.pixelbrew.koun.api.infrastructure.ClientError
import com.pixelbrew.koun.api.infrastructure.ClientException
import com.pixelbrew.koun.api.infrastructure.ServerError
import com.pixelbrew.koun.api.infrastructure.ServerException
import com.pixelbrew.koun.api.models.CaptureDetail
import com.pixelbrew.koun.api.models.CaptureSummary
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.MessageInput
import com.pixelbrew.koun.api.models.Now
import com.pixelbrew.koun.api.models.QuestionInput
import com.pixelbrew.koun.api.models.ReasonInput
import com.pixelbrew.koun.api.models.ReviewBatch
import com.pixelbrew.koun.api.models.ReviewerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What went wrong, in words to show as is. */
sealed class KounException(message: String) : Exception(message) {
    class NotConfigured : KounException("Le serveur n'est pas configuré (Réglages).")

    /** The `401` has no body: the app says it. */
    class Unauthorized : KounException("Clé API refusée.")

    /** The server's plain-text message. */
    class Server(val status: Int, message: String) : KounException(message.ifBlank { "Erreur du serveur ($status)." })

    class Network(message: String) : KounException(message)

    class InvalidResponse : KounException("Réponse du serveur illisible.")

    companion object {
        fun network(error: IOException): Network = Network(
            when (error) {
                is UnknownHostException -> "Serveur introuvable."
                is ConnectException -> "Impossible de se connecter au serveur."
                is SocketTimeoutException -> "La requête a expiré."
                else -> "La connexion au serveur a été coupée."
            },
        )
    }
}

/** Requests to the koun API, through the generated client. Uploads go through [CaptureUpload]. */
class KounClient(val config: ServerConfig, val http: OkHttpClient = defaultHttp) {
    private val api = DefaultApi(config.baseUrl, http).apply { accessTokenProvider = { config.apiKey } }

    suspend fun captures(): List<CaptureSummary> = call { api.listCaptures() }

    suspend fun capture(id: String): CaptureDetail = call { api.getCapture(UUID.fromString(id)) }

    suspend fun complete(item: Long): ItemRecord = call { api.completeItem(item, ReasonInput()) }

    suspend fun cancel(item: Long): ItemRecord = call { api.cancelItem(item, ReasonInput()) }

    suspend fun reopen(item: Long): ItemRecord = call { api.reopenItem(item, ReasonInput()) }

    /** "C'est réglé": clears the reviewer's question. */
    suspend fun clearQuestion(capture: String) = call { api.setQuestion(UUID.fromString(capture), QuestionInput(null)) }

    /** Deletes a capture whose processing failed, with its audio; the server refuses the others. */
    suspend fun delete(capture: String) = call { api.deleteCapture(UUID.fromString(capture)) }

    suspend fun retry(capture: String) = call { api.retryCapture(UUID.fromString(capture)) }

    /** Writes to the reviewer about a capture: an answer to its question, a correction, a request. */
    suspend fun send(message: String, capture: String) = call { api.sendMessage(UUID.fromString(capture), MessageInput(message)) }

    suspend fun now(): Now = call { api.getNow() }

    /** Items dated between [from] and [to] included, active or done. */
    suspend fun items(from: LocalDate, to: LocalDate): List<ItemRecord> = call { api.listItems(from, to) }

    suspend fun reviewer(): ReviewerStatus = call { api.getReviewer() }

    suspend fun review(id: Long): ReviewBatch = call { api.getReview(id) }

    /** Reviews the waiting captures now instead of at the next batch. */
    suspend fun runReview() = call { api.runReview() }

    /** Downloads the recording into [directory] and returns the file, named after the capture. */
    suspend fun downloadAudio(id: String, directory: File): File = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(config.url("api/captures/$id/audio")).header("Authorization", "Bearer ${config.apiKey}").build()
        try {
            http.newCall(request).execute().use { response ->
                if (response.code == 401) throw KounException.Unauthorized()
                if (!response.isSuccessful) throw KounException.Server(response.code, response.body.string().trim())
                directory.mkdirs()
                val file = File(directory, "$id.${fileExtension(response.header("Content-Type").orEmpty())}")
                val partial = File(directory, ".$id.part")
                partial.outputStream().use { response.body.byteStream().copyTo(it) }
                if (!partial.renameTo(file)) throw IOException("rename")
                file
            }
        } catch (error: IOException) {
            throw KounException.network(error)
        }
    }

    private suspend fun <T> call(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (error: ClientException) {
            throw error.statusCode.let { status ->
                if (status == 401) KounException.Unauthorized() else KounException.Server(status, message(error.response))
            }
        } catch (error: ServerException) {
            throw KounException.Server(error.statusCode, message(error.response))
        } catch (error: IOException) {
            throw KounException.network(error)
        } catch (_: IllegalArgumentException) {
            // kotlinx.serialization's errors, and a UUID that is not one.
            throw KounException.InvalidResponse()
        }
    }

    private fun message(response: Any?): String = when (response) {
        is ClientError<*> -> response.body as? String
        is ServerError<*> -> response.body as? String
        else -> null
    }.orEmpty().trim()

    companion object {
        val defaultHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        fun fileExtension(mime: String): String = when (mime.substringBefore(';').trim()) {
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            "audio/mpeg" -> "mp3"
            "audio/ogg" -> "ogg"
            "audio/webm" -> "webm"
            else -> "m4a"
        }
    }
}
