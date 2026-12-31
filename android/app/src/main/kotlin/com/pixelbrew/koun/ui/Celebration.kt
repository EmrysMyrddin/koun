package com.pixelbrew.koun.ui

import android.animation.ValueAnimator
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.MaterialTheme
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.model.PlanStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Confetti and words of praise when something gets done. They are drawn on a layer above the whole screen
 * ([CelebrationLayer]), so that they can fly out of the row they come from.
 */
object Celebrations {
    internal val bursts = mutableStateListOf<Burst>()

    /** Sheets open, each a window with its own layer: the main one stays still meanwhile. */
    var sheets by mutableIntStateOf(0)
    private var warm = false

    /** "Remove animations" is on: only the haptic. */
    val reduceMotion: Boolean get() = !ValueAnimator.areAnimatorsEnabled()

    /**
     * The user just marked [record] done, from [origin] (window coordinates): a haptic, confetti and a word of
     * praise, and confetti all over when nothing is left for today.
     */
    fun done(record: ItemRecord, origin: Offset, tint: Color) {
        val plan = PlanStore.now.value
        val today = plan?.today.orEmpty()
        val clears = today.any { it.id == record.id } &&
            today.all { it.id == record.id || PlanStore.state(it) != ItemState.active }
        val done = plan?.doneToday.orEmpty().map { it.id }.toMutableSet()
        done += PlanStore.pending.value.filterValues { it == ItemState.done }.keys
        done += record.id

        Haptics.tick()
        val reduce = reduceMotion
        if (!reduce) tick(origin, tint, if (clears) null else done.size)
        if (clears) {
            KounApp.instance.scope.launch {
                delay(550)
                Haptics.allDone()
                if (!reduce) rain()
            }
        }
    }

    /** An item done: confetti out of [origin], and a word of praise unless the rain follows, with its own. */
    private fun tick(origin: Offset, tint: Color, doneToday: Int?) {
        val praise = doneToday?.let { praises.random() to if (it > 1) "$it faites aujourd'hui" else "La première de la journée" }
        add(Burst(Burst.Kind.Tick(origin, praise), Burst.explosion(tint)))
    }

    /** Nothing left for today: confetti falling over the whole screen. */
    private fun rain() = add(Burst(Burst.Kind.Rain("Journée bouclée !"), Burst.downpour()))

    /** Draws a burst out of sight once, so that the first real one does not wait for fonts and drawing. */
    fun warmUp() {
        Haptics.prepare()
        if (warm) return
        warm = true
        add(Burst(Burst.Kind.Tick(Offset(-4000f, -4000f), "Bravo !" to "1"), Burst.explosion(Color.Green)))
    }

    private fun add(burst: Burst) {
        bursts.add(burst)
        KounApp.instance.scope.launch {
            delay((burst.life * 1000).toLong() + 100)
            bursts.remove(burst)
        }
    }

    /** Picked at random: the same word every time stops meaning anything. */
    private val praises = listOf(
        "Bravo !", "Bien joué !", "Et hop !", "Une de moins !", "Super !", "Génial !", "Au top !",
        "Yes !", "Impeccable !", "Chapeau !", "Trop fort !", "Nickel !", "Belle bête !", "C'est fait !",
    )
}

/** Where the confetti of the rows below are drawn: over the whole window, letting touches through. */
@Composable
fun CelebrationLayer(modifier: Modifier = Modifier, enabled: Boolean = true) {
    val bursts = Celebrations.bursts
    var frame by remember { mutableLongStateOf(System.nanoTime()) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val colors = Koun.colors
    val bubble = MaterialTheme.colorScheme.surfaceContainerHigh
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    LaunchedEffect(Unit) {
        snapshotFlow { bursts.isNotEmpty() }.collect { active ->
            while (active && bursts.isNotEmpty()) withFrameNanos { frame = it }
        }
    }

    Canvas(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() }
            .clearAndSetSemantics {},
    ) {
        if (!enabled || bursts.isEmpty()) return@Canvas
        val style = Style(colors.ok, bubble, secondary, measurer)
        translate(-origin.x, -origin.y) {
            for (burst in bursts) burst.draw(this, style, origin, size, (frame - burst.start) / 1e9)
        }
    }
}

internal class Style(val ok: Color, val bubble: Color, val secondary: Color, val measurer: TextMeasurer)

private val palette = listOf(
    Color(0xFF1D8A4E), Color(0xFFFFD60A), Color(0xFFFF4F9A), Color(0xFF3A8BFF), Color(0xFF8E5BFF), Color(0xFFFF9F0A),
)

internal class Piece(
    val shape: Shape,
    val color: Color,
    /** In dp, as are the positions and speeds below. */
    val size: Float,
    /** From the origin for an explosion; for rain, `x` is a share of the width. */
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    /** Turns, and flips around its own axis like a paper strip, in radians per second. */
    val spin: Float,
    val flip: Float,
    /** Rain sways from side to side. */
    val sway: Float,
    val phase: Float,
    val delay: Double,
    val life: Double,
) {
    enum class Shape { Dot, Strip, Star }
}

private fun Random.between(from: Float, to: Float) = from + nextFloat() * (to - from)
private fun Random.between(from: Double, to: Double) = from + nextDouble() * (to - from)

internal class Burst(val kind: Kind, val pieces: List<Piece>) {
    sealed interface Kind {
        class Tick(val origin: Offset, val praise: Pair<String, String>?) : Kind
        class Rain(val title: String) : Kind
    }

    val start = System.nanoTime()

    val life: Double = run {
        val pieces = pieces.maxOfOrNull { it.delay + it.life } ?: 0.0
        when (kind) {
            is Kind.Tick -> max(pieces, PRAISE_LIFE + 0.1)
            is Kind.Rain -> max(pieces, TITLE_LIFE + 0.15)
        }
    }

    fun draw(scope: DrawScope, style: Style, offset: Offset, size: Size, elapsed: Double) = with(scope) {
        when (kind) {
            is Kind.Tick -> {
                drawRing(style, kind.origin, elapsed)
                for (piece in pieces) drawExploding(piece, kind.origin, elapsed)
                kind.praise?.let { (praise, count) ->
                    // Above the row, to leave its title in sight.
                    drawPraise(style, praise, count, Offset(kind.origin.x + 34.dp.toPx(), kind.origin.y - 52.dp.toPx()), elapsed)
                }
            }
            is Kind.Rain -> {
                for (piece in pieces) drawFalling(piece, offset, size, elapsed)
                drawTitle(style, kind.title, Offset(offset.x + size.width / 2, offset.y + size.height * 0.38f), elapsed)
            }
        }
    }

    /** A shockwave around the tick as it bounces. */
    private fun DrawScope.drawRing(style: Style, center: Offset, elapsed: Double) {
        val progress = ((elapsed - 0.06) / 0.7).toFloat()
        if (progress <= 0 || progress >= 1) return
        val eased = 1 - (1 - progress).pow(3)
        val radius = (13 + 52 * eased).dp.toPx()
        drawCircle(
            style.ok.copy(alpha = 0.8f * (1 - progress)),
            radius,
            center,
            style = Stroke(width = (5 * (1 - progress) + 0.5f).dp.toPx()),
        )
    }

    private fun DrawScope.drawExploding(piece: Piece, origin: Offset, elapsed: Double) {
        val t = elapsed - piece.delay
        if (t <= 0 || t >= piece.life) return
        // Air slows them down, gravity pulls them down at a falling speed of `gravity / drag`.
        val drag = 2.6
        val gravity = 650.0
        val slowed = (1 - exp(-drag * t)) / drag
        val x = origin.x + (piece.vx * slowed).dp.toPx()
        val y = origin.y + (piece.vy * slowed + gravity / drag * (t - slowed)).dp.toPx()
        drawPiece(piece, Offset(x, y), t, fade(t, piece.life))
    }

    private fun DrawScope.drawFalling(piece: Piece, offset: Offset, size: Size, elapsed: Double) {
        val t = elapsed - piece.delay
        if (t <= 0 || t >= piece.life) return
        val x = offset.x + piece.x * size.width + (sin(t * 3 + piece.phase) * piece.sway).dp.toPx()
        val y = offset.y + (piece.y + piece.vy * t).dp.toPx()
        drawPiece(piece, Offset(x, y), t, fade(t, piece.life))
    }

    /** Full, then fading over the last third of its life. */
    private fun fade(t: Double, life: Double): Float = min(1.0, (life - t) / (life / 3)).toFloat()

    private fun DrawScope.drawPiece(piece: Piece, point: Offset, t: Double, alpha: Float) {
        val s = piece.size.dp.toPx()
        val color = piece.color.copy(alpha = alpha)
        withTransform({
            translate(point.x, point.y)
            rotateRad((piece.phase + piece.spin * t).toFloat(), Offset.Zero)
        }) {
            when (piece.shape) {
                Piece.Shape.Dot -> drawCircle(color, s / 2, Offset.Zero)
                Piece.Shape.Strip -> scale(cos(piece.phase + piece.flip * t).toFloat(), 1f, Offset.Zero) {
                    drawRoundRect(color, Offset(-s * 0.7f, -s * 0.25f), Size(s * 1.4f, s * 0.5f), CornerRadius(1.dp.toPx()))
                }
                Piece.Shape.Star -> {
                    val pulse = 0.8f + 0.3f * sin(piece.flip * t).toFloat()
                    scale(pulse, pulse, Offset.Zero) { drawPath(sparkle(s * 0.75f), color) }
                }
            }
        }
    }

    /** A four-pointed star. */
    private fun sparkle(r: Float) = Path().apply {
        val points = listOf(0f to -1f, 0.22f to -0.22f, 1f to 0f, 0.22f to 0.22f, 0f to 1f, -0.22f to 0.22f, -1f to 0f, -0.22f to -0.22f)
        moveTo(points[0].first * r, points[0].second * r)
        for ((x, y) in points.drop(1)) lineTo(x * r, y * r)
        close()
    }

    /** Pops, floats up slowly and fades. */
    private fun DrawScope.drawPraise(style: Style, praise: String, count: String, point: Offset, elapsed: Double) {
        val t = elapsed - 0.1
        val life = PRAISE_LIFE - 0.1
        if (t <= 0 || t >= life) return
        val alpha = (if (t < 0.12) t / 0.12 else if (t > life - 0.6) max(0.0, (life - t) / 0.6) else 1.0).toFloat()
        val rise = (34 * (1 - (1 - t / life).pow(2))).toFloat().dp.toPx()
        val scale = (if (t < 0.16) 0.5 + 0.7 * (t / 0.16) else max(1.0, 1.2 - 0.2 * ((t - 0.16) / 0.25))).toFloat()
        val title = style.measurer.measure(praise, TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Black, color = style.ok))
        val sub = style.measurer.measure(count, TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = style.secondary))
        withTransform({
            translate(point.x, point.y - rise)
            scale(scale, scale, Offset.Zero)
        }) {
            // In a bubble, to stay readable over the text below.
            val padding = 12.dp.toPx()
            val bubble = Rect(
                -padding,
                -title.size.height - 7.dp.toPx(),
                max(title.size.width, sub.size.width) + padding,
                sub.size.height + 7.dp.toPx(),
            )
            drawBubble(bubble, 16.dp.toPx(), style.bubble.copy(alpha = alpha), Color.Black.copy(alpha = 0.2f * alpha), 10.dp.toPx())
            drawRoundRect(
                style.ok.copy(alpha = 0.35f * alpha), bubble.topLeft, bubble.size, CornerRadius(16.dp.toPx()),
                style = Stroke(1.5.dp.toPx()),
            )
            drawLayout(title, Offset(0f, -title.size.height.toFloat()), alpha)
            drawLayout(sub, Offset(1.dp.toPx(), 0f), alpha)
        }
    }

    /** The big title of the rain. */
    private fun DrawScope.drawTitle(style: Style, title: String, point: Offset, elapsed: Double) {
        val t = elapsed - 0.15
        val life = TITLE_LIFE - 0.15
        if (t <= 0 || t >= life) return
        val alpha = (if (t < 0.15) t / 0.15 else if (t > life - 0.7) max(0.0, (life - t) / 0.7) else 1.0).toFloat()
        val scale = (if (t < 0.2) 0.4 + 0.9 * (t / 0.2) else max(1.0, 1.3 - 0.3 * ((t - 0.2) / 0.25))).toFloat()
        val angle = (-4 * max(0.0, 1 - t / 0.45) * PI / 180).toFloat()
        val text = style.measurer.measure(title, TextStyle(fontSize = 36.sp, fontWeight = FontWeight.Black, color = Color.White))
        withTransform({
            translate(point.x, point.y)
            scale(scale, scale, Offset.Zero)
            rotateRad(angle, Offset.Zero)
        }) {
            val w = text.size.width.toFloat()
            val h = text.size.height.toFloat()
            val bubble = Rect(-w / 2 - 24.dp.toPx(), -h / 2 - 14.dp.toPx(), w / 2 + 24.dp.toPx(), h / 2 + 14.dp.toPx())
            drawBubble(bubble, bubble.height / 2, style.ok.copy(alpha = alpha), style.ok.copy(alpha = 0.5f * alpha), 18.dp.toPx())
            drawLayout(text, Offset(-w / 2, -h / 2), alpha)
        }
    }

    /** A rounded box with a soft shadow below it. */
    private fun DrawScope.drawBubble(rect: Rect, radius: Float, fill: Color, shadow: Color, blur: Float) {
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = fill.toArgb()
                setShadowLayer(blur, 0f, blur / 3, shadow.toArgb())
            }
            canvas.nativeCanvas.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, radius, radius, paint)
        }
    }

    private fun DrawScope.drawLayout(layout: TextLayoutResult, at: Offset, alpha: Float) = drawText(layout, topLeft = at, alpha = alpha)

    companion object {
        /** How long the praise and the rain's title stay, to be read. */
        const val PRAISE_LIFE = 2.9
        const val TITLE_LIFE = 3.8

        /** Out of the tick, mostly upwards. */
        fun explosion(tint: Color): List<Piece> {
            val colors = palette + tint + tint
            val random = Random.Default
            return (0 until 48).map { index ->
                val upwards = index % 4 != 0
                val angle = if (upwards) random.between(-PI * 0.95, -PI * 0.05) else random.between(0.0, 2 * PI)
                val speed = random.between(180f, 600f)
                Piece(
                    shape = Piece.Shape.entries.random(),
                    color = colors.random(),
                    size = random.between(4.5f, 9f),
                    x = 0f, y = 0f,
                    vx = (cos(angle) * speed).toFloat(), vy = (sin(angle) * speed).toFloat(),
                    spin = random.between(-9f, 9f), flip = random.between(6f, 16f),
                    sway = 0f, phase = random.between(0f, 2 * PI.toFloat()),
                    delay = random.between(0.06, 0.12), life = random.between(1.5, 2.3),
                )
            }
        }

        /** From above the screen, swaying down. */
        fun downpour(): List<Piece> {
            val random = Random.Default
            return (0 until 170).map {
                Piece(
                    shape = Piece.Shape.entries.random(),
                    color = palette.random(),
                    size = random.between(6f, 11f),
                    x = random.nextFloat(), y = random.between(-260f, -20f),
                    vx = 0f, vy = random.between(220f, 400f),
                    spin = random.between(-6f, 6f), flip = random.between(4f, 10f),
                    sway = random.between(8f, 30f), phase = random.between(0f, 2 * PI.toFloat()),
                    delay = random.between(0.0, 1.2), life = random.between(2.8, 3.8),
                )
            }
        }
    }
}

/**
 * Strong patterns timed with the animations: `VibrationEffect.Composition` primitives where the vibrator has
 * them, a waveform otherwise.
 */
object Haptics {
    private val vibrator: Vibrator? by lazy {
        val context = KounApp.instance
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
        vibrator?.takeIf { it.hasVibrator() }
    }

    /**
     * How long each primitive plays, to start the next at its time. Empty when the vibrator lacks one, or before
     * Android 12, which cannot tell: the waveform plays instead.
     */
    private val durations: Map<Beat, Int> by lazy {
        val vibrator = vibrator ?: return@lazy emptyMap()
        if (Build.VERSION.SDK_INT < 31) return@lazy emptyMap()
        val click = VibrationEffect.Composition.PRIMITIVE_CLICK
        val thud = VibrationEffect.Composition.PRIMITIVE_THUD
        val tick = VibrationEffect.Composition.PRIMITIVE_TICK
        if (!vibrator.areAllPrimitivesSupported(click, thud, tick)) return@lazy emptyMap()
        Beat.entries.zip(vibrator.getPrimitiveDurations(click, thud, tick).toList()).toMap()
    }

    /** Asks the vibrator what it can do ahead, while nothing waits for it. */
    fun prepare() {
        durations
    }

    /** The press, the bounce with a thud, then crackles while the confetti flies. */
    fun tick() {
        val pulses = mutableListOf(Pulse(0, Beat.Click, 0.5f, 12), Pulse(80, Beat.Thud, 1f, 60))
        listOf(340, 420, 530, 610, 740, 860, 1020, 1200).forEachIndexed { index, time ->
            pulses += Pulse(time, Beat.Tick, 0.85f - index * 0.06f, 10)
        }
        play(pulses)
    }

    /** Three beats, then a long crackle while the confetti falls. */
    fun allDone() {
        val pulses = mutableListOf(Pulse(0, Beat.Click, 1f, 20), Pulse(140, Beat.Click, 1f, 20), Pulse(280, Beat.Thud, 1f, 90))
        for (index in 0 until 16) {
            pulses += Pulse(850 + index * 130 + Random.nextInt(0, 50), Beat.Tick, 0.9f - index * 0.03f, 10)
        }
        play(pulses)
    }

    /** In the order of [durations]. */
    private enum class Beat { Click, Thud, Tick }

    /** One beat of a pattern: a primitive at [at] ms, or, in a waveform, [length] ms at [scale]. */
    private class Pulse(val at: Int, val beat: Beat, val scale: Float, val length: Int)

    private fun play(pulses: List<Pulse>) {
        val vibrator = vibrator ?: return
        val effect = composition(pulses) ?: waveform(pulses, vibrator.hasAmplitudeControl())
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            vibrator.vibrate(effect)
        }
    }

    private fun composition(pulses: List<Pulse>): VibrationEffect? {
        if (Build.VERSION.SDK_INT < 31 || durations.isEmpty()) return null
        val composition = VibrationEffect.startComposition()
        // A primitive's delay counts from the end of the one before.
        var end = 0
        for (pulse in pulses) {
            val delay = max(0, pulse.at - end)
            val primitive = when (pulse.beat) {
                Beat.Click -> VibrationEffect.Composition.PRIMITIVE_CLICK
                Beat.Thud -> VibrationEffect.Composition.PRIMITIVE_THUD
                Beat.Tick -> VibrationEffect.Composition.PRIMITIVE_TICK
            }
            composition.addPrimitive(primitive, pulse.scale.coerceIn(0f, 1f), delay)
            end += delay + (durations[pulse.beat] ?: 0)
        }
        return composition.compose()
    }

    private fun waveform(pulses: List<Pulse>, amplitudes: Boolean): VibrationEffect {
        val timings = mutableListOf<Long>()
        val levels = mutableListOf<Int>()
        var end = 0
        for (pulse in pulses) {
            val gap = max(0, pulse.at - end)
            timings += gap.toLong()
            levels += 0
            timings += pulse.length.toLong()
            levels += (pulse.scale * 255).toInt().coerceIn(1, 255)
            end += gap + pulse.length
        }
        return if (amplitudes) {
            VibrationEffect.createWaveform(timings.toLongArray(), levels.toIntArray(), -1)
        } else {
            VibrationEffect.createWaveform(timings.toLongArray(), -1)
        }
    }
}
