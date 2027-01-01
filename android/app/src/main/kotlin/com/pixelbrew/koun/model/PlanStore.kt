package com.pixelbrew.koun.model

import android.util.Log
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.infrastructure.Serializer
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.api.models.Now
import com.pixelbrew.koun.api.models.ReviewerStatus
import com.pixelbrew.koun.core.KounClient
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.LiveChanges
import com.pixelbrew.koun.core.Timing
import com.pixelbrew.koun.core.daysTo
import com.pixelbrew.koun.core.setting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Instant
import java.time.LocalDate

/**
 * What there is to do: "Maintenant", the agenda's days and the reviewer, kept up to date while the app is open. Actions on items
 * go through here, so that every screen shows them. Everything here runs on the main thread.
 */
object PlanStore {
    private const val TAG = "PlanStore"
    private val app get() = KounApp.instance
    private val client: KounClient? get() = app.settings.client
    private val json = Serializer.kotlinxSerializationJson
    private val cacheFile get() = File(app.filesDir, "now.json")

    private val nowState = MutableStateFlow<Now?>(null)
    private val loadedAtState = MutableStateFlow<Instant?>(null)
    private val nowErrorState = MutableStateFlow<String?>(null)
    private val reviewerState = MutableStateFlow<ReviewerStatus?>(null)
    private val revisionState = MutableStateFlow(0)
    private val pendingState = MutableStateFlow<Map<Long, ItemState>>(emptyMap())
    private val daysState = MutableStateFlow<Map<LocalDate, List<ItemRecord>>>(emptyMap())

    val now: StateFlow<Now?> = nowState.asStateFlow()

    /** When [now] last came from the server; older when shown from the cache. */
    val nowLoadedAt: StateFlow<Instant?> = loadedAtState.asStateFlow()
    val nowError: StateFlow<String?> = nowErrorState.asStateFlow()
    val reviewer: StateFlow<ReviewerStatus?> = reviewerState.asStateFlow()

    /** Bumped after each reload: open screens reload what they show. */
    val revision: StateFlow<Int> = revisionState.asStateFlow()

    /** Items changed here, shown in their new state until the screens have the server's. */
    val pending: StateFlow<Map<Long, ItemState>> = pendingState.asStateFlow()

    /** The agenda's items by day, for the weeks loaded. A loaded day without items has an empty list. */
    val days: StateFlow<Map<LocalDate, List<ItemRecord>>> = daysState.asStateFlow()

    /** Connected to the server's live updates: screens need not poll. */
    val isLive = MutableStateFlow(false)

    /** The last action that failed, for the "Action impossible" alert. */
    val actionError = MutableStateFlow<String?>(null)

    /** Rows playing their animation: reloads wait, so that the lists do not move under them. */
    private var settling = 0

    /** Bumped on each change made here: an answer the server sent before it is out of date. */
    private var localChanges = 0
    private var refreshJob: Job? = null
    private val loadedWeeks = mutableSetOf<LocalDate>()

    /** The weeks the agenda shows, reloaded on changes. */
    private var agendaWindow: Pair<LocalDate, LocalDate>? = null

    fun state(of: ItemRecord): ItemState = pendingState.value[of.id] ?: of.state

    /** The plan saved by the last launch, to show something before the server answers. */
    suspend fun loadCache() {
        if (nowState.value != null) return
        val cached = withContext(Dispatchers.IO) {
            runCatching { json.decodeFromString(CachedNow.serializer(), cacheFile.readText()) }.getOrNull()
        } ?: return
        if (nowState.value == null) {
            nowState.value = cached.plan
            loadedAtState.value = Instant.ofEpochMilli(cached.loadedAt)
        }
    }

    // Loading

    suspend fun refreshNow() {
        val client = client ?: run {
            nowErrorState.value = KounException.NotConfigured().message
            return
        }
        val changes = localChanges
        try {
            val plan = client.now()
            if (changes != localChanges || settling > 0) return
            val loaded = Instant.now()
            nowState.value = plan
            loadedAtState.value = loaded
            nowErrorState.value = null
            withContext(Dispatchers.IO) {
                runCatching {
                    val temporary = File(cacheFile.parentFile, ".now.json.tmp")
                    temporary.writeText(json.encodeToString(CachedNow.serializer(), CachedNow(plan, loaded.toEpochMilli())))
                    temporary.renameTo(cacheFile)
                }.onFailure { Log.w(TAG, "Caching the plan failed", it) }
            }
        } catch (error: KounException) {
            nowErrorState.value = error.message
        }
    }

    suspend fun refreshReviewer() {
        reviewerState.value = try {
            client?.reviewer()
        } catch (_: KounException) {
            null
        }
    }

    /** Loads the weeks from [first] to [last] (their Mondays) that are not loaded yet. */
    suspend fun showWeeks(first: LocalDate, last: LocalDate) {
        agendaWindow = first to last
        val missing = (0..first.daysTo(last) / 7).map { first.plusWeeks(it.toLong()) }.filter { it !in loadedWeeks }
        val from = missing.firstOrNull() ?: return
        val to = missing.last()
        val client = client ?: return
        loadedWeeks += missing
        try {
            val records = client.items(from, to.plusDays(6))
            val found = records.filter { it.dueDate != null }.groupBy { it.dueDate!! }
            daysState.value = daysState.value.toMutableMap().apply {
                for (offset in 0 until from.daysTo(to) + 7) {
                    val day = from.plusDays(offset.toLong())
                    put(day, Timing.timedFirst(found[day].orEmpty()))
                }
            }
        } catch (_: KounException) {
            loadedWeeks -= missing.toSet()
        }
    }

    private suspend fun reloadAgenda() {
        loadedWeeks.clear()
        agendaWindow?.let { (first, last) -> showWeeks(first, last) }
    }

    /** Everything, now. */
    suspend fun refreshAll() {
        coroutineScope {
            launch { refreshNow() }
            launch { app.library.refresh() }
            launch { refreshReviewer() }
            launch { reloadAgenda() }
        }
        revisionState.value += 1
    }

    /** Changes often come in bursts (an item, then its capture): one reload for all of them. */
    fun scheduleRefresh() {
        refreshJob?.cancel()
        refreshJob = app.scope.launch {
            delay(300)
            while (settling > 0) delay(100)
            refreshAll()
        }
    }

    /**
     * Follows the server's changes for as long as it runs (while the app is in front), reconnecting when the
     * connection drops, and starting over with a new server.
     */
    suspend fun listen() {
        app.settings.config.collectLatest {
            val client = client ?: return@collectLatest
            // Each connection starts with a resync: what changed while not listening.
            LiveChanges.follow(client) { isLive.value = it }.collect { scheduleRefresh() }
        }
    }

    /** A new server: what was shown came from the old one. */
    fun serverChanged() {
        nowState.value = null
        loadedAtState.value = null
        reviewerState.value = null
        pendingState.value = emptyMap()
        daysState.value = emptyMap()
        loadedWeeks.clear()
        app.library.clearServer()
        app.scope.launch(Dispatchers.IO) { cacheFile.delete() }
        scheduleRefresh()
    }

    // Actions

    /**
     * Shows the change at once and tells the server meanwhile. The row stays in place while it plays its
     * animation, then moves (done to "Fait aujourd'hui"). If the server refuses, it goes back as it was.
     */
    fun set(record: ItemRecord, state: ItemState) {
        val client = client ?: return
        app.scope.launch {
            pendingState.value += record.id to state
            localChanges += 1
            settling += 1
            val sending = async {
                try {
                    when (state) {
                        ItemState.done -> client.complete(record.id)
                        ItemState.cancelled -> client.cancel(record.id)
                        else -> client.reopen(record.id)
                    }
                    null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    error
                }
            }
            try {
                delay(if (state == ItemState.done) 2_600 else 350)
                localChanges += 1
                nowState.value = nowState.value?.setting(record, state)
                showInAgenda(record, state)
            } finally {
                settling -= 1
            }

            val error = sending.await()
            if (error != null) {
                // Back as it was, even if the server cannot be reached to say so.
                actionError.value = error.message ?: "Erreur inconnue."
                pendingState.value -= record.id
                localChanges += 1
                nowState.value = nowState.value?.setting(record, record.state)
                showInAgenda(record, record.state)
                scheduleRefresh()
                return@launch
            }
            scheduleRefresh()
            // Until the screens have reloaded.
            delay(10_000)
            if (pendingState.value[record.id] == state) pendingState.value -= record.id
        }
    }

    private fun showInAgenda(record: ItemRecord, state: ItemState) {
        val day = record.dueDate ?: return
        val records = daysState.value[day] ?: return
        val changed = if (state == ItemState.cancelled) {
            records.filterNot { it.id == record.id }
        } else {
            records.map { if (it.id == record.id) it.copy(state = state) else it }
        }
        daysState.value += day to changed
    }

    /** A message to the reviewer about a capture. Whether it went through. */
    suspend fun send(text: String, capture: String): Boolean = perform { it.send(text, capture) }

    suspend fun clearQuestion(capture: String): Boolean = perform { it.clearQuestion(capture) }

    suspend fun retry(capture: String): Boolean = perform { it.retry(capture) }

    suspend fun runReview(): Boolean = perform { it.runReview() }

    private suspend fun perform(action: suspend (KounClient) -> Unit): Boolean {
        val client = client ?: return false
        return try {
            action(client)
            true
        } catch (error: KounException) {
            actionError.value = error.message
            false
        } finally {
            scheduleRefresh()
        }
    }
}

@Serializable
private class CachedNow(val plan: Now, val loadedAt: Long)
