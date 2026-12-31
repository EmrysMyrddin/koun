package com.pixelbrew.koun.model

import android.util.Log
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.infrastructure.Serializer
import com.pixelbrew.koun.api.models.CaptureDetail
import com.pixelbrew.koun.api.models.CaptureSummary
import com.pixelbrew.koun.core.CaptureStore
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.LocalCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.time.Instant

/** A line of the capture list: what the phone has, what the server has, or both. */
data class CaptureRow(val id: String, val local: LocalCapture?, val server: CaptureSummary?) {
    val recordedAt: Instant
        get() = server?.recordedAt?.toInstant() ?: local?.let { Instant.ofEpochMilli(it.recordedAt) } ?: Instant.EPOCH
}

/** The captures this phone knows, as the screens show them. Every change goes through here, so they follow. */
class CaptureLibrary(val store: CaptureStore, private val cacheFile: File) {
    private val lock = Any()
    private val json = Serializer.kotlinxSerializationJson
    private val listSerializer = ListSerializer(CaptureSummary.serializer())
    private val state = MutableStateFlow(store.all())
    private val serverState = MutableStateFlow(
        runCatching { json.decodeFromString(listSerializer, cacheFile.readText()) }.getOrDefault(emptyList()),
    )
    private val serverErrorState = MutableStateFlow<String?>(null)

    /** Newest first. */
    val local: StateFlow<List<LocalCapture>> = state.asStateFlow()

    /** The server's captures, as `listCaptures` sorts them: newest first. */
    val server: StateFlow<List<CaptureSummary>> = serverState.asStateFlow()

    /** Why the last refresh failed. */
    val serverError: StateFlow<String?> = serverErrorState.asStateFlow()

    suspend fun refresh() {
        val client = KounApp.instance.settings.client
        if (client == null) {
            serverErrorState.value = KounException.NotConfigured().message
            return
        }
        try {
            serverState.value = client.captures()
            serverErrorState.value = null
            saveCache()
        } catch (error: KounException) {
            serverErrorState.value = error.message
        }
    }

    /** A capture the server just returned, merged into the list. */
    suspend fun merge(detail: CaptureDetail) {
        val summary = CaptureSummary(
            id = detail.id, recordedAt = detail.recordedAt, receivedAt = detail.receivedAt, audioMime = detail.audioMime,
            status = detail.status, transcript = detail.transcript, error = detail.error, reviewId = detail.reviewId,
            question = detail.question, items = detail.items,
        )
        val list = serverState.value
        val index = list.indexOfFirst { it.id == detail.id }
        if (index >= 0 && list[index] == summary) return
        serverState.value = if (index >= 0) list.toMutableList().apply { set(index, summary) } else listOf(summary) + list
        saveCache()
    }

    /** A failed capture, deleted from the server and from the phone. */
    suspend fun deleteFailed(id: String) {
        val client = KounApp.instance.settings.client ?: throw KounException.NotConfigured()
        client.delete(id)
        serverState.value = serverState.value.filterNot { it.id.toString() == id }
        saveCache()
        withContext(Dispatchers.IO) { delete(id) }
    }

    /** A new server: the list came from the old one. */
    fun clearServer() {
        serverState.value = emptyList()
        serverErrorState.value = null
        cacheFile.delete()
    }

    private suspend fun saveCache() {
        val list = serverState.value
        withContext(Dispatchers.IO) {
            runCatching {
                val temporary = File(cacheFile.parentFile, ".${cacheFile.name}.tmp")
                temporary.writeText(json.encodeToString(listSerializer, list))
                temporary.renameTo(cacheFile)
            }.onFailure { Log.w("CaptureLibrary", "Caching the captures failed", it) }
        }
    }

    /** When the capture [id] was recorded, from the server or from this phone. */
    fun recordedAt(id: String): Instant? =
        serverState.value.firstOrNull { it.id.toString() == id }?.recordedAt?.toInstant()
            ?: state.value.firstOrNull { it.id == id }?.let { Instant.ofEpochMilli(it.recordedAt) }

    fun row(id: String): CaptureRow? = rows(state.value, serverState.value).firstOrNull { it.id == id }

    fun save(capture: LocalCapture) = synchronized(lock) {
        store.save(capture)
        state.value = store.all()
    }

    /** Changes the capture saved under [id], if it is still there. */
    fun update(id: String, change: (LocalCapture) -> LocalCapture): LocalCapture? = synchronized(lock) {
        store.update(id, change).also { state.value = store.all() }
    }

    fun delete(id: String) = synchronized(lock) {
        store.delete(id)
        state.value = store.all()
    }

    fun purgeConfirmed() = synchronized(lock) {
        store.purgeConfirmed()
        state.value = store.all()
    }

    companion object {
        /** The server's captures with what this phone has of them, and the ones it has not sent yet; newest first. */
        fun rows(local: List<LocalCapture>, server: List<CaptureSummary>): List<CaptureRow> {
            val locals = local.associateBy { it.id }.toMutableMap()
            val rows = server.map { capture ->
                val id = capture.id.toString()
                CaptureRow(id, locals.remove(id), capture)
            }
            // Confirmed captures the list does not show yet stay visible until the next refresh.
            return (rows + locals.values.map { CaptureRow(it.id, it, null) }).sortedByDescending { it.recordedAt }
        }
    }
}
