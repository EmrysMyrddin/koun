package com.pixelbrew.koun.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpCenter
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.models.CaptureStatus
import com.pixelbrew.koun.api.models.CaptureSummary
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.core.French
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.LocalCapture
import com.pixelbrew.koun.core.isProcessing
import com.pixelbrew.koun.core.title
import com.pixelbrew.koun.model.CaptureLibrary
import com.pixelbrew.koun.model.CaptureRow
import com.pixelbrew.koun.model.PlanStore
import com.pixelbrew.koun.model.Uploader
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** "Captures": what needs attention, then the messages, a group per day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CapturesScreen(onOpenCapture: (String) -> Unit, onOpenSettings: () -> Unit) {
    val library = KounApp.instance.library
    val local by library.local.collectAsStateWithLifecycle()
    val server by library.server.collectAsStateWithLifecycle()
    val serverError by library.serverError.collectAsStateWithLifecycle()
    val reviewer by PlanStore.reviewer.collectAsStateWithLifecycle()
    val config by KounApp.instance.settings.config.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val sending by remember { Uploader.sending(context) }.collectAsStateWithLifecycle(emptySet())
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    /** A failed capture to delete, once confirmed. */
    var deleting by remember { mutableStateOf<String?>(null) }
    val clock = rememberClock()
    val today = clock.today
    val scan = rememberSetupScan()

    LaunchedEffect(Unit) { PlanStore.refreshAll() }

    val rows = remember(local, server) { CaptureLibrary.rows(local, server) }
    // Oldest first: the longest waiting.
    val failed = server.reversed().filter { it.status == CaptureStatus.failed }
    val questions = server.reversed().filter { it.question != null }
    val reviewBar = reviewer?.let { it.enabled && (it.running || it.waiting > 0) } == true

    Scaffold(topBar = { TopAppBar(title = { Text("Captures") }) }) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    PlanStore.refreshAll()
                    refreshing = false
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            if (rows.isEmpty() && config != null) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Empty(Icons.Outlined.GraphicEq, "Aucune capture", "Appuyez sur le bouton et parlez.")
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (config == null) {
                    item(key = "setup") {
                        Column(
                            Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(Icons.Filled.Warning, null, tint = Koun.colors.warn)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    "Serveur non configuré : les enregistrements restent sur le téléphone en attendant.",
                                    color = Koun.colors.warn,
                                )
                            }
                            Row {
                                TextButton(onClick = scan) { Text("Scanner le code du tableau de bord") }
                                TextButton(onClick = onOpenSettings) { Text("À la main") }
                            }
                        }
                    }
                }

                if (reviewBar) {
                    item(key = "reviewer") { ReviewerBar(reviewer!!, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                }
                val attention = failed.map { it to true } + questions.map { it to false }
                itemsIndexed(attention, key = { _, (capture, isFailure) -> "attention-$isFailure-${capture.id}" }) { index, (capture, isFailure) ->
                    val shape = groupShape(index, attention.size)
                    val modifier = Modifier.animateItem().padding(horizontal = 16.dp, vertical = 1.dp)
                    val id = capture.id.toString()
                    if (isFailure) {
                        FailedRow(capture, shape, modifier, onOpen = { onOpenCapture(id) }, onDelete = { deleting = id })
                    } else {
                        Attention(
                            Icons.AutoMirrored.Outlined.HelpCenter, "Le relecteur demande", MaterialTheme.colorScheme.primary,
                            French.moment(capture.recordedAt.toInstant(), today), capture.question.orEmpty(),
                            modifier.clip(shape).clickable { onOpenCapture(id) },
                        )
                    }
                }

                val days = rows.groupBy { it.recordedAt.atZone(ZoneId.systemDefault()).toLocalDate() }
                for ((day, dayRows) in days) {
                    item(key = "day-$day") { DayHeader(day, today) }
                    itemsIndexed(dayRows, key = { _, row -> row.id }) { index, row ->
                        CaptureRowView(
                            row,
                            sending = row.id in sending,
                            modifier = Modifier
                                .animateItem()
                                .padding(horizontal = 16.dp, vertical = 1.dp)
                                .clip(groupShape(index, dayRows.size))
                                .clickable { onOpenCapture(row.id) },
                        )
                    }
                }

                val error = serverError
                if (error != null && config != null) {
                    item(key = "error") {
                        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.WifiOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    deleting?.let { id ->
        DeleteDialog(
            onConfirm = {
                deleting = null
                scope.launch {
                    try {
                        KounApp.instance.library.deleteFailed(id)
                    } catch (error: KounException) {
                        PlanStore.actionError.value = error.message
                    }
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

/** "Supprimer ce message ?", before a failed capture goes for good. */
@Composable
fun DeleteDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Supprimer ce message ?") },
        text = { Text("Le message et son audio seront supprimés. Ce n'est pas réversible.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Supprimer", color = Koun.colors.danger) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

@Composable
private fun DayHeader(day: LocalDate, today: LocalDate) {
    Text(
        French.capitalize(French.relativeDay(day, today)),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

/** A failure to look at: swipe left to delete, right to try again. */
@Composable
private fun FailedRow(capture: CaptureSummary, shape: Shape, modifier: Modifier, onOpen: () -> Unit, onDelete: () -> Unit) {
    val scope = rememberCoroutineScope()
    val swipe = rememberSwipeToDismissBoxState()
    var acted by remember { mutableStateOf(false) }
    val id = capture.id.toString()
    fun retry() = scope.launch { PlanStore.retry(id) }
    Box(modifier.clip(shape)) {
        SwipeToDismissBox(
            state = swipe,
            onDismiss = { direction ->
                // Called again while the row slides back: one swipe, one action.
                if (acted) return@SwipeToDismissBox
                acted = true
                when (direction) {
                    SwipeToDismissBoxValue.EndToStart -> onDelete()
                    SwipeToDismissBoxValue.StartToEnd -> retry()
                    SwipeToDismissBoxValue.Settled -> Unit
                }
                scope.launch {
                    swipe.reset()
                    acted = false
                }
            },
            backgroundContent = {
                val (color, icon, label, alignment) = when (swipe.dismissDirection) {
                    SwipeToDismissBoxValue.StartToEnd -> SwipeLook(MaterialTheme.colorScheme.primary, Icons.Filled.Refresh, "Relancer", Alignment.CenterStart)
                    SwipeToDismissBoxValue.EndToStart -> SwipeLook(Koun.colors.danger, Icons.Filled.Delete, "Supprimer", Alignment.CenterEnd)
                    SwipeToDismissBoxValue.Settled -> return@SwipeToDismissBox
                }
                Box(Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp), contentAlignment = alignment) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(icon, null, tint = Color.White)
                        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            },
        ) {
            Attention(
                Icons.Filled.Warning, "Échec du traitement", Koun.colors.danger,
                French.moment(capture.recordedAt.toInstant(), LocalDate.now()), capture.error ?: "Erreur inconnue",
                Modifier
                    .clickable(onClick = onOpen)
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction("Relancer") { retry(); true },
                            CustomAccessibilityAction("Supprimer") { onDelete(); true },
                        )
                    },
            )
        }
    }
}

private data class SwipeLook(val color: Color, val icon: ImageVector, val label: String, val alignment: Alignment)

@Composable
private fun Attention(icon: ImageVector, kicker: String, tint: Color, time: String, text: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(kicker, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = tint, modifier = Modifier.weight(1f))
            Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** A small coloured label: a capture's status. */
@Composable
fun StatusPill(text: String, tint: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = tint,
        modifier = Modifier
            .background(tint.copy(alpha = 0.14f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** What the phone says of a capture it has not handed over yet, or that the server has not listed. */
@Composable
fun localPill(local: LocalCapture, sending: Boolean, long: Boolean = false): Pair<String, Color> = when (local.state) {
    LocalCapture.State.Recording -> "Enregistrement…" to Koun.colors.danger
    LocalCapture.State.Pending -> (if (sending) "Envoi…" else "En attente d'envoi") to MaterialTheme.colorScheme.onSurfaceVariant
    LocalCapture.State.Confirmed -> CaptureStatus.received.pillLabel to MaterialTheme.colorScheme.primary
    LocalCapture.State.Rejected -> (if (long) "Refusé par le serveur" else "Refusé") to Koun.colors.danger
}

/** Items shown under a message; the others are counted. */
private const val CHIPS = 3

/** A message in the list: its time, where it is, what was said, and what Koun made of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptureRowView(row: CaptureRow, sending: Boolean, modifier: Modifier = Modifier) {
    val server = row.server
    val local = row.local
    val pill: Pair<String, Color>? = when {
        server != null -> if (server.status == CaptureStatus.done) null else server.status.pillLabel to server.status.tint
        local != null -> localPill(local, sending)
        else -> null
    }
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            French.time(row.recordedAt),
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            pill?.let { (text, tint) -> StatusPill(text, tint) }
            EntryText(row)
            val items = server?.items.orEmpty().filter { it.state != ItemState.cancelled }
            if (items.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (record in items.take(CHIPS)) {
                        val done = record.state == ItemState.done
                        val color = record.kind.color
                        Row(
                            Modifier.background(color.copy(alpha = 0.12f), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(record.kind.icon, null, tint = color, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                record.title,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else color,
                                textDecoration = if (done) TextDecoration.LineThrough else null,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (items.size > CHIPS) {
                        Text(
                            "+${items.size - CHIPS}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryText(row: CaptureRow) {
    @Composable
    fun pending(text: String) = Text(text, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val capture = row.server
    if (capture != null) {
        when (capture.status) {
            CaptureStatus.received -> pending("En attente de transcription…")
            CaptureStatus.transcribing -> pending("Transcription en cours…")
            CaptureStatus.failed -> Text(capture.error ?: "Erreur inconnue", color = Koun.colors.danger, maxLines = 3, overflow = TextOverflow.Ellipsis)
            else -> {
                val transcript = capture.transcript?.trim()
                when {
                    !transcript.isNullOrEmpty() -> Text(transcript, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    capture.status.isProcessing -> pending("Analyse en cours…")
                    else -> pending("Aucune parole détectée.")
                }
            }
        }
    } else {
        row.local?.duration?.let { pending("Message de ${formatDuration(it)}") }
    }
}
