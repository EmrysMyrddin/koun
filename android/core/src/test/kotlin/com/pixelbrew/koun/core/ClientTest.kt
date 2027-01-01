package com.pixelbrew.koun.core

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ClientTest {
    private val server = MockWebServer()
    private lateinit var client: KounClient

    @Before
    fun start() {
        server.start()
        client = KounClient(ServerConfig(server.url("/").toString(), "secret"))
    }

    @After
    fun stop() {
        server.close()
    }

    @Test
    fun showsTheServersMessages() = runBlocking {
        server.enqueue(MockResponse.Builder().code(409).body("Ce message n'a pas échoué.\n").build())
        server.enqueue(MockResponse.Builder().code(401).build())
        val conflict = runCatching { client.delete("9a86f079-7d89-4ec3-8629-4183328f66a1") }.exceptionOrNull()
        assertEquals("Ce message n'a pas échoué.", conflict?.message)
        assertTrue(conflict is KounException.Server && conflict.status == 409)
        val refused = runCatching { client.captures() }.exceptionOrNull()
        assertTrue(refused is KounException.Unauthorized)
        assertEquals("Bearer secret", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun followsTheEventsAndResyncsAfterAReconnection() = runBlocking {
        fun stream(body: String) = MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build()
        server.enqueue(stream(": keep-alive\n\nevent: capture\ndata: {\"type\":\"capture\",\"id\":\"x\"}\n\n"))
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(stream("event: item\ndata: {\"type\":\"item\",\"id\":72,\"capture_id\":null}\n\n"))

        val live = mutableListOf<Boolean>()
        val names = withTimeout(10_000) { LiveChanges.follow(client, maxDelayMillis = 50) { live += it }.take(4).toList() }
        assertEquals(listOf(LiveChanges.RESYNC, "capture", LiveChanges.RESYNC, "item"), names)
        assertEquals(listOf(true, false, false, true, false), live)
        assertEquals("text/event-stream", server.takeRequest().headers["Accept"])
    }
}

/** Against a running server: `KOUN_TEST_URL=http://127.0.0.1:8092 KOUN_TEST_KEY=… ./gradlew :core:test`. */
class ServerTest {
    private val url = System.getenv("KOUN_TEST_URL")
    private val key = System.getenv("KOUN_TEST_KEY").orEmpty()

    @Test
    fun uploadsIdempotentlyAndReadsBack() = runBlocking {
        assumeTrue(url != null)
        val config = ServerConfig(url!!, key)
        val directory = Files.createTempDirectory("koun-tests").toFile()
        val audio = File(directory, "a.m4a").apply { writeBytes(ByteArray(2048) { it.toByte() }) }
        val capture = LocalCapture.start().copy(state = LocalCapture.State.Pending)
        val client = KounClient(config)

        for (expected in listOf(201, 200)) {
            client.http.newCall(CaptureUpload.request(capture, audio, config)).execute().use { response ->
                assertEquals(response.body.string(), expected, response.code)
            }
        }
        assertTrue(client.captures().any { it.id.toString() == capture.id })
        val detail = client.capture(capture.id)
        assertEquals("audio/mp4", detail.audioMime)
        assertEquals(capture.recordedAtString, KounDates.rfc3339(detail.recordedAt.toInstant(), capture.utcOffset))
        val downloaded = client.downloadAudio(capture.id, File(directory, "download"))
        assertTrue(downloaded.readBytes().contentEquals(audio.readBytes()))
        val refused = runCatching { KounClient(ServerConfig(url, "wrong")).captures() }.exceptionOrNull()
        assertTrue(refused is KounException.Unauthorized)
    }
}
