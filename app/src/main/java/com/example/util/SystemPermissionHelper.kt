package com.example.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.UshaSystemPermissions
import com.example.services.JarvishAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DevicePermissionStatus(
    val microphoneGranted: Boolean = false,
    val cameraGranted: Boolean = false,
    val overlayGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val notificationAccessEnabled: Boolean = false,
)

object SystemPermissionHelper {

    suspend fun checkAllAsync(context: Context): DevicePermissionStatus =
        withContext(Dispatchers.IO) {
            checkAll(context.applicationContext)
        }

    fun checkAll(context: Context): DevicePermissionStatus {
        val mic = UshaSystemPermissions.hasMicPermission(context)

        val cam = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED

        val overlay = UshaSystemPermissions.canDrawOverlays(context)

        val accessibility = JarvishAccessibilityService.isConnected ||
            UshaSystemPermissions.isAccessibilityEnabled(context, JarvishAccessibilityService::class.java) ||
            isAccessibilityServiceEnabledInSecureSettings(context)

        val batteryIgnored = UshaSystemPermissions.isIgnoringBatteryOptimizations(context)

        val notifAccess = UshaSystemPermissions.isNotificationListenerEnabled(context)

        return DevicePermissionStatus(
            microphoneGranted = mic,
            cameraGranted = cam,
            overlayGranted = overlay,
            accessibilityEnabled = accessibility,
            batteryOptimizationIgnored = batteryIgnored,
            notificationAccessEnabled = notifAccess,
        )
    }

    private fun isAccessibilityServiceEnabledInSecureSettings(context: Context): Boolean {
        val enabled = Settings.Secure.getInt(
            context.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0,
        )
        if (enabled != 1) return false
        val settingValue = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(settingValue)
        while (splitter.hasNext()) {
            val componentName = splitter.next()
            if (componentName.startsWith(context.packageName + "/")) {
                return true
            }
        }
        return false
    }

    fun openAccessibilitySettings(context: Context) =
        UshaSystemPermissions.openAccessibilitySettings(context)

    fun openOverlaySettings(context: Context) =
        UshaSystemPermissions.openOverlaySettings(context)

    fun openBatteryOptimizationSettings(context: Context) =
        UshaSystemPermissions.openBatteryOptimizationSettings(context)

    fun openNotificationListenerSettings(context: Context) =
        UshaSystemPermissions.openNotificationListenerSettings(context)

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val options = UshaSystemPermissions.fadeTransitionOptions(context)
        runCatching { context.startActivity(intent, options) }
    }

    fun createCameraCaptureUri(context: Context): Uri {
        val capturesDir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val imageFile = File(capturesDir, "JARVISH_$timestamp.jpg")
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            imageFile,
        )
    }

    fun resolveDisplayName(context: Context, uri: Uri, fallback: String): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
    }
}
