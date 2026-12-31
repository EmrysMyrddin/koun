package com.pixelbrew.koun.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.core.French
import com.pixelbrew.koun.core.When
import com.pixelbrew.koun.core.title
import com.pixelbrew.koun.model.PlanStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * One line of a task list: tick, title, kind and details, and when. Swipe right for done, left to cancel (or
 * reopen once closed), long press for the same; a tap opens the message it comes from. An agent's task has no
 * tick: the agent says when it is done, and the user can only cancel it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TaskRow(
    record: ItemRecord,
    shape: Shape,
    modifier: Modifier = Modifier,
    whenText: When? = null,
    /** Replaces the details written under the title. */
    details: List<String>? = null,
    onOpenCapture: ((String) -> Unit)? = null,
) {
    val pending by PlanStore.pending.collectAsStateWithLifecycle()
    val state = pending[record.id] ?: record.state
    val active = state == ItemState.active
    val agent = record.kind == ItemKind.complex
    val tint = record.kind.color
    val scope = rememberCoroutineScope()

    /** Times the user marked it done here, for the bounce. */
    var cheers by remember { mutableIntStateOf(0) }
    /** Just done: the row glows until it moves away. */
    var glowing by remember { mutableStateOf(false) }
    var tickCenter by remember { mutableStateOf(Offset.Zero) }
    var menu by remember { mutableStateOf(false) }

    fun act(target: ItemState) {
        if (target == ItemState.done) {
            Celebrations.done(record, tickCenter, tint)
            cheers += 1
            glowing = true
            KounApp.instance.scope.launch {
                // Where the row stays, as in the agenda's day sheet.
                delay(3_000)
                glowing = false
            }
        }
        PlanStore.set(record, target)
    }

    val swipe = rememberSwipeToDismissBoxState()
    /** Whether the row was open when swiped: its background keeps that label while it slides back. */
    var swipedOpen by remember { mutableStateOf<Boolean?>(null) }
    val captureId = record.captureId?.toString()
    val actions = buildList {
        if (active) {
            if (!agent) add(CustomAccessibilityAction("Fait") { act(ItemState.done); true })
            add(CustomAccessibilityAction("Annuler") { act(ItemState.cancelled); true })
        } else {
            add(CustomAccessibilityAction("Rouvrir") { act(ItemState.active); true })
        }
    }

    Box(modifier.clip(shape)) {
        SwipeToDismissBox(
            state = swipe,
            enableDismissFromStartToEnd = active && !agent,
            onDismiss = { direction ->
                // Called again while the row slides back: one swipe, one action.
                if (swipedOpen != null) return@SwipeToDismissBox
                swipedOpen = active
                when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> act(ItemState.done)
                    SwipeToDismissBoxValue.EndToStart -> act(if (active) ItemState.cancelled else ItemState.active)
                    SwipeToDismissBoxValue.Settled -> Unit
                }
                scope.launch {
                    swipe.reset()
                    swipedOpen = null
                }
            },
            backgroundContent = { SwipeBackground(swipe.dismissDirection, swipedOpen ?: active) },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .glow(glowing)
                    .combinedClickable(
                        onClick = { if (captureId != null) onOpenCapture?.invoke(captureId) },
                        onLongClick = { menu = true },
                        onLongClickLabel = "Actions",
                    )
                    .semantics { customActions = actions }
                    .padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)
                    .bounce(cheers, TransformOrigin(0f, 0.5f), 1.04f),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .onGloballyPositioned { coordinates ->
                            val position = coordinates.positionInWindow()
                            tickCenter = Offset(position.x + coordinates.size.width / 2f, position.y + coordinates.size.height / 2f)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (agent && active) {
                        AgentBadge(working = record.taskRef != null)
                    } else {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = false, radius = 20.dp),
                                ) { act(if (active) ItemState.done else ItemState.active) }
                                .semantics { contentDescription = if (active) "Fait" else "Rouvrir" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Tick(state, cheers)
                        }
                    }
                }

                Column(Modifier.weight(1f).padding(top = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (record.item.isImportant) {
                            Icon(Icons.Filled.Bolt, "Important", tint = Koun.colors.warn, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(2.dp))
                        }
                        StruckTitle(record.title, state, Modifier.weight(1f, fill = false))
                        if (record.userLocked) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Filled.Lock,
                                "Modifié par vous : le relecteur n'y touche plus",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                    Meta(record, details ?: defaultDetails(record), doubt = if (active) record.doubt ?: record.item.doubt else null)
                }

                if (whenText != null && whenText.text.isNotEmpty()) {
                    val color = if (whenText.late) Koun.colors.danger else MaterialTheme.colorScheme.onSurfaceVariant
                    Column(Modifier.padding(top = 9.dp), horizontalAlignment = Alignment.End) {
                        Text(
                            whenText.text,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = color,
                            textAlign = TextAlign.End,
                        )
                        whenText.sub?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = color, textAlign = TextAlign.End) }
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (active) {
                if (!agent) {
                    DropdownMenuItem(
                        text = { Text("Fait") },
                        leadingIcon = { Icon(Icons.Filled.Check, null) },
                        onClick = { menu = false; act(ItemState.done) },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Annuler") },
                    leadingIcon = { Icon(Icons.Filled.Close, null) },
                    onClick = { menu = false; act(ItemState.cancelled) },
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Rouvrir") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, null) },
                    onClick = { menu = false; act(ItemState.active) },
                )
            }
        }
    }
}

/** Where and how long for events, and the message it comes from. */
@Composable
private fun defaultDetails(record: ItemRecord): List<String> {
    val server by KounApp.instance.library.server.collectAsStateWithLifecycle()
    val today = PlanStore.now.collectAsStateWithLifecycle().value?.date ?: LocalDate.now()
    return remember(record, server, today) {
        buildList {
            val event = (record.item as? com.pixelbrew.koun.core.Item.Event)?.value
            if (event != null) {
                event.durationMinutes?.takeIf { it > 0 }?.let { add(French.duration(it)) }
                event.location?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            record.captureId?.let { KounApp.instance.library.recordedAt(it.toString()) }?.let { add(French.source(it, today)) }
        }
    }
}

/** Kind, "À vérifier" and details on one line; the doubt itself below. */
@Composable
private fun Meta(record: ItemRecord, details: List<String>, doubt: String?) {
    val tint = record.kind.color
    val warn = Koun.colors.warn
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val text = buildAnnotatedString {
        appendInlineContent("kind", record.kind.emoji)
        withStyle(SpanStyle(color = tint)) { append(" ${record.kind.longLabel}") }
        if (doubt != null) withStyle(SpanStyle(color = warn)) { append("  ⚠️ À vérifier") }
        withStyle(SpanStyle(color = secondary)) { append(details.joinToString("") { " · $it" }) }
    }
    val inline = mapOf(
        "kind" to InlineTextContent(Placeholder(1.1.em, 1.1.em, PlaceholderVerticalAlign.TextCenter)) {
            Icon(record.kind.icon, null, tint = tint, modifier = Modifier.fillMaxSize())
        },
    )
    Text(text, inlineContent = inline, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (doubt != null) {
        Text(doubt, style = MaterialTheme.typography.bodySmall, color = warn, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SwipeBackground(direction: SwipeToDismissBoxValue, active: Boolean) {
    val (color, icon, label, alignment) = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> Quad(Koun.colors.ok, Icons.Filled.Check, "Fait", Alignment.CenterStart)
        SwipeToDismissBoxValue.EndToStart ->
            if (active) {
                Quad(Color(0xFF8E8E93), Icons.Filled.Close, "Annuler", Alignment.CenterEnd)
            } else {
                Quad(MaterialTheme.colorScheme.primary, Icons.AutoMirrored.Filled.Undo, "Rouvrir", Alignment.CenterEnd)
            }
        SwipeToDismissBoxValue.Settled -> return
    }
    Box(Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp), contentAlignment = alignment) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = Color.White)
            Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

/** Behind a row just done: it lights up green, a shine sweeps across, and it stays tinted. */
@Composable
private fun Modifier.glow(on: Boolean): Modifier {
    val ok = Koun.colors.ok
    val visible = remember { Animatable(0f) }
    val lit = remember { Animatable(0f) }
    LaunchedEffect(on) {
        if (on) {
            visible.snapTo(1f)
            lit.snapTo(0f)
            lit.animateTo(1f, tween(650, delayMillis = 120, easing = FastOutSlowInEasing))
        } else {
            visible.animateTo(0f, tween(500))
        }
    }
    return drawBehind {
        val alpha = visible.value
        if (alpha == 0f) return@drawBehind
        drawRect(ok.copy(alpha = alpha * (0.32f - 0.18f * lit.value)))
        val progress = lit.value
        if (progress in 0.001f..0.999f) {
            val width = size.width * 0.35f
            val x = -size.width * 0.45f + (size.width * 1.55f) * progress
            rotate(12f, Offset(x + width / 2, size.height / 2)) {
                drawRect(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = 0.55f * alpha), Color.Transparent),
                        startX = x,
                        endX = x + width,
                    ),
                    topLeft = Offset(x, -size.height),
                    size = androidx.compose.ui.geometry.Size(width, size.height * 3),
                )
            }
        }
    }
}

/** Each time [trigger] goes up: a quick squeeze, a pop to [peak] and a bouncy settle. */
@Composable
private fun Modifier.bounce(trigger: Int, origin: TransformOrigin, peak: Float, angle: Float = 0f): Modifier {
    val scale = remember { Animatable(1f) }
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        if (trigger == 0) return@LaunchedEffect
        launch {
            scale.animateTo(2 - peak + (peak - 1) * 0.3f, tween(80))
            scale.animateTo(peak, spring(dampingRatio = 0.7f, stiffness = 900f))
            scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessLow))
        }
        if (angle != 0f) {
            launch {
                delay(80)
                rotation.animateTo(angle, tween(120))
                rotation.animateTo(0f, spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessLow))
            }
        }
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        rotationZ = rotation.value
        transformOrigin = origin
    }
}

/** The round tick. Done: it fills green with a bounce and its check draws itself. */
@Composable
private fun Tick(state: ItemState, cheers: Int) {
    val done = state == ItemState.done
    val ok = Koun.colors.ok
    val ring = MaterialTheme.colorScheme.onSurfaceVariant
    val fill by animateFloatAsState(if (done) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 420f), label = "fill")
    val check by animateFloatAsState(
        if (done) 1f else 0f,
        if (done) tween(220, delayMillis = 120, easing = FastOutSlowInEasing) else tween(100, easing = LinearEasing),
        label = "check",
    )
    Box(
        Modifier
            .size(24.dp)
            .bounce(cheers, TransformOrigin.Center, 1.55f, angle = -14f)
            .drawBehind {
                val radius = size.minDimension / 2
                if (!done) drawCircle(ring.copy(alpha = 0.55f), radius - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                if (fill > 0.01f) {
                    drawCircle(ok.copy(alpha = fill.coerceIn(0f, 1f)), radius * (0.2f + 0.8f * fill).coerceAtLeast(0f))
                }
                if (check > 0f) {
                    val inset = 6.5.dp.toPx()
                    val w = size.width - inset * 2
                    val h = size.height - inset * 2
                    val path = Path().apply {
                        moveTo(inset, inset + h * 0.55f)
                        lineTo(inset + w * 0.38f, inset + h * 0.92f)
                        lineTo(inset + w, inset + h * 0.1f)
                    }
                    val measure = PathMeasure().apply { setPath(path, false) }
                    val partial = Path()
                    measure.getSegment(0f, measure.length * check, partial, true)
                    drawPath(partial, Color.White, style = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (state == ItemState.cancelled) {
            Icon(Icons.Filled.Close, null, tint = ring, modifier = Modifier.size(12.dp))
        }
    }
}

/** In place of the tick for an agent's task: it pulses while the agent works on it. */
@Composable
private fun AgentBadge(working: Boolean) {
    val tint = ItemKind.complex.color
    val pulse = if (working) {
        rememberInfiniteTransition(label = "agent").animateFloat(
            1f, 0.35f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
        ).value
    } else {
        1f
    }
    Box(
        Modifier
            .size(24.dp)
            .background(tint.copy(alpha = 0.12f), CircleShape)
            .border(1.5.dp, tint.copy(alpha = 0.5f), CircleShape)
            .semantics { contentDescription = if (working) "Un agent s'en occupe" else "En attente d'un agent" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            ItemKind.complex.icon,
            null,
            tint = tint,
            modifier = Modifier.size(14.dp).graphicsLayer { alpha = pulse; scaleX = 0.9f + 0.1f * pulse; scaleY = 0.9f + 0.1f * pulse },
        )
    }
}

/** The title, struck through once closed. When it gets done, the line runs across it from left to right. */
@Composable
private fun StruckTitle(title: String, state: ItemState, modifier: Modifier = Modifier) {
    val open = state == ItemState.active
    val color = if (open) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val line = if (state == ItemState.done) Koun.colors.ok else MaterialTheme.colorScheme.onSurfaceVariant
    val progress by animateFloatAsState(
        if (open) 0f else 1f,
        if (open) tween(150) else tween(400, delayMillis = 120, easing = FastOutSlowInEasing),
        label = "strike",
    )
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        title,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        onTextLayout = { layout = it },
        modifier = modifier.drawWithContent {
            drawContent()
            val text = layout ?: return@drawWithContent
            if (progress <= 0f) return@drawWithContent
            // Line after line, as if written by one stroke.
            val widths = (0 until text.lineCount).map { text.getLineRight(it) - text.getLineLeft(it) }
            var remaining = widths.sum() * progress
            for (index in 0 until text.lineCount) {
                if (remaining <= 0f) break
                val left = text.getLineLeft(index)
                val length = minOf(widths[index], remaining)
                val y = (text.getLineTop(index) + text.getLineBottom(index)) / 2 + 1.dp.toPx()
                drawLine(line, Offset(left, y), Offset(left + length, y), strokeWidth = 1.5.dp.toPx())
                remaining -= length
            }
        },
    )
}
