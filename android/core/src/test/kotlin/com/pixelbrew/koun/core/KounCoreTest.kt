package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.infrastructure.Serializer
import com.pixelbrew.koun.api.models.Actor
import com.pixelbrew.koun.api.models.Capture
import com.pixelbrew.koun.api.models.CaptureDetail
import com.pixelbrew.koun.api.models.CaptureStatus
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.api.models.Now
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

// Ported from ios/KounCore/Tests/KounCoreTests/KounCoreTests.swift, with the same payloads. Fields the
// schema requires and the Swift payloads leave out are filled in: the generated models are strict.

private val json = Serializer.kotlinxSerializationJson
private fun day(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

class DatesTest {
    @Test
    fun formatsRecordedAtWithOffset() {
        val date = Instant.ofEpochSecond(1_798_497_000) // 2026-12-28T22:30:00Z
        assertEquals("2026-12-28T23:30:00+01:00", KounDates.rfc3339(date, 3600))
        assertEquals("2026-12-28T22:30:00Z", KounDates.rfc3339(date, 0))
    }

    @Test
    fun parsesServerTimestamps() {
        val nanos = KounDates.parse("2026-12-28T22:28:09.377997246Z")!!.toInstant()
        assertEquals(1_798_496_889L, nanos.epochSecond)
        assertEquals(377_997_246, nanos.nano)
        assertEquals(1_798_497_000L, KounDates.parse("2026-12-28T23:30:00+01:00")!!.toEpochSecond())
        assertNull(KounDates.parse("hier"))
    }

    @Test
    fun readsItemDates() {
        assertEquals(day(2027, 1, 1) to null, KounDates.itemDay("vendredi 2027-01-01"))
        assertEquals(day(2027, 1, 1) to "13:30", KounDates.itemDay("vendredi 2027-01-01 13:30"))
        assertEquals("ven. 1 janv. à 13:30", KounDates.displayItemDate("vendredi 2027-01-01 13:30"))
        assertEquals("lun. 4 janv. à 09:05", KounDates.displayItemDate("lundi 2027-01-04", time = "09:05"))
        assertEquals("n'importe quoi", KounDates.displayItemDate("n'importe quoi"))
        assertNull(KounDates.itemDay("lundi 2027-01-04")?.second)
    }
}

class ModelTest {
    @Test
    fun decodesCaptureDetail() {
        val text = """
        {
          "id": "58925cdd-1c5e-4a22-98b5-785da604a823",
          "recorded_at": "2026-12-28T23:30:00+01:00",
          "received_at": "2026-12-28T22:28:09.377997246Z",
          "audio_mime": "audio/mp4",
          "status": "needs_review",
          "transcript": "Rappelle-moi demain.",
          "error": null,
          "review_id": 6,
          "question": "Quel médecin ?",
          "items": [{
            "id": 72, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823", "kind": "reminder",
            "item": {"type": "reminder", "excerpt": "préviens-moi", "title": "Rappel médecin",
                     "at": "vendredi 2027-01-01 13:30", "insistence": "normal", "doubt": null},
            "doubt": null, "state": "active", "user_locked": false, "task_ref": null,
            "due_date": "2027-01-01", "due_time": "13:30",
            "created_at": "2026-12-28T18:00:22.073416498Z", "updated_at": "2026-12-28T18:00:22.073416498Z"
          }, {
            "id": 73, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823", "kind": "hologram",
            "item": {"type": "hologram", "title": "Plus tard"},
            "doubt": "?", "state": "done", "user_locked": true, "task_ref": "KOU-2", "due_date": null, "due_time": null,
            "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z"
          }],
          "changes": [{"id": 7, "item_id": 72, "at": "2026-12-28T18:00:22.073416498Z", "actor": "classifier",
                       "action": "created", "item": {"type": "note", "excerpt": "", "title": "x", "content": "y",
                       "tags": [], "doubt": null}, "reason": null}],
          "events": [{"id": 5, "at": "2026-12-28T18:00:22.073416498Z", "kind": "error", "message": "Oups",
                      "data": {"anything": [1, 2]}}],
          "messages": [{"id": 1, "at": "2026-12-28T22:30:00Z", "author": "reviewer", "question": true,
                        "text": "Quel médecin ?", "review_id": 6},
                       {"id": 2, "at": "2026-12-28T22:31:00Z", "author": "user", "question": false,
                        "text": "Le dentiste", "review_id": null}]
        }
        """
        val detail = json.decodeFromString<CaptureDetail>(text)
        assertEquals(CaptureStatus.needs_review, detail.status)
        assertEquals("Quel médecin ?", detail.question)
        val reminder = detail.items[0].item as Item.Reminder
        assertEquals("vendredi 2027-01-01 13:30", reminder.value.at)
        assertEquals("hologram", detail.items[1].item.type)
        assertEquals("hologram", detail.items[1].kindLabel)
        assertTrue(detail.items[1].userLocked)
        assertEquals(Actor.classifier, detail.changes[0].actor)
        assertTrue(detail.events[0].kind.isError)
        assertEquals(listOf(Actor.reviewer, Actor.user), detail.messages.map { it.author })
        assertTrue(detail.messages[0].question)
        assertNull(detail.messages[1].reviewId)
        assertTrue("the user's last message, unread", detail.isWaitingForReply(null))
    }

    @Test
    fun roundTripsCaptureThroughCache() {
        val text = """
        [{"id": "9a86f079-7d89-4ec3-8629-4183328f66a1", "recorded_at": "2026-12-28T23:30:00+01:00",
          "received_at": "2026-12-28T22:28:09.377Z", "audio_mime": "audio/mp4", "status": "teleporting",
          "transcript": null, "error": null, "review_id": null, "question": null}]
        """
        val captures = json.decodeFromString<List<Capture>>(text)
        assertEquals(CaptureStatus.unknown_default_open_api, captures[0].status)
        assertEquals(captures, json.decodeFromString<List<Capture>>(json.encodeToString(captures)))
    }
}

class ServerConfigTest {
    @Test
    fun readsSetupLink() {
        // As the server builds it (form-encoded).
        val config = ServerConfig.fromSetupLink("koun://setup?url=https%3A%2F%2Fkoun.example%3A8443%2F&key=a%2Bb%3D")!!
        assertEquals("https://koun.example:8443", config.baseUrl)
        assertEquals("a+b=", config.apiKey)
        assertEquals(
            "https://koun.example:8443/api/items?from=2026-12-28",
            config.url("api/items").newBuilder().addQueryParameter("from", "2026-12-28").build().toString(),
        )
        assertEquals("https://koun.example/base/api/captures", ServerConfig("https://koun.example/base", "k").url("api/captures").toString())

        assertNull(ServerConfig.fromSetupLink("koun://record"))
        assertNull(ServerConfig.fromSetupLink("koun://setup?url=ftp%3A%2F%2Fx&key=k"))
        assertNull(ServerConfig.fromSetupLink("koun://setup?url=http%3A%2F%2Fx"))
        assertFalse("the key stays out of logs", config.toString().contains(config.apiKey))
    }
}

class UploadTest {
    @Test
    fun classifiesResponses() {
        assertEquals(UploadOutcome.Confirmed, UploadOutcome.classify(201, null))
        assertEquals(UploadOutcome.Confirmed, UploadOutcome.classify(200, null))
        assertEquals(UploadOutcome.Retry("Clé API refusée."), UploadOutcome.classify(401, null))
        assertEquals(UploadOutcome.Retry("slow down"), UploadOutcome.classify(429, "slow down"))
        assertEquals(UploadOutcome.Retry("Erreur du serveur (503)."), UploadOutcome.classify(503, null))
        assertEquals(UploadOutcome.Rejected("too large"), UploadOutcome.classify(413, "too large\n"))
        assertTrue("a network error must be retried", UploadOutcome.classify(null, null) is UploadOutcome.Retry)
    }

    @Test
    fun writesMultipartBody() {
        val directory = Files.createTempDirectory("koun-tests").toFile()
        val audio = File(directory, "a.m4a").apply { writeBytes(byteArrayOf(0, 1, 2, -1)) }
        val capture = LocalCapture(
            id = "9a86f079-7d89-4ec3-8629-4183328f66a1", recordedAt = 1_798_497_000_000, utcOffset = 3600,
            state = LocalCapture.State.Pending,
        )
        val request = CaptureUpload.request(capture, audio, ServerConfig("https://koun.example/base", "secret"))

        assertEquals("https://koun.example/base/api/captures", request.url.toString())
        assertEquals("Bearer secret", request.header("Authorization"))
        val contentType = request.body!!.contentType().toString()
        val boundary = contentType.substringAfter("boundary=")
        assertTrue(contentType.startsWith("multipart/form-data"))

        val bytes = Buffer().also { request.body!!.writeTo(it) }.readByteArray()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text, text.startsWith("--$boundary\r\nContent-Disposition: form-data; name=\"id\"\r\n\r\n9a86f079-7d89-4ec3-8629-4183328f66a1\r\n"))
        assertTrue(text, text.contains("name=\"recorded_at\"\r\n\r\n2026-12-28T23:30:00+01:00\r\n"))
        assertTrue(text, text.contains("filename=\"9a86f079-7d89-4ec3-8629-4183328f66a1.m4a\"\r\nContent-Type: audio/mp4\r\n\r\n"))
        assertArrayEquals(
            byteArrayOf(0, 1, 2, -1) + "\r\n--$boundary--\r\n".toByteArray(),
            bytes.copyOfRange(bytes.size - 4 - boundary.length - 8, bytes.size),
        )
    }
}

class StoreTest {
    @Test
    fun savesListsAndPurges() {
        val store = CaptureStore(Files.createTempDirectory("koun-tests").toFile())
        val now = Instant.now()
        val old = LocalCapture.start(now.minusSeconds(100)).copy(
            state = LocalCapture.State.Confirmed, confirmedAt = now.minusSeconds(8 * 24 * 3600).toEpochMilli(),
        )
        val recent = LocalCapture.start(now).copy(state = LocalCapture.State.Pending)
        store.save(old)
        store.save(recent)
        store.audioFile(old.id).writeBytes(byteArrayOf(1))

        assertEquals(listOf(recent.id, old.id), store.all().map { it.id })
        assertEquals(recent, store.get(recent.id))
        assertEquals(recent.id, recent.id.lowercase())

        store.purgeConfirmed()
        assertEquals(listOf(recent.id), store.all().map { it.id })
        assertFalse(store.hasAudio(old.id))
    }
}

class DayTest {
    @Test
    fun countsDaysAndWeeks() {
        val day = parseDay("2026-12-29")!!
        assertEquals("2026-12-29", day.toString())
        assertEquals(1, day.weekdayFromMonday)
        assertEquals(day(2026, 12, 28), day.monday)
        assertEquals(day(2027, 1, 1), day.plusDays(3))
        assertEquals(day(2026, 12, 22), day.minusWeeks(1))
        assertEquals(38, day.daysTo(day(2027, 2, 5)))
        assertEquals(53, day(2027, 1, 3).isoWeek)
        assertEquals(1, day(2027, 1, 4).isoWeek)
        assertNull(parseDay("2026-13-01"))
        assertTrue(day(2026, 12, 31) < day(2027, 1, 1))
    }

    @Test
    fun takesTheDayInATimeZone() {
        val date = KounDates.parse("2026-12-29T23:30:00Z")!!.toInstant()
        assertEquals(day(2026, 12, 30), date.atZone(ZoneId.of("Europe/Paris")).toLocalDate())
        assertEquals(day(2026, 12, 29), date.atZone(ZoneOffset.UTC).toLocalDate())
    }
}

class FrenchTest {
    private val today = day(2026, 12, 29)

    @Test
    fun writesDatesLikeTheDashboard() {
        assertEquals("vendredi 1er janvier", French.longDate(day(2027, 1, 1), today))
        assertEquals("vendredi 3 décembre 2027", French.longDate(day(2027, 12, 3), today))
        assertEquals("Mer. 30 déc.", French.weekdayDate(day(2026, 12, 30), today))
        assertEquals("Lun. 28", French.weekdayDay(day(2026, 12, 28)))
        assertEquals("hier", French.relativeDay(day(2026, 12, 28), today))
        assertEquals("dans 3 semaines", French.daysAway(21))
        assertEquals("hier", French.daysAgo(1))
        assertEquals("1 h 30", French.duration(90))
        assertEquals("1 h", French.duration(60))
        assertEquals("il y a 2 h", French.minutesAgo(125))
        assertEquals("28 déc. – 7 févr.", French.range(day(2026, 12, 28), day(2027, 2, 7), today))
        assertEquals("4 janv. – 10 janv.", French.range(day(2027, 1, 4), day(2027, 1, 10), today))
    }

    @Test
    fun writesMomentsAndSources() {
        val paris = ZoneId.of("Europe/Paris")
        val yesterday = KounDates.parse("2026-12-28T17:02:00Z")!!.toInstant()
        assertEquals("hier, 18:02", French.moment(yesterday, today, paris))
        assertEquals("message d'hier, 18:02", French.source(yesterday, today, paris))
        val older = KounDates.parse("2026-12-26T08:00:00Z")!!.toInstant()
        assertEquals("message du 26 déc.", French.source(older, today, paris))
    }
}

private fun record(id: Long, kind: String, due: String?, time: String? = null, state: String = "active"): ItemRecord {
    val item = when (kind) {
        "reminder" -> """{"type": "reminder", "excerpt": "", "title": "n$id", "at": "mardi 2026-12-29 10:00", "insistence": "normal", "doubt": null}"""
        "event" -> """{"type": "event", "excerpt": "", "title": "n$id", "date": "mardi 2026-12-29", "time": null, "duration_minutes": null, "location": null, "doubt": null}"""
        else -> """{"type": "$kind", "excerpt": "", "title": "n$id", "due": null, "doubt": null}"""
    }
    return json.decodeFromString<ItemRecord>(
        """
        {"id": $id, "capture_id": null, "kind": "$kind", "item": $item,
         "doubt": null, "state": "$state", "user_locked": false, "task_ref": null,
         "due_date": ${due?.let { "\"$it\"" } ?: "null"}, "due_time": ${time?.let { "\"$it\"" } ?: "null"},
         "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-28T18:00:22Z"}
        """,
    )
}

class TimingTest {
    private val clock = Clock(day(2026, 12, 29), "10:30")

    @Test
    fun tellsWhatIsLate() {
        assertTrue(Timing.isLate(record(1, "todo", "2026-12-28"), clock))
        assertTrue(Timing.isLate(record(1, "reminder", "2026-12-29", "10:00"), clock))
        assertFalse(Timing.isLate(record(1, "reminder", "2026-12-29", "11:00"), clock))
        assertFalse(Timing.isLate(record(1, "event", "2026-12-28"), clock))
        assertFalse(Timing.isLate(record(1, "todo", "2026-12-28", state = "done"), clock))
        assertFalse(Timing.isLate(record(1, "todo", null), clock))
    }

    @Test
    fun writesTheTimeColumn() {
        assertEquals("Toute la journée", When.time(record(1, "event", "2026-12-29")).text)
        assertEquals("Dans la journée", When.time(record(1, "todo", "2026-12-29")).text)
        assertEquals(When("10:00", "il y a 30 min", late = true), When.today(record(1, "reminder", "2026-12-29", "10:00"), clock))
        assertEquals(When("Sam. 26", "il y a 3 jours", late = true), When.overdue(record(1, "todo", "2026-12-26"), clock))
        assertEquals(When("Mer. 20 janv.", "dans 3 semaines"), When.later(record(1, "reminder", "2027-01-20", "09:00"), clock))
        assertEquals("passé", When.agenda(record(1, "event", "2026-12-27", "09:00"), clock).sub)
        assertEquals(When("En retard", late = true), When.agenda(record(1, "todo", "2026-12-27"), clock))
    }

    @Test
    fun placesTheNowLine() {
        val ordered = Timing.timedFirst(
            listOf(record(1, "todo", "2026-12-29"), record(2, "reminder", "2026-12-29", "10:00"), record(3, "event", "2026-12-29", "14:00")),
        )
        assertEquals(listOf("10:00", "14:00", null), ordered.map { it.dueTime })
        assertEquals(1, Timing.nowLineIndex(ordered, clock))
        assertNull(Timing.nowLineIndex(listOf(record(1, "todo", "2026-12-29")), clock))
    }
}

class PlanTest {
    @Test
    fun decodesNowAndKeepsItInTheCache() {
        val item = """
        "id": 4, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823", "kind": "reminder",
        "item": {"type": "reminder", "excerpt": "", "title": "Garage", "at": "mardi 2026-12-29 10:00",
                 "insistence": "important", "doubt": null},
        "doubt": null, "state": "done", "user_locked": false, "task_ref": null,
        "due_date": "2026-12-29", "due_time": "10:00",
        "created_at": "2026-12-28T18:00:22Z", "updated_at": "2026-12-29T09:00:00Z"
        """
        val text = """
        {"date": "2026-12-29", "time": "10:30",
         "questions": [{"capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823",
                        "recorded_at": "2026-12-29T10:40:00+01:00", "question": "Ce samedi ?"}],
         "overdue": [], "today": [{$item}], "upcoming": [], "upcoming_until": "2027-01-05",
         "important_later": [], "later_count": 3, "undated": [], "agents": [],
         "done_today": [{$item, "completed_by": "user", "completed_at": "2026-12-29T09:00:00Z"}]}
        """
        val plan = json.decodeFromString<Now>(text)
        assertEquals(day(2027, 1, 5), plan.upcomingUntil)
        assertEquals("10:00", plan.today[0].dueTime)
        assertTrue(plan.today[0].item.isImportant)
        assertEquals(Actor.user, plan.doneToday[0].completedBy)
        assertEquals("Garage", plan.doneToday[0].record.title)
        assertEquals("Ce samedi ?", plan.questions[0].question)
        assertEquals(plan, json.decodeFromString<Now>(json.encodeToString(plan)))
    }

    @Test
    fun readsEventData() {
        val text = """{"reasoning": "Parce que.", "model_output": "{\"items\": []}", "applied": ["a", "b"]}"""
        val data = json.decodeFromString<Map<String, JsonElement>>(text)
        assertEquals("Parce que.", data["reasoning"]?.string)
        assertEquals(listOf("a", "b"), data["applied"]?.strings)
        assertEquals("{\n  \"items\": []\n}", data["model_output"]?.pretty())
    }
}

class LocalChangeTest {
    private fun plan(today: List<ItemRecord>, undated: List<ItemRecord>) = Now(
        date = day(2026, 12, 29), time = "10:30", questions = emptyList(), overdue = emptyList(), today = today,
        upcoming = emptyList(), upcomingUntil = day(2027, 1, 5), importantLater = emptyList(), laterCount = 0,
        undated = undated, agents = emptyList(), doneToday = emptyList(),
    )

    @Test
    fun movesAnItemWithoutTheServer() {
        val morning = record(1, "reminder", "2026-12-29", "09:00")
        val evening = record(2, "event", "2026-12-29", "19:00")
        val someday = record(3, "todo", null)
        val start = plan(today = listOf(morning, evening), undated = listOf(someday))

        val done = start.setting(morning, ItemState.done)
        assertEquals(listOf(2L), done.today.map { it.id })
        assertEquals(listOf(1L), done.doneToday.map { it.id })
        assertEquals(ItemState.done, done.doneToday[0].state)
        assertEquals(Actor.user, done.doneToday[0].completedBy)

        val reopened = done.setting(done.doneToday[0].record, ItemState.active)
        assertEquals(listOf(1L, 2L), reopened.today.map { it.id })
        assertEquals(ItemState.active, reopened.today[0].state)
        assertTrue(reopened.doneToday.isEmpty())

        val cancelled = start.setting(someday, ItemState.cancelled)
        assertTrue(cancelled.undated.isEmpty())
        assertTrue(cancelled.doneToday.isEmpty())
        assertEquals(ItemKind.todo, someday.kind)
    }
}
