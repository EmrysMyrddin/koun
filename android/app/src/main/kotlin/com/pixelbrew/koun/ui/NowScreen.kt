package com.pixelbrew.koun.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material.icons.automirrored.outlined.HelpCenter
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.Now
import com.pixelbrew.koun.api.models.OpenQuestion
import com.pixelbrew.koun.api.models.ReviewerStatus
import com.pixelbrew.koun.core.Clock
import com.pixelbrew.koun.core.French
import com.pixelbrew.koun.core.Timing
import com.pixelbrew.koun.core.When
import com.pixelbrew.koun.core.isEmpty
import com.pixelbrew.koun.core.record
import com.pixelbrew.koun.model.PlanStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "Maintenant": the reviewer's questions, then what is left to do, in time order. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowScreen(onShowAgenda: () -> Unit, onOpenSettings: () -> Unit, onOpenCapture: ((String) -> Unit)? = null) {
    val now by PlanStore.now.collectAsStateWithLifecycle()
    val error by PlanStore.nowError.collectAsStateWithLifecycle()
    val loadedAt by PlanStore.nowLoadedAt.collectAsStateWithLifecycle()
    val reviewer by PlanStore.reviewer.collectAsStateWithLifecycle()
    val config by KounApp.instance.settings.config.collectAsStateWithLifecycle()
    val clock = rememberClock()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val folds = Fold.entries.associateWith { rememberFlag(it.key, it.default) }

    LaunchedEffect(Unit) {
        Celebrations.warmUp()
        PlanStore.loadCache()
        PlanStore.refreshAll()
    }
    // A new day: the groups change.
    var day by remember { mutableStateOf(clock.today) }
    LaunchedEffect(clock.today) {
        if (clock.today != day) {
            day = clock.today
            PlanStore.refreshNow()
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(bar.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(French.capitalize(French.longDate(clock.today, clock.today))) },
                scrollBehavior = bar,
            )
        },
    ) { padding ->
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
            val plan = now
            if (plan == null) {
                Placeholder(configured = config != null, error = error, onOpenSettings = onOpenSettings)
            } else {
                val offline = if (error != null) loadedAt?.let { "Hors ligne · à jour à ${French.moment(it, clock.today)}" } else null
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    content(plan, clock, offline, reviewer, folds, onShowAgenda, onOpenCapture)
                }
            }
        }
    }
}

@Composable
private fun Placeholder(configured: Boolean, error: String?, onOpenSettings: () -> Unit) {
    val scan = rememberSetupScan()
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        when {
            !configured -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Empty(
                    Icons.Outlined.QrCodeScanner,
                    "Serveur non configuré",
                    "Sur le tableau de bord, ouvrez « Connecter l'iPhone » et scannez son code. Vos enregistrements restent sur le téléphone en attendant.",
                )
                Spacer(Modifier.height(20.dp))
                Button(onClick = scan) {
                    Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Scanner le code")
                }
                TextButton(onClick = onOpenSettings) { Text("Entrer l'adresse à la main") }
            }
            error != null -> Empty(Icons.Outlined.WifiOff, "Serveur injoignable", error)
            else -> CircularProgressIndicator()
        }
    }
}

@Composable
fun Empty(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** Today and the time, ticking over at each minute. */
@Composable
fun rememberClock(): Clock {
    var clock by remember { mutableStateOf(Clock.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000 + 50)
            clock = Clock.now()
        }
    }
    return clock
}

/** What a section holds, row after row, in one card. */
private sealed interface Entry {
    val key: Any

    class Task(val record: ItemRecord, override val key: Any, val whenText: When? = null, val details: List<String>? = null) : Entry
    class NowLine(val time: String) : Entry {
        override val key = "now-line"
    }
    class DaySeparator(val title: String, val important: Boolean = false) : Entry {
        override val key = "day-$title"
    }
    class Note(override val key: Any, val text: String) : Entry
    class AllDone : Entry {
        override val key = "all-done"
    }
    class Agenda(val more: String?) : Entry {
        override val key = "agenda"
    }
}

/** Nothing left for today, and something for today was done. */
private fun Now.allDone(): Boolean = today.isEmpty() && doneToday.any { it.dueDate == date }

private fun Now.summary(): String {
    val first = when {
        today.isNotEmpty() -> "${French.count(today.size, "chose")} aujourd'hui"
        allDone() -> "Tout est fait pour aujourd'hui"
        else -> "Rien de prévu aujourd'hui"
    }
    val parts = mutableListOf(first)
    if (overdue.isNotEmpty()) parts += "${overdue.size} en retard"
    if (doneToday.isNotEmpty()) parts += French.count(doneToday.size, "faite")
    return parts.joinToString(" · ")
}

private fun LazyListScope.content(
    now: Now,
    clock: Clock,
    offline: String?,
    reviewer: ReviewerStatus?,
    folds: Map<Fold, MutableState<Boolean>>,
    onShowAgenda: () -> Unit,
    onOpenCapture: ((String) -> Unit)?,
) {
    // An item is in one list only, but a key must never repeat: the next ones get the list's name.
    val seen = mutableSetOf<Long>()
    fun task(record: ItemRecord, list: String, whenText: When? = null, details: List<String>? = null) =
        Entry.Task(record, if (seen.add(record.id)) record.id else "$list-${record.id}", whenText, details)

    animatedItem(key = "summary") {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp)) {
            Text(now.summary(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (offline != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(Icons.Outlined.WifiOff, null, tint = Koun.colors.warn, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(offline, style = MaterialTheme.typography.bodySmall, color = Koun.colors.warn)
                }
            }
        }
    }

    if (reviewer != null && reviewer.enabled && (reviewer.running || reviewer.waiting > 0)) {
        animatedItem(key = "reviewer") { ReviewerBar(reviewer, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
    }

    if (now.questions.isNotEmpty()) {
        animatedItem(key = "questions-header") { Header("Questions du relecteur") }
        itemsIndexed(now.questions, key = { _, question -> "question-${question.captureId}" }) { index, question ->
            QuestionCard(
                question,
                clock,
                groupShape(index, now.questions.size),
                onOpenCapture,
                Modifier.animateItem().padding(horizontal = 16.dp, vertical = 1.dp),
            )
        }
    }

    if (now.isEmpty) {
        section("empty", null, listOf(Entry.Note("nothing", "Rien à faire pour l'instant. Un message vocal, et Koun s'en occupe.")), onShowAgenda, onOpenCapture)
    } else {
        if (now.overdue.isNotEmpty()) {
            val folded = folds.getValue(Fold.Late)
            animatedItem(key = "late-header") { FoldHeader(folded, "En retard", null, now.overdue.size, Koun.colors.danger) }
            if (!folded.value) section("late", null, now.overdue.map { task(it, "late", When.overdue(it, clock)) }, onShowAgenda, onOpenCapture)
        }
        if (now.undated.isNotEmpty()) {
            val folded = folds.getValue(Fold.Someday)
            animatedItem(key = "someday-header") { FoldHeader(folded, "Quand vous pourrez", "sans date", now.undated.size) }
            if (!folded.value) section("someday", null, now.undated.map { task(it, "someday") }, onShowAgenda, onOpenCapture)
        }

        // Today in time order, with a line at the present moment.
        val ordered = Timing.timedFirst(now.today)
        val line = Timing.nowLineIndex(ordered, clock)
        val today = buildList {
            if (ordered.isEmpty()) add(if (now.allDone()) Entry.AllDone() else Entry.Note("nothing-today", "Rien de prévu aujourd'hui."))
            ordered.forEachIndexed { index, record ->
                if (line == index) add(Entry.NowLine(clock.time))
                add(task(record, "today", When.today(record, clock)))
            }
            if (line == ordered.size) add(Entry.NowLine(clock.time))
        }
        section("today", { Header("Aujourd'hui") }, today, onShowAgenda, onOpenCapture)

        // The next days, then important things further away, then the way to the agenda.
        val tomorrow = clock.today.plusDays(1)
        val upcoming = buildList {
            if (now.upcoming.isEmpty() && now.importantLater.isEmpty()) add(Entry.Note("nothing-upcoming", "Rien de prévu cette semaine."))
            for ((date, records) in Timing.byDay(now.upcoming)) {
                add(
                    Entry.DaySeparator(
                        if (date == tomorrow) "Demain · ${French.weekdayNumber(date)}" else French.capitalize(French.longDate(date, clock.today)),
                    ),
                )
                records.forEach { add(task(it, "upcoming", When.time(it))) }
            }
            if (now.importantLater.isNotEmpty()) {
                add(Entry.DaySeparator("Plus loin, mais important", important = true))
                now.importantLater.forEach { add(task(it, "later", When.later(it, clock))) }
            }
            val until = now.upcomingUntil
            add(
                Entry.Agenda(
                    if (now.laterCount > 0) "· ${French.count(now.laterCount, "autre")} après le ${until.dayOfMonth} ${French.monthShort(until)}" else null,
                ),
            )
        }
        section("upcoming", { Header("À venir", "les 7 prochains jours") }, upcoming, onShowAgenda, onOpenCapture)

        if (now.agents.isNotEmpty()) {
            section(
                "agents",
                { Header("Les agents s'en occupent") },
                now.agents.map { task(it, "agents", When(it.taskRef ?: "En attente")) },
                onShowAgenda,
                onOpenCapture,
            )
        }
    }

    if (now.doneToday.isNotEmpty()) {
        val folded = folds.getValue(Fold.Done)
        animatedItem(key = "done-header") { FoldHeader(folded, "Fait aujourd'hui", null, now.doneToday.size) }
        if (!folded.value) {
            section(
                "done",
                null,
                now.doneToday.map { done ->
                    task(done.record, "done", details = listOf("${Timing.completedBy(done.completedBy)}, ${French.time(done.completedAt.toInstant())}"))
                },
                onShowAgenda,
                onOpenCapture,
            )
        }
    }
}

/** The folds the user chose, kept across launches. */
private enum class Fold(val key: String, val default: Boolean) {
    Late("now.folded.late", false),
    Someday("now.folded.someday", false),
    Done("now.folded.done", true),
}

@Composable
private fun FoldHeader(state: MutableState<Boolean>, title: String, sub: String?, count: Int, color: Color = MaterialTheme.colorScheme.primary) {
    val folded = state.value
    val angle by animateFloatAsState(if (folded) -90f else 0f, label = "chevron")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { state.value = !folded }
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = "$title, $count, ${if (folded) "replié" else "déplié"}"
            }
            .padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = color)
        if (sub != null) {
            Spacer(Modifier.width(6.dp))
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.weight(1f))
        Text("$count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(
            Icons.Filled.KeyboardArrowDown,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp).rotate(angle),
        )
    }
}

@Composable
private fun Header(title: String, sub: String? = null) {
    Row(
        Modifier
            .semantics(mergeDescendants = true) { heading() }
            .padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        if (sub != null) {
            Spacer(Modifier.width(6.dp))
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A row of the list that moves and fades with the others when they change. */
private fun LazyListScope.animatedItem(key: Any, content: @Composable () -> Unit) =
    item(key = key) { Box(Modifier.animateItem()) { content() } }

private fun LazyListScope.section(
    name: String,
    header: (@Composable () -> Unit)?,
    entries: List<Entry>,
    onShowAgenda: () -> Unit,
    onOpenCapture: ((String) -> Unit)?,
) {
    if (header != null) animatedItem(key = "$name-header") { header() }
    itemsIndexed(entries, key = { _, entry -> entry.key }) { index, entry ->
        val shape = groupShape(index, entries.size)
        val modifier = Modifier.animateItem().padding(horizontal = 16.dp, vertical = 1.dp)
        when (entry) {
            is Entry.Task -> TaskRow(entry.record, shape, modifier, entry.whenText, entry.details, onOpenCapture)
            else -> Box(
                modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                when (entry) {
                    is Entry.NowLine -> NowLine(entry.time)
                    is Entry.DaySeparator -> DaySeparator(entry.title, entry.important)
                    is Entry.Note -> Text(
                        entry.text,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                    is Entry.AllDone -> Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Verified, null, tint = Koun.colors.ok)
                        Spacer(Modifier.width(10.dp))
                        Text("Tout est fait pour aujourd'hui. Bravo !", color = Koun.colors.ok, fontWeight = FontWeight.Medium)
                    }
                    is Entry.Agenda -> Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onShowAgenda)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Tout l'agenda", color = MaterialTheme.colorScheme.primary)
                        if (entry.more != null) {
                            Spacer(Modifier.width(4.dp))
                            Text(entry.more, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    is Entry.Task -> Unit
                }
            }
        }
    }
}

/** The present moment among today's items. */
@Composable
private fun NowLine(time: String) {
    val danger = Koun.colors.danger
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Il est $time" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            time,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.background(danger, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp),
        )
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f).height(1.5.dp).background(danger))
    }
}

/** A day's title inside a section. */
@Composable
private fun DaySeparator(title: String, important: Boolean) {
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (important) {
            Icon(Icons.Filled.Bolt, null, tint = Koun.colors.warn, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A question of the reviewer, answered on the spot, or set aside with "C'est réglé". */
@Composable
private fun QuestionCard(
    question: OpenQuestion,
    clock: Clock,
    shape: androidx.compose.ui.graphics.Shape,
    onOpenCapture: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val id = question.captureId.toString()
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = onOpenCapture != null) { onOpenCapture?.invoke(id) },
            verticalAlignment = Alignment.Top,
        ) {
            Icon(Icons.AutoMirrored.Outlined.HelpCenter, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text(question.question, style = MaterialTheme.typography.titleMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Le relecteur demande · ${French.source(question.recordedAt.toInstant(), clock.today)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { scope.launch { PlanStore.clearQuestion(id) } }) { Text("C'est réglé") }
        }
        MessageField(id)
    }
}

/** Captures waiting for the reviewer, and the way to have them read now. */
@Composable
fun ReviewerBar(reviewer: ReviewerStatus, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (reviewer.running) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text("Le relecteur relit les messages…", modifier = Modifier.weight(1f))
        } else {
            Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(French.count(reviewer.waiting, "capture")) }
                        append(if (reviewer.waiting > 1) " attendent le relecteur." else " attend le relecteur.")
                    },
                )
                Text(
                    "Il passe toutes les ${reviewer.intervalMinutes} minutes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { scope.launch { PlanStore.runReview() } }) { Text("Relire maintenant") }
        }
    }
}
