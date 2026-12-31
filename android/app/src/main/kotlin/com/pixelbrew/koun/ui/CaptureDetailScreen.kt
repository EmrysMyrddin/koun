package com.pixelbrew.koun.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpCenter
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.models.Actor
import com.pixelbrew.koun.api.models.CaptureDetail
import com.pixelbrew.koun.api.models.CaptureEvent
import com.pixelbrew.koun.api.models.CaptureMessage
import com.pixelbrew.koun.api.models.CaptureStatus
import com.pixelbrew.koun.api.models.EventKind
import com.pixelbrew.koun.api.models.ReviewBatch
import com.pixelbrew.koun.api.models.ReviewStatus
import com.pixelbrew.koun.core.French
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.LocalCapture
import com.pixelbrew.koun.core.isProcessing
import com.pixelbrew.koun.core.isWaitingForReply
import com.pixelbrew.koun.core.label
import com.pixelbrew.koun.core.pretty
import com.pixelbrew.koun.core.string
import com.pixelbrew.koun.core.strings
import com.pixelbrew.koun.core.title
import com.pixelbrew.koun.model.CaptureLibrary
import com.pixelbrew.koun.model.PlanStore
import com.pixelbrew.koun.model.Uploader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A voice message: where it is, the reviewer's question, what was said, what Koun made of it, and how. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CaptureDetailScreen(id: String, onClose: () -> Unit) {
    val app = KounApp.instance
    val library = app.library
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val local by library.local.collectAsStateWithLifecycle()
    val server by library.server.collectAsStateWithLifecycle()
    val reviewerStatus by PlanStore.reviewer.collectAsStateWithLifecycle()
    val revision by PlanStore.revision.collectAsStateWithLifecycle()
    val live by PlanStore.isLive.collectAsStateWithLifecycle()
    val sending by remember { Uploader.sending(context) }.collectAsStateWithLifecycle(emptySet())
    val today = rememberClock().today

    var detail by remember { mutableStateOf<CaptureDetail?>(null) }
    var review by remember { mutableStateOf<ReviewBatch?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var confirmRetry by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val row = remember(local, server, id) { CaptureLibrary.rows(local, server).firstOrNull { it.id == id } }
    val summary = row?.server
    val status = detail?.status ?: summary?.status
    val question = detail?.question ?: summary?.question
    val error = detail?.error ?: summary?.error
    val transcript = detail?.transcript ?: summary?.transcript
    val known = detail != null || summary != null
    /** The server has it, or may: an older capture is not in the list. */
    val isOnServer = row == null || row.server != null || row.local?.state == LocalCapture.State.Confirmed
    val messages = detail?.messages.orEmpty()
    val reviewer = reviewerStatus?.enabled == true
    // A message written during processing is read right after; on a failed capture, it says what the audio did not.
    val canWrite = reviewer && known
    val waitingForReply = detail?.isWaitingForReply(review) == true

    suspend fun load() {
        val client = app.settings.client ?: return
        try {
            val loaded = client.capture(id)
            detail = loaded
            library.merge(loaded)
            loadError = null
            review = loaded.reviewId?.let { reviewId -> runCatching { client.review(reviewId) }.getOrNull() }
        } catch (failure: KounException) {
            if (failure is KounException.Server && failure.status == 404 && library.row(id)?.server != null) {
                // Deleted meanwhile, from the dashboard.
                library.refresh()
                onClose()
            } else {
                loadError = failure.message
            }
        }
    }

    LaunchedEffect(isOnServer, revision) {
        if (!isOnServer) return@LaunchedEffect
        load()
    }
    // Without live updates, follow the first pass and the reviewer's reply by asking.
    LaunchedEffect(live, status?.isProcessing == true || waitingForReply) {
        while (!live && (detail?.status?.isProcessing == true || detail?.isWaitingForReply(review) == true)) {
            delay(3_000)
            load()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Capture") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    load()
                    refreshing = false
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Heading
                val recorded = detail?.recordedAt?.toInstant() ?: row?.recordedAt ?: Instant.now()
                val day = recorded.atZone(ZoneId.systemDefault()).toLocalDate()
                Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${French.capitalize(French.longDate(day, today))}, ${French.time(recorded)}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val received = detail?.receivedAt ?: summary?.receivedAt
                        if (status != null) {
                            StatusPill(status.pillLabel, status.tint)
                            received?.let { IconText(Icons.Outlined.Schedule, "Reçu à ${French.time(it.toInstant())}") }
                        } else {
                            row?.local?.let { capture ->
                                val (text, tint) = localPill(capture, capture.id in sending, long = true)
                                StatusPill(text, tint)
                            }
                        }
                        val completed = review?.completedAt
                        if (review?.status == ReviewStatus.done && completed != null) {
                            IconText(Icons.Outlined.AutoAwesome, "Relu ${French.moment(completed.toInstant(), today)}")
                        }
                    }
                    row?.local?.let { capture ->
                        if (capture.state != LocalCapture.State.Confirmed) {
                            capture.lastError?.let { Text(it, color = Koun.colors.danger) }
                        }
                        if (capture.state == LocalCapture.State.Rejected) {
                            OutlinedButton(onClick = { scope.launch { Uploader.resend(context, id) } }) { Text("Renvoyer") }
                        }
                    }
                    loadError?.let { IconText(Icons.Outlined.WifiOff, it) }
                    if (status?.isProcessing == true) Steps(status, reviewer)
                }

                if (status == CaptureStatus.failed) {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Warning, null, tint = Koun.colors.danger)
                            Spacer(Modifier.width(8.dp))
                            Text("Le traitement a échoué", style = MaterialTheme.typography.titleMedium, color = Koun.colors.danger)
                        }
                        Text(error ?: "Erreur inconnue")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { scope.launch { PlanStore.retry(id) } }) {
                                Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Relancer")
                            }
                            OutlinedButton(onClick = { confirmDelete = true }) {
                                Icon(Icons.Filled.Delete, null, Modifier.size(18.dp), tint = Koun.colors.danger)
                                Spacer(Modifier.width(6.dp))
                                Text("Supprimer", color = Koun.colors.danger)
                            }
                        }
                        Text(
                            "Relancer garde l'audio. Supprimer, si le message ne contient rien d'utile." +
                                if (reviewer) " Ou écrivez plus bas ce que vous vouliez dire : le relecteur s'en charge." else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (question != null) {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Outlined.HelpCenter, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Le relecteur vous demande", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(question, style = MaterialTheme.typography.titleLarge)
                        MessageField(id, placeholder = "Votre réponse… (par exemple « le 8 »)")
                        TextButton(onClick = { scope.launch { PlanStore.clearQuestion(id) } }) {
                            Text("Ignorer la question", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                SectionTitle("Message")
                Panel {
                    if (isOnServer) AudioPlayer(id)
                    val text = transcript?.trim()
                    @Composable
                    fun note(text: String) = Text(text, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when {
                        transcript != null && text!!.isNotEmpty() -> SelectionContainer { Text(text) }
                        transcript != null -> note("Aucune parole détectée.")
                        status?.isProcessing == true -> note("La transcription arrive dans quelques secondes…")
                        error != null -> note("Pas de transcription : le traitement a échoué.")
                        !known -> note("Pas encore envoyé au serveur.")
                        else -> note("Pas encore de transcription.")
                    }
                    val batch = review
                    batch?.summary?.let { Note(Icons.Outlined.AutoAwesome, "Relecture du lot #${batch.id}", it) }
                }

                val loaded = detail
                if (loaded != null && loaded.items.isNotEmpty()) {
                    SectionTitle("Ce que Koun en a fait · ${loaded.items.size}")
                    for (record in loaded.items) {
                        Panel { ItemCard(record, loaded.changes.filter { it.itemId == record.id }, today) }
                    }
                }

                if (canWrite || messages.isNotEmpty()) {
                    SectionTitle("Échanges avec le relecteur")
                    Panel {
                        if (messages.isEmpty()) {
                            Text(
                                "Une erreur, un détail en plus, autre chose à faire ? Écrivez-le ici : le relecteur reprend le message " +
                                    "avec tout son historique, corrige et vous répond.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        for (message in messages) Bubble(message, today)
                        if (waitingForReply) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (status?.isProcessing == true) "Le relecteur lira votre message une fois le traitement fini…" else "Le relecteur lit votre message…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (canWrite) MessageField(id, placeholder = "Corriger, préciser, demander autre chose…", action = "Envoyer")
                    }
                }

                if (loaded != null) {
                    SectionTitle("Coulisses")
                    Panel {
                        loaded.events.lastOrNull { it.kind == EventKind.classified && it.`data` != null }?.let { FastPass(it, today) }
                        review?.let { ReviewPass(it, loaded, today) }
                        Journal(loaded.events)
                        if (loaded.status.isProcessing == false) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Retranscrire l'audio et refaire les deux analyses depuis le début.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(onClick = { confirmRetry = true }) { Text("Relancer") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmRetry) {
        AlertDialog(
            onDismissRequest = { confirmRetry = false },
            title = { Text("Relancer le traitement ?") },
            text = { Text("Ce que Koun en avait fait sera remplacé.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRetry = false
                    scope.launch { PlanStore.retry(id) }
                }) { Text("Relancer") }
            },
            dismissButton = { TextButton(onClick = { confirmRetry = false }) { Text("Annuler") } },
        )
    }
    if (confirmDelete) {
        DeleteDialog(
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    try {
                        library.deleteFailed(id)
                        onClose()
                    } catch (failure: KounException) {
                        PlanStore.actionError.value = failure.message
                    }
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** A card of the page. */
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 0.dp),
    )
}

@Composable
private fun IconText(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Where the first pass is: received, transcription, analysis, then review. */
@Composable
private fun Steps(status: CaptureStatus, reviewer: Boolean) {
    val names = listOf("Reçu", "Transcription", "Analyse") + if (reviewer) listOf("Relecture") else emptyList()
    val current = if (status == CaptureStatus.classifying) 2 else 1
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "Traitement : ${names[current]}" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        names.forEachIndexed { index, name ->
            val reached = index <= current
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(
                            if (reached) MaterialTheme.colorScheme.primary.copy(alpha = if (index == current) 0.6f else 1f) else MaterialTheme.colorScheme.surfaceVariant,
                            CircleShape,
                        ),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (index < current) Icon(Icons.Filled.Check, null, Modifier.size(12.dp))
                    if (index == current) CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 1.5.dp)
                    Spacer(Modifier.width(3.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (reached) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** A message of the conversation: the user's on the right in the accent colour, the reviewer's on the left. */
@Composable
private fun Bubble(message: CaptureMessage, today: LocalDate) {
    val mine = message.author == Actor.user
    val shape = RoundedCornerShape(16.dp, 16.dp, if (mine) 4.dp else 16.dp, if (mine) 16.dp else 4.dp)
    Column(
        Modifier.fillMaxWidth().padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        SelectionContainer {
            Text(
                message.text,
                color = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .background(if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, shape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        Text(
            "${message.author.label}${if (message.question) " · question" else ""} · ${French.moment(message.at.toInstant(), today)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun Note(icon: ImageVector, who: String, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(who, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** An analysis in "Coulisses", folded under its title. */
@Composable
private fun Analysis(icon: ImageVector, title: String, sub: String, expanded: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(expanded) }
    val angle by animateFloatAsState(if (open) 0f else -90f, label = "chevron")
    Column {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.rotate(angle))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 30.dp, top = 6.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
private fun Reasoning(text: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Raisonnement", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val trimmed = text?.trim()
        if (!trimmed.isNullOrEmpty()) {
            SelectionContainer { Text(trimmed, style = MaterialTheme.typography.bodyMedium) }
        } else {
            Text("Le modèle n'a pas partagé son raisonnement.", style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A model's raw answer, folded. */
@Composable
private fun Raw(title: String, text: String?) {
    val trimmed = text?.trim()
    if (trimmed.isNullOrEmpty()) return
    var open by remember { mutableStateOf(false) }
    Column {
        Text(
            (if (open) "▾ " else "▸ ") + title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable { open = !open }.padding(vertical = 2.dp),
        )
        AnimatedVisibility(open) {
            SelectionContainer {
                Text(
                    trimmed,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun FastPass(event: CaptureEvent, today: LocalDate) {
    Analysis(Icons.Outlined.Bolt, "Tri rapide", "${French.moment(event.at.toInstant(), today)} · ${event.message}") {
        Reasoning(event.`data`?.get("reasoning")?.string)
        Raw("Réponse brute du modèle", event.`data`?.get("model_output")?.pretty())
    }
}

@Composable
private fun ReviewPass(review: ReviewBatch, detail: CaptureDetail, today: LocalDate) {
    val others = maxOf(review.captures.size - 1, 0)
    val state = when (review.status) {
        ReviewStatus.submitted -> " · en cours…"
        ReviewStatus.failed -> " · échec"
        else -> ""
    }
    val with = if (others == 0) "" else " · avec $others ${if (others > 1) "autres messages" else "autre message"}"
    val sub = "lot #${review.id} · ${French.moment((review.completedAt ?: review.createdAt).toInstant(), today)}$state$with"
    Analysis(Icons.Outlined.Psychology, "Relecture", sub, expanded = true) {
        review.error?.let {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Warning, null, tint = Koun.colors.danger, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Koun.colors.danger)
            }
        }
        if (review.status == ReviewStatus.done) {
            val (applied, refused) = outcome(review, detail)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Ce qu'il a changé", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (applied.isEmpty() && refused.isEmpty()) {
                    Text("Rien : tout était juste.", style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                for (change in applied) Outcome(Icons.Filled.Check, Koun.colors.ok, change)
                for (change in refused) Outcome(Icons.Filled.Lock, Koun.colors.danger, change)
            }
        }
        if (review.status != ReviewStatus.submitted) {
            Reasoning(review.reasoning)
            Raw("Réponse brute du modèle", review.output?.let { JsonPrimitive(it).pretty() })
        }
    }
}

@Composable
private fun Outcome(icon: ImageVector, tint: Color, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** What the reviewer changed on this capture, from the event its review left. */
private fun outcome(review: ReviewBatch, detail: CaptureDetail): Pair<List<String>, List<String>> {
    val data = detail.events.lastOrNull { it.at >= review.createdAt && it.`data`?.get("applied") != null }?.`data`
        ?: return emptyList<String>() to emptyList()
    // "élément 72 corrigé — …" reads better with the item's title.
    fun named(text: String) = detail.items.fold(text) { acc, record -> acc.replace("élément ${record.id} ", "« ${record.title} » ") }
    return data["applied"]?.strings.orEmpty().map(::named) to data["refused"]?.strings.orEmpty().map(::named)
}

private val journalTime = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss")

@Composable
private fun Journal(events: List<CaptureEvent>) {
    Analysis(Icons.Outlined.History, "Journal", "${events.size} ${if (events.size > 1) "événements" else "événement"}") {
        for (event in events) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        event.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (event.kind) {
                            EventKind.error -> Koun.colors.danger
                            EventKind.action -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        event.at.atZoneSameInstant(ZoneId.systemDefault()).format(journalTime),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // The first pass's data is shown above.
                if (event.kind != EventKind.classified) event.`data`?.let { data -> Raw("Détails", kotlinx.serialization.json.JsonObject(data).pretty()) }
            }
        }
    }
}
