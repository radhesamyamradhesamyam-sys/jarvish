package com.example

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat

/**
 * Centralized system permission & settings helper for 1Usha.
 * Provides checks and smooth fade-animated Settings deep-links for Microphone,
 * Floating Overlay, Accessibility Service, and Battery Optimization exemption.
 */
object UshaSystemPermissions {

    // 1. Check Microphone Permission
    @JvmStatic
    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    // 2. Check & Open Floating Overlay Permission (for floating orb outside app)
    @JvmStatic
    fun canDrawOverlays(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    @JvmStatic
    fun openOverlaySettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launchSafely(
                context = context,
                primary = intent,
                fallback = appDetailsIntent(context),
            )
        }
    }

    // 3. Check & Open Accessibility Service (app open, click, multi-touch)
    @JvmStatic
    fun isAccessibilityEnabled(context: Context, serviceClass: Class<*>): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
        )
        val expectedComponent = ComponentName(context.packageName, serviceClass.name)
        val expectedFullId = "${context.packageName}/${serviceClass.name}"
        val expectedShortId = expectedComponent.flattenToShortString()
        return enabledServices.any { info ->
            val id = info.id
            id == expectedFullId || id == expectedShortId
        }
    }

    @JvmStatic
    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launchSafely(
            context = context,
            primary = intent,
            fallback = appDetailsIntent(context),
        )
    }

    // 4. Check & Disable Battery Restriction (so background 1Usha stays alive)
    @JvmStatic
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm != null && pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    @JvmStatic
    fun openBatteryOptimizationSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val directIntent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val options = fadeTransitionOptions(context)
            val openedDirect = runCatching { context.startActivity(directIntent, options) }.isSuccess
            if (!openedDirect) {
                launchSafely(
                    context = context,
                    primary = listIntent,
                    fallback = appDetailsIntent(context),
                )
            }
        }
    }

    // 5. Check & Open Notification Listener Access (read WhatsApp/SMS & quick-reply)
    @JvmStatic
    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        val expectedComponent = ComponentName(
            context.packageName,
            com.example.services.JarvishNotificationService::class.java.name,
        )
        val fullName = expectedComponent.flattenToString()
        val shortName = expectedComponent.flattenToShortString()
        return enabledListeners.split(':').any { entry ->
            entry.equals(fullName, ignoreCase = true) ||
                entry.equals(shortName, ignoreCase = true) ||
                entry.startsWith("${context.packageName}/")
        }
    }

    @JvmStatic
    fun openNotificationListenerSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launchSafely(
            context = context,
            primary = intent,
            fallback = appDetailsIntent(context),
        )
    }

    @JvmStatic
    fun fadeTransitionOptions(context: Context): Bundle? = runCatching {
        ActivityOptions.makeCustomAnimation(
            context,
            android.R.anim.fade_in,
            android.R.anim.fade_out,
        ).toBundle()
    }.getOrNull()

    private fun appDetailsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun launchSafely(context: Context, primary: Intent, fallback: Intent) {
        val options = fadeTransitionOptions(context)
        runCatching {
            context.startActivity(primary, options)
        }.onFailure {
            runCatching { context.startActivity(fallback, options) }
        }
    }
}
