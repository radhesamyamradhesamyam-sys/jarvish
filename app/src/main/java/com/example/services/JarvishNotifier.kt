package com.example.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.voice.JarvishTextToSpeech
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dismissible high-importance task completion notifier and one-shot audio alert helper.
 * Posts a notification ONLY when a requested task finishes (never an idle persistent bar)
 * and plays `R.raw.jarvish_ready` (or speaks the message) once.
 */
object JarvishNotifier {

    private const val TAG = "JarvishNotifier"
    const val CHANNEL_TASK_COMPLETE = "jarvish_task_complete_channel"
    const val IDLE_CORE_NOTIFICATION_ID = 3000
    const val DEFAULT_TITLE = "Jarvish"
    const val DEFAULT_BODY = "Sir, aapka kaam complete ho gaya hai."

    private val notificationIdSeq = AtomicInteger(4100)

    @Volatile
    private var alertPlayer: MediaPlayer? = null

    @Volatile
    private var alertTts: JarvishTextToSpeech? = null

    @JvmStatic
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val appContext = context.applicationContext
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_TASK_COMPLETE) != null) return
            val channel = NotificationChannel(
                CHANNEL_TASK_COMPLETE,
                appContext.getString(R.string.notif_channel_task_complete),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = appContext.getString(R.string.notif_channel_task_complete_desc)
                enableVibration(true)
                enableLights(true)
                setShowBadge(true)
            }
            nm.createNotificationChannel(channel)
        }
    }

    /**
     * Cancels any stale idle foreground-service notification left behind from an older session.
     */
    @JvmStatic
    fun cancelIdleServiceNotifications(context: Context) {
        runCatching {
            val nm = context.applicationContext
                .getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(IDLE_CORE_NOTIFICATION_ID)
        }
    }

    /**
     * Posts a dismissible `IMPORTANCE_HIGH` notification when a requested task completes
     * and plays `R.raw.jarvish_ready` (or speaks [spokenMessage]) once.
     */
    @JvmStatic
    @JvmOverloads
    fun notifyTaskComplete(
        context: Context,
        title: String = DEFAULT_TITLE,
        body: String = DEFAULT_BODY,
        playReadySound: Boolean = true,
        spokenMessage: String? = null,
    ) {
        val appContext = context.applicationContext
        ensureChannel(appContext)

        if (canPostNotifications(appContext)) {
            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                appContext,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = NotificationCompat.Builder(appContext, CHANNEL_TASK_COMPLETE)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title.ifBlank { DEFAULT_TITLE })
                .setContentText(body.ifBlank { DEFAULT_BODY })
                .setStyle(NotificationCompat.BigTextStyle().bigText(body.ifBlank { DEFAULT_BODY }))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setOngoing(false)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)
                .build()

            runCatching {
                NotificationManagerCompat.from(appContext)
                    .notify(notificationIdSeq.getAndIncrement(), notification)
            }.onFailure { err ->
                Log.w(TAG, "Unable to post task completion notification", err)
            }
        }

        when {
            !spokenMessage.isNullOrBlank() -> speakAlertOnce(appContext, spokenMessage)
            playReadySound -> playReadyChimeOnce(appContext)
        }
    }

    private fun canPostNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @JvmStatic
    fun playReadyChimeOnce(context: Context) {
        val appContext = context.applicationContext
        releaseAlertPlayer()
        runCatching {
            val player = MediaPlayer()
            alertPlayer = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            appContext.resources.openRawResourceFd(R.raw.jarvish_ready).use { afd ->
                player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            }
            player.setOnCompletionListener { mp -> releaseSpecificPlayer(mp) }
            player.setOnErrorListener { mp, _, _ ->
                releaseSpecificPlayer(mp)
                true
            }
            player.setOnPreparedListener { mp ->
                runCatching { mp.start() }.onFailure { releaseSpecificPlayer(mp) }
            }
            player.prepareAsync()
        }.onFailure { err ->
            Log.w(TAG, "Failed playing jarvish_ready alert", err)
            releaseAlertPlayer()
        }
    }

    private fun speakAlertOnce(context: Context, message: String) {
        val engine = alertTts ?: JarvishTextToSpeech(context.applicationContext).also {
            alertTts = it
        }
        engine.setSpeakerEnabled(true)
        engine.speak(message, preferredLocaleTag = "hi-IN", utteranceId = "task_done_${System.currentTimeMillis()}")
    }

    private fun releaseAlertPlayer() {
        val current = alertPlayer ?: return
        releaseSpecificPlayer(current)
    }

    private fun releaseSpecificPlayer(player: MediaPlayer) {
        runCatching { player.setOnPreparedListener(null) }
        runCatching { player.setOnCompletionListener(null) }
        runCatching { player.setOnErrorListener(null) }
        runCatching { if (player.isPlaying) player.stop() }
        runCatching { player.reset() }
        runCatching { player.release() }
        if (alertPlayer === player) {
            alertPlayer = null
        }
    }
}
