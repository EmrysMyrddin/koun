package com.pixelbrew.koun.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixelbrew.koun.model.Recorder
import kotlinx.coroutines.delay

/** The record button, above the tabs: tap to start, tap to stop. */
@Composable
fun RecordBar() {
    val context = LocalContext.current
    val capture by Recorder.capture.collectAsStateWithLifecycle()
    var level by remember { mutableFloatStateOf(0f) }
    var elapsed by remember { mutableLongStateOf(0L) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            Recorder.toggle(context)
        } else {
            Recorder.error.value = Recorder.MICROPHONE_DENIED
        }
    }

    LaunchedEffect(capture) {
        val started = capture?.recordedAt ?: return@LaunchedEffect
        while (true) {
            level = Recorder.level()
            elapsed = System.currentTimeMillis() - started
            delay(100)
        }
    }

    val recording = capture != null
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    val ask = if (recording) emptyArray() else Recorder.permissionsToAsk(context)
                    if (ask.isEmpty()) Recorder.toggle(context) else permissions.launch(ask)
                }
                .semantics { contentDescription = if (recording) "Arrêter" else "Enregistrer" }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(64.dp)
                    .background(Koun.colors.danger, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (recording) Icons.Filled.Stop else Icons.Filled.Mic,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            if (recording) {
                val seconds = elapsed / 1000
                Text(
                    "%d:%02d".format(seconds / 60, seconds % 60),
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                )
                Spacer(Modifier.width(16.dp))
                LevelBar(level, Modifier.weight(1f).height(8.dp))
            } else {
                Text("Enregistrer un message", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun LevelBar(level: Float, modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(level)
                .clip(CircleShape)
                .background(Koun.colors.danger),
        )
    }
}
