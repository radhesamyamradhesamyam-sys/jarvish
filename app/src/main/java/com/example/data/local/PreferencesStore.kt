package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.jarvishDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvish_preferences",
)

enum class VoiceLanguage(val code: String, val localeTag: String) {
    ENGLISH("en", "en-IN"),
    HINDI("hi", "hi-IN");

    companion object {
        fun fromCode(code: String?): VoiceLanguage =
            entries.firstOrNull { it.code == code } ?: ENGLISH
    }
}

class PreferencesStore(private val context: Context) {
    private object Keys {
        val VOICE_LANGUAGE = stringPreferencesKey("voice_language")
    }

    val voiceLanguage: Flow<VoiceLanguage> = context.jarvishDataStore.data.map { prefs ->
        VoiceLanguage.fromCode(prefs[Keys.VOICE_LANGUAGE])
    }

    suspend fun setVoiceLanguage(language: VoiceLanguage) {
        context.jarvishDataStore.edit { prefs ->
            prefs[Keys.VOICE_LANGUAGE] = language.code
        }
    }
}
