package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.infrastructure.Serializer
import com.pixelbrew.koun.api.models.CaptureDetail
import com.pixelbrew.koun.api.models.CaptureStatus
import com.pixelbrew.koun.api.models.CaptureSummary
import com.pixelbrew.koun.api.models.ChangeAction
import com.pixelbrew.koun.api.models.ItemInput
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.Now
import com.pixelbrew.koun.api.models.ReviewBatch
import com.pixelbrew.koun.api.models.ReviewerStatus
import com.pixelbrew.koun.api.models.TodoItem
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/** Responses of a real server (`src/test/resources/payloads`), read with the generated client's models. */
class PayloadTest {
    private val json = Serializer.kotlinxSerializationJson

    private fun payload(name: String) = javaClass.getResource("/payloads/$name.json")!!.readText()

    @Test
    fun decodesEveryResponse() {
        val now = json.decodeFromString<Now>(payload("now"))
        assertTrue(now.today.isNotEmpty() || now.upcoming.isNotEmpty())
        val captures = json.decodeFromString<List<CaptureSummary>>(payload("captures"))
        assertEquals(15, captures.size)
        val kinds = captures.flatMap { it.items }.map { it.item.type }.toSet()
        assertEquals(setOf("todo", "reminder", "event", "note", "complex"), kinds)
        assertTrue(captures.flatMap { it.items }.none { it.item is Item.Unknown })
        json.decodeFromString<List<ItemRecord>>(payload("items"))
        json.decodeFromString<ReviewerStatus>(payload("reviewer"))
        val review = json.decodeFromString<ReviewBatch>(payload("review"))
        assertTrue(review.captures.isNotEmpty())
    }

    @Test
    fun decodesACaptureWithItsHistory() {
        val detail = json.decodeFromString<CaptureDetail>(payload("capture-plombier"))
        assertEquals(CaptureStatus.done, detail.status)
        assertEquals(listOf(18L, 19L, 20L), detail.items.map { it.id })
        val reminder = detail.items.first { it.kind == ItemKind.reminder }.item
        assertTrue(reminder is Item.Reminder)
        val completed = detail.changes.first { it.action == ChangeAction.completed }
        assertNull("a change that only completes has no item", completed.item)
        assertTrue(detail.changes.filter { it.action == ChangeAction.created }.all { it.item != null })

        val failed = json.decodeFromString<CaptureDetail>(payload("capture-failed"))
        assertEquals(CaptureStatus.failed, failed.status)
        assertTrue(failed.error!!.isNotEmpty())
    }

    @Test
    fun keepsWhatItDoesNotKnow() {
        val record = json.decodeFromString<ItemRecord>(
            """
            {"id": 73, "capture_id": null, "kind": "hologram", "item": {"type": "hologram", "title": "Plus tard"},
             "doubt": "?", "state": "vanished", "user_locked": true, "task_ref": "KOU-2", "due_date": null,
             "due_time": null, "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z",
             "colour": "blue"}
            """,
        )
        assertEquals(ItemKind.unknown_default_open_api, record.kind)
        assertEquals("hologram", record.item.type)
        assertEquals("Plus tard", record.item.title)
        // A known type the app cannot read stays readable as far as it goes.
        val broken = json.decodeFromString<Item>("""{"type": "todo", "title": "Sans le reste"}""")
        assertTrue(broken is Item.Unknown)
        assertEquals("Sans le reste", broken.title)
    }

    @Test
    fun writesTheTypeOnce() {
        val input = ItemInput(Item.Todo(TodoItem(TodoItem.Type.todo, "appeler", "Appeler Gwen", "vendredi 2027-01-01", null)))
        val text = json.encodeToString(ItemInput.serializer(), input)
        assertEquals(1, Regex("\"type\"").findAll(text).count())
        val item = json.parseToJsonElement(text).jsonObject["item"]!!.jsonObject
        assertEquals("todo", item["type"]!!.jsonPrimitive.content)
        assertEquals(input, json.decodeFromString<ItemInput>(text))
    }

    @Test
    fun readsBothTimestampShapes() {
        val detail = json.decodeFromString<CaptureDetail>(
            payload("capture-plombier")
                .replace(Regex("\"received_at\":\"[^\"]+\""), "\"received_at\":\"2026-12-28T22:28:09.377997246Z\"")
                .replace(Regex("\"recorded_at\":\"[^\"]+\""), "\"recorded_at\":\"2026-12-28T23:30:00+01:00\""),
        )
        assertEquals(Instant.parse("2026-12-28T22:28:09.377997246Z"), detail.receivedAt.toInstant())
        assertEquals(ZoneOffset.ofHours(1), detail.recordedAt.offset)
        assertEquals(Instant.parse("2026-12-28T22:30:00Z"), detail.recordedAt.toInstant())
    }
}
