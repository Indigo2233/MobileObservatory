package com.indigo.mobileobservatory.media

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.indigo.mobileobservatory.solar.SolarScanRepository
import com.indigo.mobileobservatory.util.FileLogger
import java.io.File

class MediaTrashCleanupWorker(
    context: Context,
    parameters: WorkerParameters
) : Worker(context, parameters) {
    override fun doWork(): Result {
        val recordings = applicationContext.getExternalFilesDir("recordings")
            ?: return Result.retry()
        val results = runCatching {
            listOf(".trash", SolarScanRepository.HISTORY_TRASH_NAME).map { name ->
                MediaTrash.purgeExpired(File(recordings, name), inUse = MediaUsageRegistry::isInUse)
            }
        }.getOrElse { error ->
            FileLogger.e(TAG, "Trash cleanup failed", error)
            return Result.retry()
        }
        FileLogger.i(
            TAG,
            "Trash cleanup purged=${results.sumOf { it.purged }} retained=${results.sumOf { it.retained }} " +
                "failed=${results.sumOf { it.failed }}"
        )
        return if (results.all { it.failed == 0 }) Result.success() else Result.retry()
    }

    companion object {
        private const val TAG = "MediaTrashCleanup"
    }
}
