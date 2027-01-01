package uk.co.corpv3.receipts

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** Uploads every receipt not yet in Drive. Waits for signal automatically and retries. */
class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = Store(applicationContext)
        if (!store.driveConfigured) return@withContext Result.success()
        val client = DriveClient(store.driveUrl, store.driveKey)
        var failed = false
        for (rel in store.pendingTrash()) {
            try {
                val parts = rel.split('/')
                client.trash(parts.dropLast(1), parts.last())
                store.trashDone(rel)
            } catch (e: Exception) {
                failed = true
            }
        }
        for (f in store.pending()) {
            try {
                val folders = store.relPath(f).split('/').dropLast(1)   // [Scan, 2026-01]
                val remoteName = client.upload(folders, f.name, f, overwrite = f.name.endsWith(".json"))
                var local = f
                if (remoteName != f.name) {
                    // Keep the same name as Drive so reports never double count.
                    val renamed = File(f.parentFile, remoteName)
                    if (!renamed.exists() && f.renameTo(renamed)) local = renamed
                }
                store.markUploaded(local, true)
            } catch (e: Exception) {
                failed = true
            }
        }
        try { store.refreshRemote(client) } catch (_: Exception) { }
        if (failed) Result.retry() else Result.success()
    }

    companion object {
        fun kick(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("upload", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}
