package com.pixelbrew.koun.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields

// Days are calendar days without a time zone, as the server writes them (`2026-12-30`): those of the
// server's time zone, shown as they are.

/** `2026-12-30`, or null. */
fun parseDay(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

/** 0 for Monday … 6 for Sunday. */
val LocalDate.weekdayFromMonday: Int get() = dayOfWeek.value - 1

/** The Monday of its week. */
val LocalDate.monday: LocalDate get() = minusDays(weekdayFromMonday.toLong())

/** ISO 8601 week number. */
val LocalDate.isoWeek: Int get() = get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)

/** Days from this one to [other]: positive when [other] is later. */
fun LocalDate.daysTo(other: LocalDate): Int = ChronoUnit.DAYS.between(this, other).toInt()
