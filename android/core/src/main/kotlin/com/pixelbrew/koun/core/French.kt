package com.pixelbrew.koun.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** Dates and times written as the dashboard writes them (`server/src/dashboard/fr.rs`). */
object French {
    private val weekdays = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
    private val weekdaysAbbreviated = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim.")
    private val months = listOf(
        "janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre",
    )
    private val monthsShort = listOf("janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc.")

    /** Column heads of the agenda. */
    val weekdaysShort = listOf("Lun.", "Mar.", "Mer.", "Jeu.", "Ven.", "Sam.", "Dim.")

    fun capitalize(text: String): String = text.replaceFirstChar { it.uppercase() }

    /** "1er", "2"… */
    private fun number(day: LocalDate): String = if (day.dayOfMonth == 1) "1er" else day.dayOfMonth.toString()

    /** Within six months of today, the year goes without saying, even across New Year. */
    private fun withYear(text: String, day: LocalDate, today: LocalDate): String =
        if (abs(today.daysTo(day)) <= 183) text else "$text ${day.year}"

    fun weekday(day: LocalDate): String = weekdays[day.weekdayFromMonday]

    /** "ven." */
    fun weekdayAbbreviated(day: LocalDate): String = weekdaysAbbreviated[day.weekdayFromMonday]

    fun month(day: LocalDate): String = months[day.monthValue - 1]

    fun monthShort(day: LocalDate): String = monthsShort[day.monthValue - 1]

    /** "mardi 29 décembre", with the year when it is far from [today]. */
    fun longDate(day: LocalDate, today: LocalDate): String =
        withYear("${weekday(day)} ${number(day)} ${month(day)}", day, today)

    /** "29 déc." */
    fun shortDate(day: LocalDate, today: LocalDate): String = withYear("${day.dayOfMonth} ${monthShort(day)}", day, today)

    /** "Mer. 30 déc." */
    fun weekdayDate(day: LocalDate, today: LocalDate): String =
        "${weekdaysShort[day.weekdayFromMonday]} ${shortDate(day, today)}"

    /** "mercredi 30". */
    fun weekdayNumber(day: LocalDate): String = "${weekday(day)} ${number(day)}"

    /** "Lun. 28", for a day close to today. */
    fun weekdayDay(day: LocalDate): String = "${weekdaysShort[day.weekdayFromMonday]} ${day.dayOfMonth}"

    /** "aujourd'hui", "hier", "demain", or "mardi 29 décembre". */
    fun relativeDay(day: LocalDate, today: LocalDate): String = when (today.daysTo(day)) {
        0 -> "aujourd'hui"
        -1 -> "hier"
        1 -> "demain"
        else -> longDate(day, today)
    }

    private fun plural(count: Int, word: String): String = if (count > 1) "$count ${word}s" else "$count $word"

    /** For a day in the past: "hier", "il y a 3 jours", "il y a 2 semaines". */
    fun daysAgo(days: Int): String = when {
        days <= 0 -> "aujourd'hui"
        days == 1 -> "hier"
        days <= 13 -> "il y a $days jours"
        else -> "il y a ${plural(days / 7, "semaine")}"
    }

    /** For a day ahead: "demain", "dans 5 jours", "dans 3 semaines", "dans 2 mois". */
    fun daysAway(days: Int): String = when {
        days <= 0 -> "aujourd'hui"
        days == 1 -> "demain"
        days <= 13 -> "dans $days jours"
        days <= 59 -> "dans ${days / 7} semaines"
        else -> "dans ${days / 30} mois"
    }

    /** "il y a 5 min", "il y a 2 h". */
    fun minutesAgo(minutes: Int): String = when {
        minutes <= 0 -> "à l'instant"
        minutes <= 59 -> "il y a $minutes min"
        else -> "il y a ${minutes / 60} h"
    }

    /** "30 min", "1 h", "1 h 30". */
    fun duration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> "$m min"
            m == 0 -> "$h h"
            else -> "%d h %02d".format(h, m)
        }
    }

    /** "09:53". */
    fun time(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val local = instant.atZone(zone)
        return "%02d:%02d".format(local.hour, local.minute)
    }

    /** "09:53" today, "hier, 09:53", otherwise "29 déc., 09:53". */
    fun moment(instant: Instant, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = time(instant, zone)
        val day = instant.atZone(zone).toLocalDate()
        return when (day.daysTo(today)) {
            0 -> time
            1 -> "hier, $time"
            else -> "${shortDate(day, today)}, $time"
        }
    }

    /** The voice message an item comes from: "message de 09:52", "message d'hier, 18:02", "message du 26 déc.". */
    fun source(recorded: Instant, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val day = recorded.atZone(zone).toLocalDate()
        return when (day.daysTo(today)) {
            0 -> "message de ${time(recorded, zone)}"
            1 -> "message d'hier, ${time(recorded, zone)}"
            else -> "message du ${shortDate(day, today)}"
        }
    }

    /** The title of a range of days: "28 déc. – 7 févr.", the year once at the end when it must be written. */
    fun range(start: LocalDate, end: LocalDate, today: LocalDate): String {
        val from = if (start.year == end.year) "${start.dayOfMonth} ${monthShort(start)}" else shortDate(start, today)
        return "$from – ${shortDate(end, today)}"
    }

    /** "1 chose", "4 choses". */
    fun count(count: Int, word: String): String = plural(count, word)
}
