package com.pixelbrew.koun.model

import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.models.CaptureSummary
import com.pixelbrew.koun.core.CaptureStore
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.LocalCapture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

/** The captures this phone knows, as the screens show them. Every change goes through here, so they follow. */
class CaptureLibrary(val store: CaptureStore) {
    private val lock = Any()
    private val state = MutableStateFlow(store.all())
    private val serverState = MutableStateFlow<List<CaptureSummary>>(emptyList())
    private val serverErrorState = MutableStateFlow<String?>(null)

    /** Newest first. */
    val local: StateFlow<List<LocalCapture>> = state.asStateFlow()

    /** The server's captures, as `listCaptures` sorts them. */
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
        } catch (error: KounException) {
            serverErrorState.value = error.message
        }
    }

    /** When the capture [id] was recorded, from the server or from this phone. */
    fun recordedAt(id: String): Instant? =
        serverState.value.firstOrNull { it.id.toString() == id }?.recordedAt?.toInstant()
            ?: state.value.firstOrNull { it.id == id }?.let { Instant.ofEpochMilli(it.recordedAt) }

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
}
