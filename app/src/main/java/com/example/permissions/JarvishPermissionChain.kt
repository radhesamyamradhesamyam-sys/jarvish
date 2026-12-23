package com.example.permissions

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Android-compliant 1-Tap Permission Chain:
 * 1. Requests RECORD_AUDIO, CAMERA, and POST_NOTIFICATIONS together in one system dialog.
 * 2. On a single "Enable" tap, sequentially guides the user through missing special system roles:
 *    Overlay -> Unrestricted Battery -> Accessibility Service.
 * 3. Remembers visited steps so backing out never causes infinite permission loops or nagging banners.
 */
object JarvishPermissionChain {

    private const val PREFS_NAME = "jarvish_permission_chain_prefs"
    private const val KEY_INITIAL_RUNTIME_REQUESTED = "initial_runtime_requested"
    private const val KEY_CHAIN_ACTIVE = "chain_active"
    private const val KEY_VISITED_OVERLAY = "visited_overlay"
    private const val KEY_VISITED_BATTERY = "visited_battery"
    private const val KEY_VISITED_ACCESSIBILITY = "visited_accessibility"

    const val STEP_OVERLAY = "overlay"
    const val STEP_BATTERY = "battery"
    const val STEP_ACCESSIBILITY = "accessibility"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getRequiredRuntimePermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    fun getMissingRuntimePermissions(context: Context): Array<String> =
        getRequiredRuntimePermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

    fun hasAllRuntimePermissions(context: Context): Boolean =
        getMissingRuntimePermissions(context).isEmpty()

    fun hasOverlayPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }

    fun hasAccessibilityEnabled(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
        )
        return enabledServices.any {
            it.resolveInfo?.serviceInfo?.packageName == context.packageName
        }
    }

    fun hasUnrestrictedBattery(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        } else {
            true
        }

    fun areCoreRolesReady(context: Context): Boolean =
        hasAllRuntimePermissions(context) && hasOverlayPermission(context)

    fun hasRequestedInitialRuntime(context: Context): Boolean =
        prefs(context).getBoolean(KEY_INITIAL_RUNTIME_REQUESTED, false)

    fun markInitialRuntimeRequested(context: Context) {
        prefs(context).edit().putBoolean(KEY_INITIAL_RUNTIME_REQUESTED, true).apply()
    }

    fun isChainActive(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CHAIN_ACTIVE, false)

    fun clearChain(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_CHAIN_ACTIVE, false)
            .remove(KEY_VISITED_OVERLAY)
            .remove(KEY_VISITED_BATTERY)
            .remove(KEY_VISITED_ACCESSIBILITY)
            .apply()
    }

    /**
     * Starts a single sequential walk through any missing special system roles:
     * Overlay -> Unrestricted Battery -> Accessibility.
     */
    fun startSpecialRoleChain(activity: Activity): String? {
        prefs(activity).edit()
            .putBoolean(KEY_CHAIN_ACTIVE, true)
            .putBoolean(KEY_VISITED_OVERLAY, false)
            .putBoolean(KEY_VISITED_BATTERY, false)
            .putBoolean(KEY_VISITED_ACCESSIBILITY, false)
            .apply()
        return advanceSpecialRoleChain(activity)
    }

    /**
     * Called on ON_RESUME while the user is in the 1-tap setup chain.
     * Automatically advances to the next unvisited missing special role once,
     * and ends the chain cleanly once all missing roles have been offered or granted.
     */
    fun advanceChainOnResume(activity: Activity): String? {
        if (!isChainActive(activity)) return null
        return advanceSpecialRoleChain(activity)
    }

    private fun advanceSpecialRoleChain(activity: Activity): String? {
        val p = prefs(activity)

        // Step A: Display Over Other Apps (Floating Cloud Orb)
        if (!hasOverlayPermission(activity)) {
            if (!p.getBoolean(KEY_VISITED_OVERLAY, false)) {
                p.edit().putBoolean(KEY_VISITED_OVERLAY, true).apply()
                openOverlaySettings(activity)
                return STEP_OVERLAY
            }
            // User backed out of Overlay without granting; stop chain cleanly to avoid nagging loop
            clearChain(activity)
            return null
        }

        // Step B: Unrestricted Background Battery (single system prompt)
        if (!hasUnrestrictedBattery(activity)) {
            if (!p.getBoolean(KEY_VISITED_BATTERY, false)) {
                p.edit().putBoolean(KEY_VISITED_BATTERY, true).apply()
                openBatteryOptimizationSettings(activity)
                return STEP_BATTERY
            }
        }

        // Step C: Accessibility Service (Screen Read & Auto-Touch)
        if (!hasAccessibilityEnabled(activity)) {
            if (!p.getBoolean(KEY_VISITED_ACCESSIBILITY, false)) {
                p.edit().putBoolean(KEY_VISITED_ACCESSIBILITY, true).apply()
                openAccessibilitySettings(activity)
                return STEP_ACCESSIBILITY
            }
        }

        // All roles either granted or already presented once in this pass
        clearChain(activity)
        return null
    }

    /**
     * Direct helper to open the very next missing role (runtime popup first, then special roles).
     */
    fun requestNextMissingRole(activity: Activity, requestCode: Int = 5001) {
        val missingRuntime = getMissingRuntimePermissions(activity)
        if (missingRuntime.isNotEmpty()) {
            markInitialRuntimeRequested(activity)
            ActivityCompat.requestPermissions(activity, missingRuntime, requestCode)
            return
        }
        startSpecialRoleChain(activity)
    }

    private fun openOverlaySettings(activity: Activity) {
        val targeted = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${activity.packageName}"),
        )
        runCatching { activity.startActivity(targeted) }
            .onFailure {
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
            }
    }

    private fun openBatteryOptimizationSettings(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val targeted = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${activity.packageName}"),
        )
        runCatching { activity.startActivity(targeted) }
            .onFailure {
                runCatching { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
    }

    private fun openAccessibilitySettings(activity: Activity) {
        runCatching { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }
}
