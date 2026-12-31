package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.models.Actor
import com.pixelbrew.koun.api.models.DoneItem
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.api.models.Now
import java.time.LocalDate
import java.time.OffsetDateTime

// `GET /api/now`: what is left to do, grouped by when (docs/api.md).

/** Nothing open at all. */
val Now.isEmpty: Boolean
    get() = questions.isEmpty() && overdue.isEmpty() && today.isEmpty() && upcoming.isEmpty() && importantLater.isEmpty() &&
        undated.isEmpty() && agents.isEmpty()

/** Every item shown, for lookups. */
val Now.records: List<ItemRecord>
    get() = overdue + today + upcoming + importantLater + undated + agents + doneToday.map { it.record }

/**
 * The plan once the user sets [record] to [state], without waiting for the server: done goes to "Fait
 * aujourd'hui", cancelled goes away, reopened goes back to its group. The server's next answer replaces it.
 */
fun Now.setting(record: ItemRecord, state: ItemState, at: OffsetDateTime = OffsetDateTime.now()): Now {
    val id = record.id
    fun List<ItemRecord>.without() = filterNot { it.id == id }
    val plan = copy(
        overdue = overdue.without(),
        today = today.without(),
        upcoming = upcoming.without(),
        importantLater = importantLater.without(),
        undated = undated.without(),
        agents = agents.without(),
        doneToday = doneToday.filterNot { it.id == id },
    )
    val changed = record.copy(state = state)
    return when (state) {
        ItemState.done -> plan.copy(doneToday = listOf(changed.completed(Actor.user, at)) + plan.doneToday)
        ItemState.active -> plan.placing(changed)
        else -> plan
    }
}

private val farAway = LocalDate.of(9999, 12, 31)
private val serverOrder = compareBy<ItemRecord>({ it.dueDate ?: farAway }, { it.dueTime ?: "" }, { it.id })

/** Into its group, as the server sorts them (`server/src/now.rs`): by day, then time, then age. */
private fun Now.placing(record: ItemRecord): Now {
    fun List<ItemRecord>.with(): List<ItemRecord> {
        val index = indexOfFirst { serverOrder.compare(it, record) > 0 }.takeIf { it >= 0 } ?: size
        return toMutableList().apply { add(index, record) }
    }
    val due = record.dueDate
    return when {
        record.kind == ItemKind.complex -> copy(agents = agents.with())
        due == null -> if (record.kind == ItemKind.todo) copy(undated = undated.with()) else this
        due < date -> copy(overdue = overdue.with())
        due == date -> copy(today = today.with())
        due <= upcomingUntil -> copy(upcoming = upcoming.with())
        record.item.isImportant -> copy(importantLater = importantLater.with())
        else -> copy(laterCount = laterCount + 1)
    }
}

/** The item of a [DoneItem], which the schema gives without sharing a type with [ItemRecord]. */
val DoneItem.record: ItemRecord
    get() = ItemRecord(
        id = id, captureId = captureId, kind = kind, item = item, doubt = doubt, state = state,
        userLocked = userLocked, taskRef = taskRef, dueDate = dueDate, dueTime = dueTime,
        createdAt = createdAt, updatedAt = updatedAt,
    )

fun ItemRecord.completed(by: Actor, at: OffsetDateTime): DoneItem = DoneItem(
    id = id, captureId = captureId, kind = kind, item = item, doubt = doubt, state = state,
    userLocked = userLocked, taskRef = taskRef, dueDate = dueDate, dueTime = dueTime,
    createdAt = createdAt, updatedAt = updatedAt, completedBy = by, completedAt = at,
)
