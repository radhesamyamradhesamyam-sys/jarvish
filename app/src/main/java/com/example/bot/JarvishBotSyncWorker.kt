package com.example.bot

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.JarvishApp

/**
 * Single periodic [WorkManager] worker backing Jarvish's autonomous Bot ID.
 * Runs every 15 minutes when the device has an active internet connection so
 * the bot continues collecting real web knowledge even when the app is closed.
 */
class JarvishBotSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? JarvishApp ?: return Result.success()
        if (!app.botIdManager.state.value.autoSyncEnabled) {
            return Result.success()
        }
        val report = app.botIdManager.syncNow(reason = "workmanager")
        return if (report.success) Result.success() else Result.retry()
    }
}
