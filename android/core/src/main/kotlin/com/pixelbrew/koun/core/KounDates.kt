package com.pixelbrew.koun.core

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

object KounDates {
    /** RFC 3339 with the given UTC offset, without fractional seconds: `2026-12-28T23:30:00+01:00`. */
    fun rfc3339(instant: Instant, utcOffsetSeconds: Int): String =
        OffsetDateTime.ofInstant(instant.truncatedTo(ChronoUnit.SECONDS), ZoneOffset.ofTotalSeconds(utcOffsetSeconds))
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /**
     * The server's timestamps, which may carry up to nanoseconds (`2026-12-28T22:28:09.377997246Z`) or none
     * (`2026-12-28T23:30:00+01:00`).
     */
    fun parse(text: String): OffsetDateTime? = runCatching { OffsetDateTime.parse(text) }.getOrNull()

    // Item dates are local, without offset, prefixed with a French weekday: `vendredi 2027-01-01 13:30`.

    /** The day of a `Day` or a `DayTime`, and its time ("13:30") when there is one. */
    fun itemDay(text: String): Pair<LocalDate, String?>? {
        val parts = text.trim().split(' ').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val day = parseDay(parts[1]) ?: return null
        val time = parts.getOrNull(2)?.let { normalizeTime(it) ?: return null }
        return day to time
    }

    /** `ven. 1 janv.` or `ven. 1 janv. à 13:30`; the raw string when it cannot be read. */
    fun displayItemDate(text: String, time: String? = null): String {
        val (day, own) = itemDay(text) ?: return text
        val at = time?.let(::normalizeTime) ?: own
        val date = "${French.weekdayAbbreviated(day)} ${day.dayOfMonth} ${French.monthShort(day)}"
        return if (at != null) "$date à $at" else date
    }

    /** "9:05" → "09:05". */
    private fun normalizeTime(text: String): String? {
        val parts = text.split(':').map { it.toIntOrNull() ?: return null }
        if (parts.size != 2 || parts[0] !in 0..23 || parts[1] !in 0..59) return null
        return "%02d:%02d".format(parts[0], parts[1])
    }
}
