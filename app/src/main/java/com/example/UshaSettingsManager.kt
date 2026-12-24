package com.example

import android.content.Context
import android.content.SharedPreferences

/**
 * SharedPreferences manager for JARVISH voice behavior and deep-voice tuning.
 * Stores settings under "1usha_pro_settings" with keys matching the requested contract.
 */
class UshaSettingsManager(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    init {
        if (!prefs.getBoolean(KEY_VOICE_TUNED_V2, false)) {
            prefs.edit()
                .putFloat(KEY_VOICE_PITCH, DEFAULT_PITCH)
                .putFloat(KEY_VOICE_SPEED, DEFAULT_SPEED)
                .putBoolean(KEY_VOICE_TUNED_V2, true)
                .apply()
        }
    }

    // 1. Language Setting (Hindi / English)
    fun setVoiceLanguage(langCode: String) {
        val normalized = if (langCode.startsWith("en")) "en-IN" else "hi-IN"
        prefs.edit().putString(KEY_LANGUAGE, normalized).apply()
    }

    fun getVoiceLanguage(): String =
        prefs.getString(KEY_LANGUAGE, DEFAULT_LANGUAGE) ?: DEFAULT_LANGUAGE

    // 2. Continuous Hands-Free Mic Loop
    fun setAutoListenLoop(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_LISTEN, enabled).apply()
    }

    fun isAutoListenLoopEnabled(): Boolean =
        prefs.getBoolean(KEY_AUTO_LISTEN, DEFAULT_AUTO_LISTEN)

    // 3. Voice Pitch & Speed (JARVIS Deep Voice Tuning)
    fun setVoicePitch(pitch: Float) {
        prefs.edit().putFloat(KEY_VOICE_PITCH, pitch.coerceIn(MIN_PITCH, MAX_PITCH)).apply()
    }

    fun getVoicePitch(): Float =
        prefs.getFloat(KEY_VOICE_PITCH, DEFAULT_PITCH).coerceIn(MIN_PITCH, MAX_PITCH)

    fun setVoiceSpeed(speed: Float) {
        prefs.edit().putFloat(KEY_VOICE_SPEED, speed.coerceIn(MIN_SPEED, MAX_SPEED)).apply()
    }

    fun getVoiceSpeed(): Float =
        prefs.getFloat(KEY_VOICE_SPEED, DEFAULT_SPEED).coerceIn(MIN_SPEED, MAX_SPEED)

    // 4. Auto-Speak in Text Chat mode on/off
    fun setSpeakInTextMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SPEAK_IN_TEXT_MODE, enabled).apply()
    }

    fun isSpeakInTextModeEnabled(): Boolean =
        prefs.getBoolean(KEY_SPEAK_IN_TEXT_MODE, DEFAULT_SPEAK_IN_TEXT_MODE)

    // 5. Optional Companion Server (URL + Token)
    fun setServerUrl(url: String) {
        prefs.edit().putString(KEY_SERVER_URL, url.trim()).apply()
    }

    fun getServerUrl(): String =
        prefs.getString(KEY_SERVER_URL, "") ?: ""

    fun setServerToken(token: String) {
        prefs.edit().putString(KEY_SERVER_TOKEN, token.trim()).apply()
    }

    fun getServerToken(): String =
        prefs.getString(KEY_SERVER_TOKEN, "") ?: ""

    // 5b. Direct Windows PC Wi-Fi Link (e.g. 192.168.1.10:9090 or HTTPS tunnel)
    fun setWindowsPcUrl(url: String) {
        prefs.edit().putString(KEY_WINDOWS_PC_URL, url.trim()).apply()
    }

    fun getWindowsPcUrl(): String =
        prefs.getString(KEY_WINDOWS_PC_URL, "") ?: ""

    // 5c. Optional dedicated Autonomous App-Factory URL (falls back to Companion Server URL if blank)
    fun setFactoryUrl(url: String) {
        prefs.edit().putString(KEY_FACTORY_URL, url.trim()).apply()
    }

    fun getFactoryUrl(): String =
        prefs.getString(KEY_FACTORY_URL, "") ?: ""

    // 6. Dual-Theme Futuristic Glass Mode (Clean Pearl White vs Stark Obsidian HUD)
    fun setHudDarkMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HUD_DARK_MODE, enabled).apply()
    }

    fun isHudDarkModeEnabled(): Boolean =
        prefs.getBoolean(KEY_HUD_DARK_MODE, DEFAULT_HUD_DARK_MODE)

    // 7. Hands-Free Voice Wake Detector (AudioRecord RMS spike monitor)
    fun setHandsFreeWakeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HANDS_FREE_WAKE, enabled).apply()
    }

    fun isHandsFreeWakeEnabled(): Boolean =
        prefs.getBoolean(KEY_HANDS_FREE_WAKE, DEFAULT_HANDS_FREE_WAKE)

    // 8. Advance Mode (full-capacity cloud AI + live search grounding)
    fun setAdvanceModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADVANCE_MODE, enabled).apply()
    }

    fun isAdvanceModeEnabled(): Boolean =
        prefs.getBoolean(KEY_ADVANCE_MODE, DEFAULT_ADVANCE_MODE)

    companion object {
        private const val PREF_NAME = "1usha_pro_settings"
        private const val KEY_LANGUAGE = "voice_language"          // "hi-IN" or "en-IN"
        private const val KEY_AUTO_LISTEN = "auto_listen_loop"     // true/false
        private const val KEY_VOICE_PITCH = "voice_pitch"          // 0.7f - 1.3f
        private const val KEY_VOICE_SPEED = "voice_speed"          // 0.8f - 1.5f
        private const val KEY_SPEAK_IN_TEXT_MODE = "speak_text_mode" // false by default
        private const val KEY_SERVER_URL = "companion_server_url"
        private const val KEY_SERVER_TOKEN = "companion_server_token"
        private const val KEY_WINDOWS_PC_URL = "windows_pc_url"
        private const val KEY_FACTORY_URL = "app_factory_url"
        private const val KEY_HUD_DARK_MODE = "hud_dark_mode"
        private const val KEY_HANDS_FREE_WAKE = "hands_free_wake"
        private const val KEY_ADVANCE_MODE = "advance_mode_enabled"
        private const val KEY_VOICE_TUNED_V2 = "voice_tuned_v2_done"

        const val DEFAULT_LANGUAGE = "hi-IN"
        const val DEFAULT_AUTO_LISTEN = true
        const val DEFAULT_PITCH = 0.80f
        const val DEFAULT_SPEED = 1.03f
        const val DEFAULT_SPEAK_IN_TEXT_MODE = false
        const val DEFAULT_HUD_DARK_MODE = false
        const val DEFAULT_HANDS_FREE_WAKE = true
        const val DEFAULT_ADVANCE_MODE = true

        const val MIN_PITCH = 0.7f
        const val MAX_PITCH = 1.3f
        const val MIN_SPEED = 0.8f
        const val MAX_SPEED = 1.5f
    }
}
