package com.pixelbrew.koun.model

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.core.LocalCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.math.log10

class RecorderException(message: String) : Exception(message)

/**
 * Records one capture at a time, from a foreground service of type `microphone`, so it goes on with the
 * screen locked.
 *
 * The capture's metadata is written before the first sample and the audio goes to `<id>.aac`, which becomes
 * `<id>.m4a` once the recording stops, so a recording can always be found again: [recoverInterrupted] finishes
 * the ones the app's death left behind. Everything here runs on the main thread.
 */
object Recorder {
    const val MICROPHONE_DENIED = "Koun n'a pas accès au micro. Autorisez-le dans les réglages de l'app."
    private const val TAG = "Recorder"
    private const val NOTIFICATIONS_ASKED = "notifications.asked"

    private val app get() = KounApp.instance

    private val current = MutableStateFlow<LocalCapture?>(null)

    /** The capture being recorded. */
    val capture: StateFlow<LocalCapture?> = current.asStateFlow()

    private val stopped = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Each stop, with what to say: "Enregistré", or that it was too short. */
    val stops: SharedFlow<String> = stopped

    /** Why the last start failed, for the alert. */
    val error = MutableStateFlow<String?>(null)

    private var recorder: MediaRecorder? = null
    private var service: RecordingService? = null
    private var startedAt = 0L
    private var starting: CompletableDeferred<Unit>? = null
    private var pending: LocalCapture? = null

    val isRecording: Boolean get() = current.value != null

    /** Tap to start, tap to stop. */
    fun toggle(context: Context) {
        if (isRecording) {
            stop()
        } else if (starting == null) {
            app.scope.launch {
                try {
                    start(context)
                } catch (failure: RecorderException) {
                    error.value = failure.message
                }
            }
        }
    }

    /**
     * What to ask before recording: the microphone, and notifications the first time, without which the
     * recording's notification and its "Arrêter" stay hidden. Counts them as asked.
     */
    fun permissionsToAsk(context: Context): Array<String> {
        val prefs = context.getSharedPreferences("recorder", Context.MODE_PRIVATE)
        fun missing(permission: String) = context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
        val permissions = mutableListOf<String>()
        if (missing(Manifest.permission.RECORD_AUDIO)) permissions += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && missing(Manifest.permission.POST_NOTIFICATIONS) && !prefs.getBoolean(NOTIFICATIONS_ASKED, false)) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
            prefs.edit { putBoolean(NOTIFICATIONS_ASKED, true) }
        }
        return permissions.toTypedArray()
    }

    /** Starts recording and waits for the microphone: why it could not start, or null. */
    suspend fun begin(context: Context): String? = try {
        start(context)
        null
    } catch (failure: RecorderException) {
        failure.message
    }

    /** The input level, 0…1, since the last call. */
    fun level(): Float {
        val amplitude = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
        if (amplitude <= 0) return 0f
        val decibels = 20 * log10(amplitude / 32_767f)
        return ((decibels + 50) / 50).coerceIn(0f, 1f)
    }

    private suspend fun start(context: Context) {
        if (isRecording || starting != null) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw RecorderException(MICROPHONE_DENIED)
        }
        val capture = LocalCapture.start()
        withContext(Dispatchers.IO) { app.library.save(capture) }
        val ready = CompletableDeferred<Unit>()
        starting = ready
        pending = capture
        try {
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))
            withTimeout(5_000) { ready.await() }
        } catch (failure: Exception) {
            Log.e(TAG, "Recording failed to start", failure)
            recorder?.release()
            recorder = null
            current.value = null
            service?.finish()
            service = null
            app.library.delete(capture.id)
            throw when {
                failure is RecorderException -> failure
                Build.VERSION.SDK_INT >= 31 && failure is ForegroundServiceStartNotAllowedException ->
                    RecorderException("Ouvrez Koun pour enregistrer.")
                else -> RecorderException("L'enregistrement n'a pas pu démarrer : ${failure.message}")
            }
        } finally {
            starting = null
            pending = null
        }
    }

    /** The service is in the foreground: the microphone may start. */
    internal fun serviceStarted(service: RecordingService) {
        val capture = pending
        val ready = starting
        if (capture == null || ready == null) {
            service.finish()
            return
        }
        this.service = service
        try {
            recorder = newRecorder(service, capture)
            startedAt = SystemClock.elapsedRealtime()
            current.value = capture
            ready.complete(Unit)
        } catch (failure: Exception) {
            ready.completeExceptionally(RecorderException("Le micro n'a pas démarré : ${failure.message}"))
        }
    }

    internal fun serviceFailed(failure: Exception) {
        starting?.completeExceptionally(failure)
    }

    /** The system stopped the service: keep what was recorded. */
    internal fun serviceDestroyed(service: RecordingService) {
        if (this.service === service) stop()
    }

    /**
     * Stops, then remuxes and queues the upload. The audio is safe on disk as soon as the microphone stops,
     * before the remux, so the feedback comes immediately, even offline.
     */
    fun stop() {
        val capture = current.value ?: return
        val recorder = recorder ?: return
        this.recorder = null
        current.value = null
        val duration = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        // Throws when nothing was recorded yet.
        runCatching { recorder.stop() }
        recorder.release()
        service?.finish()
        service = null

        val tooShort = duration < 1
        stopped.tryEmit(if (tooShort) "Trop court, rien n'est gardé" else "Enregistré")
        app.scope.launch {
            if (tooShort) withContext(Dispatchers.IO) { app.library.delete(capture.id) } else finish(capture)
        }
    }

    /** Captures the app's death interrupted while recording or remuxing: their audio is on disk. */
    suspend fun recoverInterrupted() {
        val store = app.library.store
        for (capture in app.library.local.value) {
            if (capture.state != LocalCapture.State.Recording || capture.id == current.value?.id || capture.id == pending?.id) continue
            when {
                store.recordingFile(capture.id).exists() -> {
                    Log.i(TAG, "Recovering interrupted recording ${capture.id}")
                    finish(capture)
                }
                store.hasAudio(capture.id) -> {
                    app.library.update(capture.id) { it.copy(state = LocalCapture.State.Pending) }
                    Uploader.enqueue(app, capture.id)
                }
                else -> app.library.delete(capture.id)
            }
        }
    }

    private suspend fun finish(capture: LocalCapture) {
        val store = app.library.store
        val id = capture.id
        try {
            val duration = withContext(Dispatchers.IO) { AudioFiles.remux(store.recordingFile(id), store.audioFile(id)) }
            withContext(Dispatchers.IO) {
                app.library.update(id) { it.copy(state = LocalCapture.State.Pending, duration = duration) }
                store.recordingFile(id).delete()
            }
            Uploader.enqueue(app, id)
        } catch (_: AudioFiles.NoAudio) {
            withContext(Dispatchers.IO) { app.library.delete(id) }
        } catch (failure: Exception) {
            // Stays `Recording`: the next launch tries again, and the raw audio is kept.
            Log.e(TAG, "Remuxing $id failed", failure)
        }
    }

    private fun newRecorder(context: Context, capture: LocalCapture): MediaRecorder {
        val file = app.library.store.recordingFile(capture.id)
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(AudioFiles.SAMPLE_RATE)
            recorder.setAudioEncodingBitRate(AudioFiles.BIT_RATE)
            recorder.setMaxFileSize(AudioFiles.MAX_BYTES)
            recorder.setOutputFile(file)
            recorder.setOnErrorListener { failed, what, extra ->
                Log.e(TAG, "Recorder error $what/$extra")
                if (failed === this.recorder) stop()
            }
            recorder.setOnInfoListener { full, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED && full === this.recorder) stop()
            }
            // A call takes the microphone and the app only gets silence: keep what was recorded.
            recorder.registerAudioRecordingCallback(
                context.mainExecutor,
                object : AudioManager.AudioRecordingCallback() {
                    override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                        if (recorder === this@Recorder.recorder && recorder.activeRecordingConfiguration?.isClientSilenced == true) {
                            Log.i(TAG, "Microphone taken by another app, stopping")
                            stop()
                        }
                    }
                },
            )
            recorder.prepare()
            recorder.start()
            return recorder
        } catch (failure: Exception) {
            recorder.release()
            file.delete()
            throw failure
        }
    }
}
