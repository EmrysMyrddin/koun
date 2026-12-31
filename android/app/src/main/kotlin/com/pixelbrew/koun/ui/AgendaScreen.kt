package com.pixelbrew.koun.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CalendarViewMonth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.core.Clock
import com.pixelbrew.koun.core.French
import com.pixelbrew.koun.core.Timing
import com.pixelbrew.koun.core.When
import com.pixelbrew.koun.core.daysTo
import com.pixelbrew.koun.core.isoWeek
import com.pixelbrew.koun.core.monday
import com.pixelbrew.koun.core.title
import com.pixelbrew.koun.core.weekdayFromMonday
import com.pixelbrew.koun.model.PlanStore
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.max

private enum class AgendaMode(
    /** How many weeks the screen shows. */
    val span: Int,
) {
    /** Six weeks on screen, a week per row; ‹ and › move a month. */
    Grid(6),

    /** One week, a day per row; ‹ and › move a week. */
    Week(1),
}

/** The weeks that can be scrolled to: three years each way. */
private const val WEEKS_AROUND = 156

/** "Agenda": weeks that scroll up and down, as a grid or a week at a time. A day opens in a sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgendaScreen(onOpenCapture: ((String) -> Unit)? = null) {
    val clock = rememberClock()
    val today = clock.today
    val thisMonday = today.monday
    val weekMode = rememberFlag("agenda.week", false)
    val mode = if (weekMode.value) AgendaMode.Week else AgendaMode.Grid
    val days by PlanStore.days.collectAsStateWithLifecycle()
    val pending by PlanStore.pending.collectAsStateWithLifecycle()

    val firstMonday = remember { LocalDate.now().monday.minusWeeks(WEEKS_AROUND.toLong()) }
    val weekCount = WEEKS_AROUND * 2 + 1
    fun index(monday: LocalDate) = (firstMonday.daysTo(monday) / 7).coerceIn(0, weekCount - 1)
    fun monday(index: Int): LocalDate = firstMonday.plusWeeks(index.toLong())

    var selected by remember { mutableStateOf(today) }
    var opened by remember { mutableStateOf<LocalDate?>(null) }
    /** Where each mode opens: the week of today, or the weeks shown before switching. */
    var start by remember { mutableStateOf(thisMonday) }
    val list = remember(mode) { LazyListState(index(start)) }

    /** The Monday of the first week on screen: the row covering most of the top. */
    val first by remember(list) {
        derivedStateOf {
            val row = list.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            monday(list.firstVisibleItemIndex + if (row > 0 && list.firstVisibleItemScrollOffset > row / 2) 1 else 0)
        }
    }

    // Taps on ‹ › add up: the target moves at each one, and the scroll heads for the last one.
    var target by remember { mutableStateOf<LocalDate?>(null) }
    val shown = target ?: first
    LaunchedEffect(target, list) {
        val to = target ?: return@LaunchedEffect
        list.animateScrollToItem(index(to))
        target = null
    }
    fun move(forward: Boolean) {
        val from = target ?: first
        val next = when (mode) {
            // The month of the first week's Sunday: a week that starts a month counts as that month.
            AgendaMode.Grid -> YearMonth.from(from.plusDays(6)).plusMonths(if (forward) 1 else -1).atDay(1).monday
            AgendaMode.Week -> from.plusWeeks(if (forward) 1 else -1)
        }
        target = monday(index(next))
    }

    // Once scrolling settles, the weeks on screen and a few around them.
    LaunchedEffect(first) {
        kotlinx.coroutines.delay(150)
        PlanStore.showWeeks(first.minusWeeks(4), first.plusWeeks(10))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Agenda") },
                actions = {
                    TextButton(onClick = {
                        selected = today
                        target = thisMonday
                    }) { Text("Aujourd'hui") }
                    SingleChoiceSegmentedButtonRow(Modifier.padding(end = 8.dp)) {
                        for ((index, entry) in AgendaMode.entries.withIndex()) {
                            SegmentedButton(
                                selected = mode == entry,
                                onClick = {
                                    if (mode == entry) return@SegmentedButton
                                    // The other view opens on the same weeks: today's week when on screen, else the first.
                                    val end = shown.plusDays(mode.span * 7L - 1)
                                    start = if (today in shown..end) thisMonday else shown
                                    target = null
                                    weekMode.value = entry == AgendaMode.Week
                                },
                                shape = SegmentedButtonDefaults.itemShape(index, AgendaMode.entries.size),
                                icon = {},
                            ) {
                                Icon(
                                    if (entry == AgendaMode.Grid) Icons.Outlined.CalendarViewMonth else Icons.AutoMirrored.Outlined.ViewList,
                                    contentDescription = if (entry == AgendaMode.Grid) "6 semaines" else "Semaine",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            RangeBar(
                title = French.range(shown, shown.plusDays(mode.span * 7L - 1), today),
                previous = if (mode == AgendaMode.Grid) "Mois précédent" else "Semaine précédente",
                next = if (mode == AgendaMode.Grid) "Mois suivant" else "Semaine suivante",
                onMove = ::move,
            )
            if (mode == AgendaMode.Grid) WeekdayHeader()
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                // Fixed heights: six weeks, or one, fill the screen whatever they hold.
                val row = maxHeight / mode.span
                LazyColumn(
                    state = list,
                    flingBehavior = rememberSnapFlingBehavior(list),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(weekCount, key = { it }) { index ->
                        val monday = monday(index)
                        Box(Modifier.fillMaxWidth().height(row)) {
                            when (mode) {
                                AgendaMode.Grid -> GridWeek(monday, clock, selected, days, pending) { day ->
                                    selected = day
                                    opened = day
                                }
                                AgendaMode.Week -> WeekPage(monday, clock, selected, days, pending) { day ->
                                    selected = day
                                    opened = day
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    opened?.let { day ->
        // The capture opens over the agenda: the sheet makes way.
        val openCapture = onOpenCapture?.let { open -> { id: String -> opened = null; open(id) } }
        DaySheet(day, days[day].orEmpty(), openCapture) { opened = null }
    }
}

/** ‹ the days on screen › */
@Composable
private fun RangeBar(title: String, previous: String, next: String, onMove: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onMove(false) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, previous) }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { onMove(true) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, next) }
    }
}

/** The column heads; the week numbers' column has none. */
@Composable
private fun WeekdayHeader() {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).clearAndSetSemantics {}) {
        Spacer(Modifier.width(WEEK_NUMBER_WIDTH))
        for (name in French.weekdaysShort) {
            Text(
                name,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private val WEEK_NUMBER_WIDTH = 22.dp

// Grid

/** A week of the grid: its number, then its seven days. */
@Composable
private fun GridWeek(
    monday: LocalDate,
    clock: Clock,
    selected: LocalDate,
    days: Map<LocalDate, List<ItemRecord>>,
    pending: Map<Long, ItemState>,
    open: (LocalDate) -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        Text(
            "${monday.isoWeek}",
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = if (monday == clock.today.monday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .width(WEEK_NUMBER_WIDTH)
                .padding(top = 5.dp)
                .semantics { contentDescription = "Semaine ${monday.isoWeek}" },
        )
        for (offset in 0 until 7) {
            val day = monday.plusDays(offset.toLong())
            val records = days[day].orEmpty()
            DayBox(day, clock, day == selected, records, horizontalEdge = day.minusDays(7).month != day.month, cornerRadius = 6.dp, open = open) {
                Column(Modifier.fillMaxSize().padding(horizontal = 1.dp).padding(top = 3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    DayNumber(day, clock, small = true)
                    FitFlow(
                        records,
                        spacing = 0.dp,
                        lineSpacing = 1.dp,
                        fullWidth = true,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        chip = { ItemChip(it, pending[it.id] ?: it.state, clock, compact = true) },
                        more = { count ->
                            Text(
                                "+$count",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 2.dp),
                            )
                        },
                    )
                }
            }
        }
    }
}

/**
 * A day's box, in the grid or the week: every other month lightly shaded, a stronger line where a month
 * starts, past days faded, and the selected one outlined.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.DayBox(
    day: LocalDate,
    clock: Clock,
    isSelected: Boolean,
    records: List<ItemRecord>,
    horizontalEdge: Boolean,
    cornerRadius: Dp,
    open: (LocalDate) -> Unit,
    content: @Composable () -> Unit,
) = DayBox(Modifier.weight(1f).fillMaxHeight(), day, clock, isSelected, records, horizontalEdge, verticalEdge = true, cornerRadius, open, content)

@Composable
private fun DayBox(
    modifier: Modifier,
    day: LocalDate,
    clock: Clock,
    isSelected: Boolean,
    records: List<ItemRecord>,
    horizontalEdge: Boolean,
    verticalEdge: Boolean,
    cornerRadius: Dp,
    open: (LocalDate) -> Unit,
    content: @Composable () -> Unit,
) {
    val shade = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.035f)
    val strong = MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)
    val hairline = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.primary
    val monthStartsLeft = verticalEdge && day.weekdayFromMonday > 0 && day.minusDays(1).month != day.month
    Box(
        modifier
            .background(if (day.monthValue % 2 == 0) shade else Color.Transparent)
            .drawBehind {
                val top = if (horizontalEdge) 1.dp.toPx() else 0.5.dp.toPx()
                drawRect(if (horizontalEdge) strong else hairline, size = Size(size.width, top))
                if (monthStartsLeft) drawRect(strong, size = Size(1.dp.toPx(), size.height))
            }
            .alpha(if (day < clock.today) 0.6f else 1f)
            .clickable { open(day) }
            .semantics(mergeDescendants = true) { contentDescription = dayLabel(day, records, clock) },
    ) {
        content()
        if (isSelected) Box(Modifier.matchParentSize().border(1.5.dp, accent, RoundedCornerShape(cornerRadius)))
    }
}

/** "Mercredi 30 décembre, 2 éléments". */
private fun dayLabel(day: LocalDate, records: List<ItemRecord>, clock: Clock): String {
    val count = when (records.size) {
        0 -> "rien de prévu"
        1 -> "1 élément"
        else -> "${records.size} éléments"
    }
    return "${French.capitalize(French.longDate(day, clock.today))}, $count"
}

// Week

/** A week, a day per row. */
@Composable
private fun WeekPage(
    monday: LocalDate,
    clock: Clock,
    selected: LocalDate,
    days: Map<LocalDate, List<ItemRecord>>,
    pending: Map<Long, ItemState>,
    open: (LocalDate) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Text(
            "Semaine ${monday.isoWeek}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (monday == clock.today.monday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp).height(20.dp).semantics { heading() },
        )
        for (offset in 0 until 7) {
            val day = monday.plusDays(offset.toLong())
            val records = days[day].orEmpty()
            DayBox(
                Modifier.fillMaxWidth().weight(1f),
                day, clock, day == selected, records,
                horizontalEdge = day.dayOfMonth == 1,
                verticalEdge = false,
                cornerRadius = 8.dp,
                open = open,
            ) {
                Row(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.width(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            French.weekdaysShort[day.weekdayFromMonday].uppercase(),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DayNumber(day, clock, small = false)
                        if (day.dayOfMonth == 1) {
                            Text(French.monthShort(day), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    FitFlow(
                        records,
                        spacing = 4.dp,
                        lineSpacing = 4.dp,
                        fullWidth = false,
                        modifier = Modifier.weight(1f).fillMaxHeight().padding(top = 2.dp),
                        chip = { ItemChip(it, pending[it.id] ?: it.state, clock, compact = false) },
                        more = { count ->
                            Text(
                                "+$count",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f), RoundedCornerShape(5.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        },
                    )
                }
            }
        }
    }
}

// Shared

/** The number of a day; today's in a circle, and the month on the 1st in the grid. */
@Composable
private fun DayNumber(day: LocalDate, clock: Clock, small: Boolean) {
    val isToday = day == clock.today
    val first = day.dayOfMonth == 1
    val accent = MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(
            Modifier
                .defaultMinSize(if (small) 18.dp else 28.dp, if (small) 18.dp else 28.dp)
                .background(if (isToday) accent else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "${day.dayOfMonth}",
                fontSize = if (small) 12.sp else 17.sp,
                fontWeight = if (isToday || first) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    isToday -> MaterialTheme.colorScheme.onPrimary
                    first -> accent
                    else -> MaterialTheme.colorScheme.onSurface
                },
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.padding(horizontal = 3.dp),
            )
        }
        if (small && first) {
            Text(French.monthShort(day), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent, maxLines = 1, overflow = TextOverflow.Clip)
        }
    }
}

/** An item in a day of the agenda: its time, then its title, on one line. */
@Composable
private fun ItemChip(record: ItemRecord, state: ItemState, clock: Clock, compact: Boolean) {
    val active = state == ItemState.active
    val late = Timing.isLate(record.copy(state = state), clock)
    val color = if (late) Koun.colors.danger else record.kind.color
    val text = if (active) color else MaterialTheme.colorScheme.onSurfaceVariant
    val textSize = if (compact) 10.sp else 12.sp
    Row(
        Modifier
            .alpha(if (active) 1f else 0.7f)
            .then(
                if (compact) {
                    Modifier.clip(RoundedCornerShape(2.dp)).drawBehind {
                        drawRect(color.copy(alpha = 0.12f))
                        drawRect(color, Offset.Zero, Size(2.dp.toPx(), size.height))
                    }
                } else {
                    Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(5.dp))
                },
            )
            .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = if (compact) 0.5.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (record.item.isImportant) {
            Icon(Icons.Filled.Bolt, null, tint = Koun.colors.warn, modifier = Modifier.size(if (compact) 10.dp else 12.dp))
        }
        // The grid's days are too narrow for times: its sheet has them.
        val time = record.dueTime
        if (!compact && time != null) {
            Text(time, fontSize = textSize, fontWeight = FontWeight.SemiBold, color = text, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
        }
        Text(
            record.title,
            fontSize = textSize,
            color = text,
            maxLines = 1,
            overflow = if (compact) TextOverflow.Clip else TextOverflow.Ellipsis,
            textDecoration = if (active) null else TextDecoration.LineThrough,
            style = MaterialTheme.typography.bodySmall.copy(lineHeight = textSize * 1.25f),
        )
    }
}

/**
 * Lays [items] out in lines, as many as fit in the height given; when some are left over, the last place holds
 * [more] with their count.
 */
@Composable
private fun <T> FitFlow(
    items: List<T>,
    spacing: Dp,
    lineSpacing: Dp,
    /** Each item takes a whole line. */
    fullWidth: Boolean,
    modifier: Modifier = Modifier,
    chip: @Composable (T) -> Unit,
    more: @Composable (Int) -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = spacing.roundToPx()
        val lineGap = lineSpacing.roundToPx()
        val itemConstraints = if (fullWidth) Constraints.fixedWidth(width) else Constraints(maxWidth = width)
        val chips = items.mapIndexed { index, item -> subcompose("item-$index") { chip(item) }.first().measure(itemConstraints) }

        fun arrange(placeables: List<Placeable>): List<IntOffset>? {
            val positions = mutableListOf<IntOffset>()
            var x = 0
            var y = 0
            var line = 0
            for (placeable in placeables) {
                if (x > 0 && x + placeable.width > width) {
                    x = 0
                    y += line + lineGap
                    line = 0
                }
                if (y + placeable.height > height) return null
                positions += IntOffset(x, y)
                x += placeable.width + gap
                line = max(line, placeable.height)
            }
            return positions
        }

        var placed: List<Placeable> = chips
        var positions = arrange(chips)
        if (positions == null) {
            placed = emptyList()
            for (count in chips.size - 1 downTo 0) {
                val rest = subcompose("more-${chips.size - count}") { more(chips.size - count) }.first().measure(Constraints(maxWidth = width))
                val candidate = chips.take(count) + rest
                val fits = arrange(candidate)
                if (fits != null) {
                    placed = candidate
                    positions = fits
                    break
                }
            }
        }
        layout(width, height) {
            positions?.forEachIndexed { index, position -> placed[index].place(position) }
        }
    }
}

// A day

/** The detail of a day, in a sheet that opens on half the screen and leaves the weeks visible above it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DaySheet(day: LocalDate, records: List<ItemRecord>, onOpenCapture: ((String) -> Unit)?, onClose: () -> Unit) {
    val clock = rememberClock()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val sub = when (clock.today.daysTo(day)) {
        0 -> "aujourd'hui"
        1 -> "demain"
        -1 -> "hier"
        in Int.MIN_VALUE..-2 -> "passé"
        else -> null
    }
    // The sheet is a window above the tabs' one: it draws its own confetti.
    DisposableEffect(Unit) {
        Celebrations.sheets += 1
        onDispose { Celebrations.sheets -= 1 }
    }
    // The screen's background, for the rows' cards to stand out as in Maintenant.
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxHeight()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                        Text(French.capitalize(French.longDate(day, clock.today)), style = MaterialTheme.typography.titleLarge)
                        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fermer") }
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)) {
                    if (records.isEmpty()) {
                        item {
                            Text(
                                "Rien de prévu ce jour-là.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .padding(16.dp),
                            )
                        }
                    }
                    itemsIndexed(records, key = { _, record -> record.id }) { index, record ->
                        TaskRow(
                            record,
                            groupShape(index, records.size),
                            Modifier.animateItem().padding(horizontal = 16.dp, vertical = 1.dp),
                            When.agenda(record, clock),
                            onOpenCapture = onOpenCapture,
                        )
                    }
                }
            }
            CelebrationLayer()
        }
    }
}
