package com.pixelbrew.koun.model

import com.pixelbrew.koun.core.CaptureStore
import com.pixelbrew.koun.core.LocalCapture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The captures this phone knows, as the screens show them. Every change goes through here, so they follow. */
class CaptureLibrary(val store: CaptureStore) {
    private val lock = Any()
    private val state = MutableStateFlow(store.all())

    /** Newest first. */
    val local: StateFlow<List<LocalCapture>> = state.asStateFlow()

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
