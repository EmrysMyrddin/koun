package com.pixelbrew.koun.model

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.core.CaptureUpload
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.LocalCapture
import com.pixelbrew.koun.core.UploadOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends pending captures with WorkManager, so uploads go on after the app is closed and wait for the network
 * when there is none.
 *
 * Every pending capture has one unique work, named after it; [sync] restores them. The server is idempotent on
 * the capture id, so an upload repeated after the app was killed is harmless.
 */
object Uploader {
    private const val TAG = "upload"
    private const val ID_TAG = "capture:"

    private fun name(id: String) = "upload-$id"

    fun enqueue(context: Context, id: String, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.ID to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG)
            .addTag(ID_TAG + id)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(id), policy, request)
    }

    /**
     * Makes sure every pending capture has its upload. With [now], those waiting out a back-off start again
     * at once, e.g. after the server or the key changed.
     */
    suspend fun sync(context: Context, now: Boolean = false) = withContext(Dispatchers.IO) {
        val manager = WorkManager.getInstance(context)
        for (capture in KounApp.instance.library.local.value) {
            if (capture.state != LocalCapture.State.Pending) continue
            val running = manager.getWorkInfosForUniqueWork(name(capture.id)).get().any { it.state == WorkInfo.State.RUNNING }
            enqueue(context, capture.id, if (now && !running) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
        }
    }

    /** Sends a rejected capture again, e.g. after the server was fixed. */
    suspend fun resend(context: Context, id: String) {
        withContext(Dispatchers.IO) {
            KounApp.instance.library.update(id) { it.copy(state = LocalCapture.State.Pending, attempts = 0, lastError = null) }
        }
        enqueue(context, id, ExistingWorkPolicy.REPLACE)
    }

    /** Captures whose bytes are going out right now ("Envoi…"). */
    fun sending(context: Context): Flow<Set<String>> =
        WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG).map { works ->
            works.filter { it.state == WorkInfo.State.RUNNING }
                .mapNotNull { work -> work.tags.firstOrNull { it.startsWith(ID_TAG) }?.removePrefix(ID_TAG) }
                .toSet()
        }
}

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(ID) ?: return@withContext Result.failure()
        val app = KounApp.instance
        val library = app.library
        // Already confirmed by an earlier upload, or deleted.
        val capture = library.store.get(id)?.takeIf { it.state == LocalCapture.State.Pending } ?: return@withContext Result.success()
        val audio = library.store.audioFile(id)
        if (!audio.exists()) {
            library.update(id) { it.copy(state = LocalCapture.State.Rejected, lastError = "Le fichier audio est introuvable.") }
            return@withContext Result.failure()
        }
        // Not set up yet: the setup starts the uploads again.
        val client = app.settings.client ?: return@withContext Result.retry()

        val outcome = try {
            client.http.newCall(CaptureUpload.request(capture, audio, client.config)).execute().use { response ->
                UploadOutcome.classify(response.code, response.body.string())
            }
        } catch (error: IOException) {
            UploadOutcome.Retry(KounException.network(error).message.orEmpty())
        }

        fun change(update: (LocalCapture) -> LocalCapture) =
            library.update(id) { if (it.state == LocalCapture.State.Pending) update(it) else it }

        when (outcome) {
            UploadOutcome.Confirmed -> {
                change { it.copy(state = LocalCapture.State.Confirmed, confirmedAt = System.currentTimeMillis(), lastError = null) }
                Result.success()
            }
            is UploadOutcome.Retry -> {
                change { it.copy(attempts = it.attempts + 1, lastError = outcome.message) }
                Result.retry()
            }
            is UploadOutcome.Rejected -> {
                change { it.copy(state = LocalCapture.State.Rejected, lastError = outcome.message) }
                Result.failure()
            }
        }
    }

    companion object {
        const val ID = "id"
    }
}
