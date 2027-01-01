package com.pixelbrew.koun.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.model.PlanStore
import com.pixelbrew.koun.model.Recorder
import com.pixelbrew.koun.model.ServerSetup
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map

enum class AppTab(val title: String, val icon: ImageVector) {
    Now("Maintenant", Icons.Outlined.WbSunny),
    Agenda("Agenda", Icons.Outlined.CalendarMonth),
    Captures("Captures", Icons.Outlined.GraphicEq),
    Settings("Réglages", Icons.Outlined.Settings),
}

@Composable
fun RootScreen() {
    var tab by rememberSaveable { mutableStateOf(AppTab.Now) }
    val linkMessage by ServerSetup.linkMessage.collectAsStateWithLifecycle()
    val recordError by Recorder.error.collectAsStateWithLifecycle()
    val actionError by PlanStore.actionError.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    var toast by remember { mutableStateOf<String?>(null) }
    /** The capture open on each tab, over the tab's own screen, which keeps its place beneath. */
    val opened = remember { mutableStateMapOf<AppTab, String>() }
    fun open(id: String) {
        opened[tab] = id
    }

    LaunchedEffect(Unit) {
        Recorder.capture.map { it != null }.distinctUntilChanged().drop(1).collect { recording ->
            if (recording) haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
        }
    }
    LaunchedEffect(Unit) {
        Recorder.stops.collect { message ->
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            toast = message
        }
    }
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(2_000)
            toast = null
        }
    }

    Scaffold(
        bottomBar = {
            Column {
                RecordBar()
                NavigationBar {
                    for (entry in AppTab.entries) {
                        NavigationBarItem(
                            selected = tab == entry,
                            // Again on the tab it shows: back to its first screen.
                            onClick = {
                                if (tab == entry) opened.remove(entry)
                                tab = entry
                            },
                            icon = { Icon(entry.icon, contentDescription = null) },
                            label = { Text(entry.title) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            val capture = opened[tab]
            Box(if (capture != null) Modifier.clearAndSetSemantics {} else Modifier) {
                when (tab) {
                    AppTab.Now -> NowScreen(onShowAgenda = { tab = AppTab.Agenda }, onOpenSettings = { tab = AppTab.Settings }, onOpenCapture = ::open)
                    AppTab.Agenda -> AgendaScreen(onOpenCapture = ::open)
                    AppTab.Captures -> CapturesScreen(onOpenCapture = ::open, onOpenSettings = { tab = AppTab.Settings })
                    AppTab.Settings -> SettingsScreen()
                }
            }
            if (capture != null) {
                val current = tab
                BackHandler { opened.remove(current) }
                key(current, capture) { CaptureDetailScreen(capture, onClose = { opened.remove(current) }) }
            }
        }
    }

    CelebrationLayer(enabled = Celebrations.sheets == 0)

    Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = toast != null,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp, shadowElevation = 6.dp, modifier = Modifier.padding(top = 12.dp)) {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Koun.colors.ok)
                    Spacer(Modifier.width(8.dp))
                    Text(toast.orEmpty(), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }

    actionError?.let { text ->
        AlertDialog(
            onDismissRequest = { PlanStore.actionError.value = null },
            confirmButton = { TextButton(onClick = { PlanStore.actionError.value = null }) { Text("OK") } },
            title = { Text("Action impossible") },
            text = { Text(text) },
        )
    }

    linkMessage?.let { text ->
        AlertDialog(
            onDismissRequest = { ServerSetup.linkMessage.value = null },
            confirmButton = { TextButton(onClick = { ServerSetup.linkMessage.value = null }) { Text("OK") } },
            title = { Text("Koun") },
            text = { Text(text) },
        )
    }

    recordError?.let { text ->
        AlertDialog(
            onDismissRequest = { Recorder.error.value = null },
            confirmButton = { TextButton(onClick = { Recorder.error.value = null }) { Text("OK") } },
            dismissButton = if (text == Recorder.MICROPHONE_DENIED) {
                {
                    TextButton(
                        onClick = {
                            Recorder.error.value = null
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                            )
                        },
                    ) { Text("Réglages") }
                }
            } else {
                null
            },
            title = { Text("Enregistrement impossible") },
            text = { Text(text) },
        )
    }
}
