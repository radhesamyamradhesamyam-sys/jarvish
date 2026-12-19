package com.example.background

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.UshaSettingsManager
import com.example.ai.UshaRemoteServerClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Parallel background task runner for Jarvish.
 * - Provides a shared 4-thread `ExecutorService` (and matching CoroutineDispatcher) for all
 *   network lookups, app searches, and external Accessibility actions so the UI and voice loop
 *   never freeze or lag.
 * - Wraps `WorkManager` for reliable scheduled or long-running background server tasks.
 */
object JarvishTaskExecutor {

    private const val THREAD_POOL_SIZE = 4
    private const val WORK_UNIQUE_PREFIX = "jarvish_task_"

    private val threadCounter = AtomicInteger(1)

    @JvmField
    val executor: ExecutorService = Executors.newFixedThreadPool(THREAD_POOL_SIZE) { runnable ->
        Thread(runnable, "JarvishWorker-${threadCounter.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }

    @JvmField
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun runAsync(task: Runnable) {
        executor.execute(task)
    }

    @JvmStatic
    fun <T> submit(task: Callable<T>): Future<T> = executor.submit(task)

    @JvmStatic
    fun runOnMain(task: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
        } else {
            mainHandler.post(task)
        }
    }

    /**
     * Schedules a reliable one-time WorkManager task (for deferred companion-server jobs
     * or long-running background operations that survive app minimization).
     */
    @JvmStatic
    @JvmOverloads
    fun scheduleServerTask(
        context: Context,
        taskType: String,
        payload: String,
        uniqueKey: String = taskType,
        requireNetwork: Boolean = true,
        delaySeconds: Long = 0L,
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (requireNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
            .build()

        val inputData: Data = workDataOf(
            JarvishBackgroundWorker.KEY_TASK_TYPE to taskType,
            JarvishBackgroundWorker.KEY_PAYLOAD to payload,
        )

        val requestBuilder = OneTimeWorkRequestBuilder<JarvishBackgroundWorker>()
            .setConstraints(constraints)
            .setInputData(inputData)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(WORK_UNIQUE_PREFIX + taskType)

        if (delaySeconds > 0L) {
            requestBuilder.setInitialDelay(delaySeconds, TimeUnit.SECONDS)
        }

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_UNIQUE_PREFIX + uniqueKey,
            ExistingWorkPolicy.REPLACE,
            requestBuilder.build(),
        )
    }

    @JvmStatic
    fun cancelTask(context: Context, uniqueKey: String) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(WORK_UNIQUE_PREFIX + uniqueKey)
    }
}

/**
 * WorkManager worker for reliable background execution of Jarvish companion server jobs.
 */
class JarvishBackgroundWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskType = inputData.getString(KEY_TASK_TYPE).orEmpty().trim()
        val payload = inputData.getString(KEY_PAYLOAD).orEmpty()
        if (taskType.isEmpty()) return Result.failure()

        val settings = UshaSettingsManager(applicationContext)
        val serverUrl = settings.getServerUrl()
        val serverToken = settings.getServerToken()
        if (serverUrl.isBlank()) {
            return Result.failure(workDataOf(KEY_RESULT_REPLY to "Companion Server URL not configured."))
        }

        val client = UshaRemoteServerClient()
        val response = client.sendTask(
            serverUrl = serverUrl,
            token = serverToken,
            taskType = taskType,
            payload = payload,
        )

        return if (!response.isError) {
            Result.success(
                workDataOf(
                    KEY_RESULT_STATUS to response.status,
                    KEY_RESULT_REPLY to response.reply,
                ),
            )
        } else if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Result.retry()
        } else {
            Result.failure(
                workDataOf(
                    KEY_RESULT_STATUS to response.status,
                    KEY_RESULT_REPLY to response.reply,
                ),
            )
        }
    }

    companion object {
        const val KEY_TASK_TYPE = "task_type"
        const val KEY_PAYLOAD = "payload"
        const val KEY_RESULT_STATUS = "result_status"
        const val KEY_RESULT_REPLY = "result_reply"
        private const val MAX_RETRY_ATTEMPTS = 2
    }
}
