package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.models.Actor
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Today and the time of day ("10:30"), which the lists compare items against. */
data class Clock(val today: LocalDate, val time: String, val zone: ZoneId = ZoneId.systemDefault()) {
    val minutes: Int get() = minutes(time) ?: 0

    companion object {
        fun now(zone: ZoneId = ZoneId.systemDefault()): Clock {
            val now = Instant.now()
            return Clock(now.atZone(zone).toLocalDate(), French.time(now, zone), zone)
        }

        /** "13:30" → 810. */
        fun minutes(time: String): Int? {
            val parts = time.split(':').mapNotNull { it.toIntOrNull() }
            return if (parts.size == 2) parts[0] * 60 + parts[1] else null
        }
    }
}

/** The time column of a task line: "14:00", "Toute la journée", "Lun. 28" and "il y a 2 jours"… */
data class When(val text: String = "", val sub: String? = null, val late: Boolean = false) {
    companion object {
        /** Its time on its day: "14:00", or the whole day. */
        fun time(record: ItemRecord): When = when {
            record.dueTime != null -> When(record.dueTime!!)
            record.kind == ItemKind.event -> When("Toute la journée")
            else -> When("Dans la journée")
        }

        /** Late, in "En retard": the day it was due. */
        fun overdue(record: ItemRecord, clock: Clock): When {
            val date = record.dueDate ?: clock.today
            val days = date.daysTo(clock.today)
            val text = if (days < 7) French.weekdayDay(date) else French.shortDate(date, clock.today)
            return When(text, French.daysAgo(days), late = true)
        }

        /** Today: its time, and how late it is once passed. */
        fun today(record: ItemRecord, clock: Clock): When {
            val start = time(record)
            if (!Timing.isLate(record, clock)) return start
            val due = record.dueTime?.let(Clock::minutes)
            return start.copy(late = true, sub = due?.let { French.minutesAgo(clock.minutes - it) } ?: start.sub)
        }

        /** Important, further than the next days. */
        fun later(record: ItemRecord, clock: Clock): When {
            val date = record.dueDate ?: clock.today
            return When(French.weekdayDate(date, clock.today), French.daysAway(clock.today.daysTo(date)))
        }

        /** A day of the agenda. */
        fun agenda(record: ItemRecord, clock: Clock): When {
            val start = time(record)
            val date = record.dueDate
            return when {
                Timing.isLate(record, clock) ->
                    start.copy(late = true, text = if (date != null && date < clock.today) "En retard" else start.text)
                // Past events are over, nothing to do.
                record.kind == ItemKind.event && date != null && date < clock.today -> start.copy(sub = "passé")
                else -> start
            }
        }
    }
}

object Timing {
    /** Timed items first, in time order, then the ones for the whole day: they are the ones to fit in. */
    fun timedFirst(records: List<ItemRecord>): List<ItemRecord> =
        records.filter { it.dueTime != null } + records.filter { it.dueTime == null }

    /** Active and late: a todo or reminder whose day, or time today, has passed. Events are over, not late. */
    fun isLate(record: ItemRecord, clock: Clock): Boolean {
        val date = record.dueDate ?: return false
        if (record.state != ItemState.active || (record.kind != ItemKind.todo && record.kind != ItemKind.reminder)) return false
        if (date < clock.today) return true
        val time = record.dueTime ?: return false
        return date == clock.today && time <= clock.time
    }

    /**
     * Where the "now" line goes among today's items, already in [timedFirst] order: before the first one still
     * ahead. `null` when nothing has a time.
     */
    fun nowLineIndex(ordered: List<ItemRecord>, clock: Clock): Int? {
        if (ordered.none { it.dueTime != null }) return null
        val index = ordered.indexOfFirst { record -> record.dueTime?.let { it > clock.time } ?: true }
        return if (index >= 0) index else ordered.size
    }

    /** The next days grouped by day, each in [timedFirst] order. */
    fun byDay(records: List<ItemRecord>): List<Pair<LocalDate, List<ItemRecord>>> {
        val days = mutableListOf<Pair<LocalDate, MutableList<ItemRecord>>>()
        for (record in records) {
            val date = record.dueDate ?: continue
            if (days.lastOrNull()?.first == date) days.last().second.add(record) else days.add(date to mutableListOf(record))
        }
        return days.map { (day, list) -> day to timedFirst(list) }
    }

    /** Who closed an item, as "Fait aujourd'hui" says it. */
    fun completedBy(actor: Actor): String = when (actor) {
        Actor.user -> "par vous"
        Actor.agent -> "par l'agent"
        Actor.reviewer -> "par le relecteur"
        Actor.classifier -> "dès le message"
        else -> ""
    }
}
