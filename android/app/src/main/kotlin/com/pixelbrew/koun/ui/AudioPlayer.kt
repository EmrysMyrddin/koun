package com.pixelbrew.koun.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.model.Recorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Plays the local file when the phone still has it, otherwise the server's copy. */
@Composable
fun AudioPlayer(id: String, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose { player?.release() }
    }
    LaunchedEffect(playing) {
        while (playing) {
            position = player?.currentPosition ?: 0
            delay(250)
        }
        position = player?.currentPosition ?: 0
    }

    fun toggle() {
        val loaded = player
        if (loaded != null) {
            if (loaded.isPlaying) {
                loaded.pause()
                playing = false
            } else if (!Recorder.isRecording) {
                loaded.start()
                playing = true
            }
            return
        }
        scope.launch {
            loading = true
            try {
                val file = audioFile(id)
                val created = withContext(Dispatchers.IO) {
                    MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        setDataSource(file.path)
                        prepare()
                    }
                }
                created.setOnCompletionListener {
                    playing = false
                    position = 0
                    it.seekTo(0)
                }
                player = created
                duration = created.duration
                error = null
                if (!Recorder.isRecording) {
                    created.start()
                    playing = true
                }
            } catch (failure: KounException) {
                error = if (failure is KounException.Server && failure.status == 404) "Audio introuvable sur le serveur." else failure.message
            } catch (failure: Exception) {
                error = "Lecture impossible : ${failure.message}"
            } finally {
                loading = false
            }
        }
    }

    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        IconButton(onClick = ::toggle, enabled = !loading, modifier = Modifier.size(48.dp)) {
            Icon(
                if (playing) Icons.Filled.PauseCircle else Icons.Filled.PlayCircle,
                contentDescription = if (playing) "Pause" else "Écouter",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp),
            )
        }
        when {
            loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            error != null -> Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Koun.colors.danger)
            else -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { if (duration > 0) position.toFloat() / duration else 0f },
                    modifier = Modifier.fillMaxWidth(),
                    drawStopIndicator = {},
                )
                Text(
                    "${formatDuration(position / 1000.0)} / ${formatDuration(duration / 1000.0)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The phone's recording, a copy downloaded before, or a new download. */
private suspend fun audioFile(id: String): File = withContext(Dispatchers.IO) {
    val app = KounApp.instance
    val local = app.library.store.audioFile(id)
    if (local.exists()) return@withContext local
    val cache = File(app.cacheDir, "audio")
    cache.listFiles()?.firstOrNull { it.nameWithoutExtension == id }?.let { return@withContext it }
    val client = app.settings.client ?: throw KounException.NotConfigured()
    client.downloadAudio(id, cache)
}

/** "1:05". */
fun formatDuration(seconds: Double): String {
    val total = Math.round(seconds).toInt()
    return "%d:%02d".format(total / 60, total % 60)
}
