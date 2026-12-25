package com.example.services

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Compliant MediaProjection Foreground Service using VirtualDisplay + ImageReader
 * to capture real screen frames on demand (compressed JPEG) with a persistent
 * "Stop Sharing" notification action.
 */
class JarvishScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var captureWidth = 720
    private var captureHeight = 1280
    private var captureDensity = DisplayMetrics.DENSITY_HIGH
    private val readerLock = Any()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopCaptureAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureAndSelf()
                return START_NOT_STICKY
            }
            ACTION_CAPTURE_NOW -> {
                captureLatestFrameJpeg()
                return START_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = getResultDataParcelable(intent)
                if (resultCode != Activity.RESULT_OK || data == null) {
                    Log.e(TAG, "Invalid MediaProjection result data")
                    stopCaptureAndSelf()
                    return START_NOT_STICKY
                }
                // Show floating cloud circle immediately before MediaProjection finishes initializing
                com.example.floating.JarvishInstantOrbService.start(
                    context = this,
                    mode = "LISTENING",
                    screenSharing = true,
                    amplitude = 0.34f,
                )
                val fgsOk = startForegroundCompliant()
                if (!fgsOk) {
                    stopCaptureAndSelf()
                    return START_NOT_STICKY
                }
                startProjection(resultCode, data)
            }
            else -> {
                if (mediaProjection == null) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getResultDataParcelable(intent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        runCatching {
            val oldW = captureWidth
            val oldH = captureHeight
            computeScaledScreenSize()
            if ((captureWidth != oldW || captureHeight != oldH) && virtualDisplay != null) {
                rebuildReaderAndResizeVirtualDisplay()
            }
            Log.i(TAG, "Display configuration updated (${captureWidth}x${captureHeight})")
        }.onFailure { err ->
            Log.w(TAG, "Unable to update capture dimensions on rotation", err)
        }
    }

    private fun startForegroundCompliant(): Boolean {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return runCatching {
                startForeground(NOTIFICATION_ID, notification)
                true
            }.onFailure { Log.e(TAG, "Unable to enter foreground", it) }.getOrDefault(false)
        }
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
            val combinedOk = runCatching {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
                true
            }.onFailure { err ->
                Log.w(TAG, "Combined mediaProjection|microphone FGS rejected; falling back to mediaProjection only", err)
            }.getOrDefault(false)
            if (combinedOk) return true
        }

        // Critical fallback: never kill Screen Share if Android blocks the microphone FGS flag during transition.
        return try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to enter foreground for screen share", t)
            false
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        try {
            stopProjectionOnly()
            computeScaledScreenSize()

            val thread = HandlerThread("JarvishScreenCaptureThread").apply { start() }
            captureThread = thread
            captureHandler = Handler(thread.looper)

            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = projectionManager.getMediaProjection(resultCode, data)
            if (projection == null) {
                Log.e(TAG, "getMediaProjection returned null")
                stopCaptureAndSelf()
                return
            }

            mediaProjection = projection
            projection.registerCallback(projectionCallback, captureHandler)

            val reader = createConfiguredImageReader()
            synchronized(readerLock) {
                imageReader = reader
            }

            virtualDisplay = projection.createVirtualDisplay(
                "JarvishScreenCapture",
                captureWidth,
                captureHeight,
                captureDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                captureHandler,
            )

            activeInstance = this
            // Clear any stale bytes from a previous sharing session before publishing fresh frames
            JarvishServiceBridge.setScreenSharing(false)
            JarvishServiceBridge.setScreenSharing(true)
            com.example.floating.JarvishInstantOrbService.start(
                context = this,
                mode = "LISTENING",
                screenSharing = true,
                amplitude = 0.34f,
            )
            Log.i(TAG, "Screen capture started (${captureWidth}x${captureHeight})")
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start MediaProjection capture", t)
            stopCaptureAndSelf()
        }
    }

    private fun createConfiguredImageReader(): ImageReader {
        val reader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2,
        )
        reader.setOnImageAvailableListener({ ir ->
            val now = System.currentTimeMillis()
            val lastTs = JarvishServiceBridge.lastFrameTimestamp.value
            if (lastTs == 0L || now - lastTs >= MIN_FRAME_INTERVAL_MS) {
                extractJpegFromReader(ir, JPEG_QUALITY)?.let { bytes ->
                    JarvishServiceBridge.publishFrame(bytes)
                }
            } else {
                // Drain buffer quickly so VirtualDisplay stays fresh without blocking
                synchronized(readerLock) {
                    runCatching { ir.acquireLatestImage()?.close() }
                }
            }
        }, captureHandler)
        return reader
    }

    private fun rebuildReaderAndResizeVirtualDisplay() {
        val vd = virtualDisplay ?: return
        val newReader = createConfiguredImageReader()
        val oldReader: ImageReader?
        synchronized(readerLock) {
            oldReader = imageReader
            imageReader = newReader
        }
        runCatching {
            vd.setSurface(newReader.surface)
            vd.resize(captureWidth, captureHeight, captureDensity)
        }.onFailure { err ->
            Log.w(TAG, "VirtualDisplay resize failed", err)
        }
        synchronized(readerLock) {
            runCatching { oldReader?.setOnImageAvailableListener(null, null) }
            runCatching { oldReader?.close() }
        }
    }

    private fun computeScaledScreenSize() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val (rawW, rawH, dpi) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), resources.displayMetrics.densityDpi)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        }

        val scale = if (rawW > MAX_CAPTURE_WIDTH) {
            MAX_CAPTURE_WIDTH.toFloat() / rawW.toFloat()
        } else {
            1f
        }
        captureWidth = ((rawW * scale).roundToInt()).coerceAtLeast(360)
        captureHeight = ((rawH * scale).roundToInt()).coerceAtLeast(640)
        // Ensure even dimensions for hardware encoders / virtual display stability
        if (captureWidth % 2 != 0) captureWidth -= 1
        if (captureHeight % 2 != 0) captureHeight -= 1
        // Scale DPI proportionally so the entire display fits cleanly with zero cropping
        captureDensity = (dpi * scale).roundToInt().coerceAtLeast(120)
    }

    fun captureLatestFrameJpeg(quality: Int = JPEG_QUALITY, waitMs: Long = 0L): ByteArray? {
        val reader = synchronized(readerLock) { imageReader }
            ?: return JarvishServiceBridge.latestFrameJpeg.value
        val fresh = extractJpegFromReader(reader, quality)
        if (fresh != null) {
            JarvishServiceBridge.publishFrame(fresh)
            return fresh
        }
        val cached = JarvishServiceBridge.latestFrameJpeg.value
        if (cached != null || waitMs <= 0L || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            return cached
        }

        // Brief non-blocking wait when called immediately after Screen Share starts or rotates
        val deadline = System.currentTimeMillis() + waitMs.coerceAtMost(800L)
        while (System.currentTimeMillis() < deadline) {
            JarvishServiceBridge.latestFrameJpeg.value?.let { return it }
            val retryReader = synchronized(readerLock) { imageReader } ?: break
            extractJpegFromReader(retryReader, quality)?.let { bytes ->
                JarvishServiceBridge.publishFrame(bytes)
                return bytes
            }
            runCatching { Thread.sleep(45L) }
        }
        return JarvishServiceBridge.latestFrameJpeg.value
    }

    private fun extractJpegFromReader(reader: ImageReader, quality: Int): ByteArray? {
        val image = synchronized(readerLock) {
            runCatching { reader.acquireLatestImage() }.getOrNull()
        } ?: return null
        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            buffer.rewind()
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || image.width <= 0 || image.height <= 0) return null
            val rowPadding = (rowStride - pixelStride * image.width).coerceAtLeast(0)

            val paddedWidth = image.width + rowPadding / pixelStride
            val paddedBitmap = Bitmap.createBitmap(
                paddedWidth,
                image.height,
                Bitmap.Config.ARGB_8888,
            )
            paddedBitmap.copyPixelsFromBuffer(buffer)

            val cropped = if (rowPadding > 0) {
                Bitmap.createBitmap(paddedBitmap, 0, 0, image.width, image.height).also {
                    paddedBitmap.recycle()
                }
            } else {
                paddedBitmap
            }

            try {
                val output = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(45, 95), output)
                output.toByteArray()
            } finally {
                if (!cropped.isRecycled) cropped.recycle()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed converting screen frame to JPEG", t)
            null
        } finally {
            runCatching { image.close() }
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, JarvishScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_screen_share_title))
            .setContentText(getString(R.string.notif_screen_share_text))
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                0,
                getString(R.string.notif_action_stop_sharing),
                stopPendingIntent,
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_screen_share),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun stopProjectionOnly() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        synchronized(readerLock) {
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { imageReader?.close() }
            imageReader = null
        }

        mediaProjection?.let { proj ->
            runCatching { proj.unregisterCallback(projectionCallback) }
            runCatching { proj.stop() }
        }
        mediaProjection = null

        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }

    private fun stopCaptureAndSelf() {
        stopProjectionOnly()
        activeInstance = null
        JarvishServiceBridge.setScreenSharing(false)
        JarvishServiceBridge.onStopScreenShareRequested?.invoke()
        runCatching { JarvishFloatingOverlayService.stop(this) }
        runCatching { com.example.floating.JarvishInstantOrbService.stop(this) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopProjectionOnly()
        activeInstance = null
        JarvishServiceBridge.setScreenSharing(false)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvishScreenCapture"
        private const val CHANNEL_ID = "jarvish_screen_share_channel"
        private const val NOTIFICATION_ID = 3001
        private const val MAX_CAPTURE_WIDTH = 960
        private const val JPEG_QUALITY = 76
        private const val MIN_FRAME_INTERVAL_MS = 850L

        const val ACTION_START = "com.example.action.SCREEN_CAPTURE_START"
        const val ACTION_STOP = "com.example.action.SCREEN_CAPTURE_STOP"
        const val ACTION_CAPTURE_NOW = "com.example.action.SCREEN_CAPTURE_NOW"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        @Volatile
        private var activeInstance: JarvishScreenCaptureService? = null

        fun captureFrameNow(quality: Int = JPEG_QUALITY, waitMs: Long = 0L): ByteArray? =
            activeInstance?.captureLatestFrameJpeg(quality, waitMs) ?: JarvishServiceBridge.latestFrameJpeg.value

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, JarvishScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, JarvishScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
