package com.pixelbrew.koun.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.model.ServerSetup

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

    Scaffold(
        bottomBar = {
            NavigationBar {
                for (entry in AppTab.entries) {
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = { Icon(entry.icon, contentDescription = null) },
                        label = { Text(entry.title) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            when (tab) {
                AppTab.Settings -> SettingsScreen()
                else -> Text(tab.title, Modifier.align(Alignment.Center))
            }
        }
    }

    linkMessage?.let { text ->
        AlertDialog(
            onDismissRequest = { ServerSetup.linkMessage.value = null },
            confirmButton = { TextButton(onClick = { ServerSetup.linkMessage.value = null }) { Text("OK") } },
            title = { Text("Koun") },
            text = { Text(text) },
        )
    }
}
