package com.pixelbrew.koun.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.api.models.Actor
import com.pixelbrew.koun.api.models.ChangeAction
import com.pixelbrew.koun.api.models.Insistence
import com.pixelbrew.koun.api.models.ItemChange
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.core.French
import com.pixelbrew.koun.core.Item
import com.pixelbrew.koun.core.KounDates
import com.pixelbrew.koun.core.label
import com.pixelbrew.koun.core.title
import com.pixelbrew.koun.model.PlanStore
import java.time.LocalDate

/** An item on its capture's page: everything about it, its history, and what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemCard(record: ItemRecord, changes: List<ItemChange>, today: LocalDate, modifier: Modifier = Modifier) {
    val pending by PlanStore.pending.collectAsStateWithLifecycle()
    val state = pending[record.id] ?: record.state
    val item = record.item
    val tint = record.kind.color
    /** The "Fait" button's centre in the window, where the confetti comes from. */
    var doneCenter by remember { mutableStateOf(Offset.Zero) }

    fun act(target: ItemState) {
        if (target == ItemState.done) Celebrations.done(record, doneCenter, tint)
        PlanStore.set(record, target)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(record.kind.icon, null, tint = tint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (record.kind == ItemKind.complex) "Tâche pour un agent" else record.kind.longLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                )
            }
            if (item.isImportant) Tag("Important", Icons.Filled.Bolt, Koun.colors.warn)
            when (state) {
                ItemState.done -> Tag("Fait", Icons.Filled.Check, Koun.colors.ok)
                ItemState.cancelled -> Tag("Annulé", Icons.Filled.Close, MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Unit
            }
            if (record.userLocked) Tag("Vous", Icons.Filled.Lock, MaterialTheme.colorScheme.onSurfaceVariant)
            record.taskRef?.let { Tag(it, null, MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text(
            record.title,
            style = MaterialTheme.typography.titleMedium,
            color = if (state == ItemState.active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textDecoration = if (state == ItemState.cancelled) TextDecoration.LineThrough else null,
        )
        Facts(item, today)
        val content = when (item) {
            is Item.Note -> item.value.content
            is Item.Complex -> item.value.instructions
            else -> null
        }
        if (!content.isNullOrEmpty()) Text(content, style = MaterialTheme.typography.bodyMedium)
        val doubt = if (state == ItemState.active) record.doubt ?: item.doubt else null
        if (doubt != null) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Warning, null, tint = Koun.colors.warn, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(doubt, style = MaterialTheme.typography.bodyMedium, color = Koun.colors.warn)
            }
        }
        item.excerpt?.trim()?.takeIf { it.isNotEmpty() }?.let {
            Text("« $it »", style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        History(changes, today)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val small = Modifier
            if (state == ItemState.active) {
                // An agent's task: the agent says when it is done.
                if (record.kind != ItemKind.complex) {
                    FilledTonalButton(
                        onClick = { act(ItemState.done) },
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Koun.colors.ok.copy(alpha = 0.16f), contentColor = Koun.colors.ok),
                        modifier = small.onGloballyPositioned { coordinates ->
                            val position = coordinates.positionInWindow()
                            doneCenter = Offset(position.x + coordinates.size.width / 2f, position.y + coordinates.size.height / 2f)
                        },
                    ) {
                        Icon(Icons.Filled.Check, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Fait")
                    }
                }
                OutlinedButton(onClick = { act(ItemState.cancelled) }) {
                    Icon(Icons.Filled.Close, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Annuler")
                }
            } else {
                OutlinedButton(onClick = { act(ItemState.active) }) {
                    Icon(Icons.AutoMirrored.Filled.Undo, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Rouvrir")
                }
            }
        }
    }
}

/** When and where, as the item says it. */
@Composable
private fun Facts(item: Item, today: LocalDate) {
    @Composable
    fun fact(icon: ImageVector, strong: String?, plain: String? = null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                buildAnnotatedString {
                    plain?.let { append(it) }
                    strong?.let { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(it) } }
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (item) {
            is Item.Todo -> item.value.due?.let(KounDates::itemDay)?.let { (day, _) ->
                fact(Icons.Outlined.Schedule, French.weekdayDate(day, today), "Pour le ")
            }
            is Item.Reminder -> {
                KounDates.itemDay(item.value.at)?.let { (day, time) ->
                    fact(Icons.Outlined.Schedule, "${French.weekdayDate(day, today)} à ${time.orEmpty()}")
                }
                if (item.value.insistence == Insistence.low) {
                    Text("discret, sans notification", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            is Item.Event -> {
                KounDates.itemDay(item.value.date)?.let { (day, _) ->
                    fact(Icons.Outlined.CalendarMonth, French.weekdayDate(day, today) + (item.value.time?.let { " à $it" } ?: ""))
                }
                item.value.durationMinutes?.takeIf { it > 0 }?.let { fact(Icons.Outlined.Schedule, null, French.duration(it)) }
                item.value.location?.takeIf { it.isNotEmpty() }?.let { fact(Icons.Outlined.Place, null, it) }
            }
            is Item.Note -> if (item.value.tags.isNotEmpty()) fact(Icons.Outlined.LocalOffer, null, item.value.tags.joinToString(", "))
            else -> Unit
        }
    }
}

@Composable
private fun Tag(text: String, icon: ImageVector?, tint: Color) {
    Row(
        Modifier.background(tint.copy(alpha = 0.14f), CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(3.dp))
        }
        Text(text, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = tint)
    }
}

/** "Historique · 3", folded: who changed what, when, and why. */
@Composable
private fun History(changes: List<ItemChange>, today: LocalDate) {
    var open by rememberSaveable { mutableStateOf(false) }
    val angle by animateFloatAsState(if (open) 0f else -90f, label = "chevron")
    Column {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Historique · ${changes.size}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp).rotate(angle))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (change in changes) ChangeLine(change, today)
            }
        }
    }
}

/** "Relecteur a modifié · hier, 18:02", and why. */
@Composable
private fun ChangeLine(change: ItemChange, today: LocalDate) {
    val verb = when (change.action) {
        ChangeAction.created -> "créé"
        ChangeAction.updated -> "modifié"
        ChangeAction.completed -> "marqué fait"
        ChangeAction.cancelled -> "annulé"
        ChangeAction.reopened -> "rouvert"
        else -> "changé"
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(change.actor.label) }
                    append(if (change.actor == Actor.user) " avez $verb" else " a $verb")
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(French.moment(change.at.toInstant(), today), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        change.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
