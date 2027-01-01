package com.pixelbrew.koun.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.pixelbrew.koun.api.models.CaptureStatus
import com.pixelbrew.koun.api.models.ItemKind

/** The dashboard's colours (`server/assets/style.css`), for light or dark mode. */
@Immutable
data class KounColors(
    val accent: Color,
    val ok: Color,
    val warn: Color,
    val danger: Color,
    val info: Color,
    val todo: Color,
    val reminder: Color,
    val event: Color,
    val note: Color,
    val agent: Color,
)

private val Light = KounColors(
    accent = Color(0xFF4353D9), ok = Color(0xFF1D8A4E), warn = Color(0xFFB86A00), danger = Color(0xFFC93A2E),
    info = Color(0xFF3A72D8), todo = Color(0xFF3A72D8), reminder = Color(0xFFC77700), event = Color(0xFF7B4BD6),
    note = Color(0xFF1F8A5B), agent = Color(0xFFC2417A),
)

private val Dark = KounColors(
    accent = Color(0xFF8E9BFF), ok = Color(0xFF4CC27E), warn = Color(0xFFF0A23B), danger = Color(0xFFF2685C),
    info = Color(0xFF6EA2FF), todo = Color(0xFF6EA2FF), reminder = Color(0xFFF0A23B), event = Color(0xFFA98BFF),
    note = Color(0xFF4CC28A), agent = Color(0xFFEF7AAB),
)

private val LocalKounColors = staticCompositionLocalOf { Light }

object Koun {
    val colors: KounColors
        @Composable @ReadOnlyComposable get() = LocalKounColors.current
}

// Dynamic colour stays off: the app looks like koun, not like the wallpaper.
@Composable
fun KounTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) Dark else Light
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = Color(0xFF0B1470),
            primaryContainer = Color(0xFF2A37A8),
            onPrimaryContainer = Color(0xFFDFE0FF),
            secondaryContainer = Color(0xFF2E3150),
            error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = Color.White,
            primaryContainer = Color(0xFFDFE0FF),
            onPrimaryContainer = Color(0xFF0B1470),
            secondaryContainer = Color(0xFFE1E2F9),
            error = colors.danger,
        )
    }
    CompositionLocalProvider(LocalKounColors provides colors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

val ItemKind.emoji: String
    get() = when (this) {
        ItemKind.todo -> "☑️"
        ItemKind.reminder -> "🔔"
        ItemKind.event -> "📅"
        ItemKind.note -> "🧠"
        ItemKind.complex -> "🤖"
        ItemKind.unknown_default_open_api -> "❔"
    }

val ItemKind.icon: ImageVector
    get() = when (this) {
        ItemKind.todo -> Icons.Outlined.Checklist
        ItemKind.reminder -> Icons.Outlined.NotificationsNone
        ItemKind.event -> Icons.Outlined.CalendarMonth
        ItemKind.note -> Icons.Outlined.Psychology
        ItemKind.complex -> Icons.Outlined.AutoAwesome
        ItemKind.unknown_default_open_api -> Icons.AutoMirrored.Outlined.HelpOutline
    }

/** The kind's name where there is room for it: "Tâche pour les agents". */
val ItemKind.longLabel: String
    get() = when (this) {
        ItemKind.todo -> "À faire"
        ItemKind.reminder -> "Rappel"
        ItemKind.event -> "Événement"
        ItemKind.note -> "Mémoire"
        ItemKind.complex -> "Tâche pour les agents"
        ItemKind.unknown_default_open_api -> "Autre"
    }

val ItemKind.color: Color
    @Composable @ReadOnlyComposable get() = when (this) {
        ItemKind.todo -> Koun.colors.todo
        ItemKind.reminder -> Koun.colors.reminder
        ItemKind.event -> Koun.colors.event
        ItemKind.note -> Koun.colors.note
        ItemKind.complex -> Koun.colors.agent
        ItemKind.unknown_default_open_api -> MaterialTheme.colorScheme.onSurfaceVariant
    }

/** The label of the status pill, without emoji. */
val CaptureStatus.pillLabel: String
    get() = when (this) {
        CaptureStatus.received -> "Reçu"
        CaptureStatus.transcribing -> "Transcription…"
        CaptureStatus.classifying -> "Analyse…"
        CaptureStatus.done -> "Traité"
        CaptureStatus.needs_review -> "À vérifier"
        CaptureStatus.failed -> "Échec"
        CaptureStatus.unknown_default_open_api -> "En cours"
    }

val CaptureStatus.tint: Color
    @Composable @ReadOnlyComposable get() = when (this) {
        CaptureStatus.done -> Koun.colors.ok
        CaptureStatus.needs_review -> Koun.colors.warn
        CaptureStatus.failed -> Koun.colors.danger
        else -> Koun.colors.accent
    }
