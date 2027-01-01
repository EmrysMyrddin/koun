package com.pixelbrew.koun.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.concurrent.TimeUnit

/** `GET /api/events`: what changes on the server, as it happens. */
object LiveChanges {
    /** Sent by [connect] once the stream is open, before any event. */
    const val OPENED = "open"

    /** Reload everything: events may have been missed. */
    const val RESYNC = "resync"

    /**
     * The name of each event (`capture`, `item`, `review`, `resync`), after [OPENED]. Ends when the server
     * closes the stream, with an error when the connection drops; reconnecting is up to the caller.
     */
    fun connect(client: KounClient): Flow<String> = callbackFlow {
        val request = Request.Builder()
            .url(client.config.url("api/events"))
            .header("Authorization", "Bearer ${client.config.apiKey}")
            .header("Accept", "text/event-stream")
            .build()
        // The server sends a keep-alive every 15 s.
        val http = client.http.newBuilder().readTimeout(45, TimeUnit.SECONDS).build()
        val source = EventSources.createFactory(http).newEventSource(
            request,
            object : EventSourceListener() {
                override fun onOpen(eventSource: EventSource, response: Response) {
                    trySend(OPENED)
                }

                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    trySend(type ?: "message")
                }

                override fun onClosed(eventSource: EventSource) {
                    close()
                }

                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    close(
                        when {
                            response?.code == 401 -> KounException.Unauthorized()
                            response != null && !response.isSuccessful -> KounException.Server(response.code, "")
                            t is IOException -> KounException.network(t)
                            else -> KounException.Network("Flux interrompu.")
                        },
                    )
                }
            },
        )
        awaitClose { source.cancel() }
    }

    /**
     * Event names for as long as it is collected, reconnecting after 1 s, 2 s… up to 30 s when the stream
     * ends. Each connection starts with [RESYNC], since events may have been missed before it; [onLive] says
     * whether the stream is open.
     */
    fun follow(client: KounClient, maxDelayMillis: Long = 30_000, onLive: (Boolean) -> Unit = {}): Flow<String> = flow {
        var failures = 0
        try {
            while (true) {
                try {
                    connect(client).collect { name ->
                        if (name == OPENED) {
                            failures = 0
                            onLive(true)
                            emit(RESYNC)
                        } else {
                            emit(name)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: KounException) {
                }
                onLive(false)
                failures += 1
                delay(minOf(1_000L shl minOf(failures - 1, 5), maxDelayMillis))
            }
        } finally {
            onLive(false)
        }
    }
}
