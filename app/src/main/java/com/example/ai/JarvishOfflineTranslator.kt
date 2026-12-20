package com.example.ai

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class TranslationResult(
    val success: Boolean,
    val sourceLangLabel: String,
    val targetLangLabel: String,
    val originalText: String,
    val translatedText: String,
    val errorMessage: String? = null,
)

/**
 * On-device Hindi <-> English translator backed by Google ML Kit Translation (17.0.3).
 * Uses already-downloaded offline language packs instantly without internet;
 * if a language model isn't cached yet, attempts a one-time download with a safe timeout.
 */
object JarvishOfflineTranslator {

    private const val TAG = "JarvishTranslator"
    private const val MODEL_DOWNLOAD_TIMEOUT_MS = 12_000L
    private const val TRANSLATE_TIMEOUT_MS = 8_000L

    fun containsDevanagari(text: String): Boolean =
        text.any { it in '\u0900'..'\u097F' }

    fun resolveLanguagePair(
        text: String,
        targetOverride: String? = null,
    ): Pair<String, String> {
        val hasHindi = containsDevanagari(text)
        return when (targetOverride?.lowercase()) {
            "hi", "hindi" -> {
                if (hasHindi) TranslateLanguage.HINDI to TranslateLanguage.ENGLISH
                else TranslateLanguage.ENGLISH to TranslateLanguage.HINDI
            }
            "en", "english" -> {
                if (hasHindi) TranslateLanguage.HINDI to TranslateLanguage.ENGLISH
                else TranslateLanguage.ENGLISH to TranslateLanguage.HINDI
            }
            else -> {
                if (hasHindi) TranslateLanguage.HINDI to TranslateLanguage.ENGLISH
                else TranslateLanguage.ENGLISH to TranslateLanguage.HINDI
            }
        }
    }

    suspend fun translateAuto(
        rawText: String,
        targetOverride: String? = null,
    ): TranslationResult = withContext(Dispatchers.Default) {
        val clean = rawText.trim()
        if (clean.isEmpty()) {
            return@withContext TranslationResult(
                success = false,
                sourceLangLabel = "EN",
                targetLangLabel = "HI",
                originalText = "",
                translatedText = "",
                errorMessage = "Sir, translate karne ke liye koi text nahi mila.",
            )
        }
        val (sourceLang, targetLang) = resolveLanguagePair(clean, targetOverride)
        translate(clean, sourceLang, targetLang)
    }

    suspend fun translate(
        rawText: String,
        sourceLang: String = TranslateLanguage.ENGLISH,
        targetLang: String = TranslateLanguage.HINDI,
    ): TranslationResult = withContext(Dispatchers.Default) {
        val srcLabel = labelFor(sourceLang)
        val dstLabel = labelFor(targetLang)
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLang)
            .setTargetLanguage(targetLang)
            .build()
        val translator = Translation.getClient(options)

        try {
            val modelManager = RemoteModelManager.getInstance()
            val srcReady = isModelReady(modelManager, sourceLang)
            val dstReady = isModelReady(modelManager, targetLang)

            if (!srcReady || !dstReady) {
                val conditions = DownloadConditions.Builder().build()
                val downloaded = withTimeoutOrNull(MODEL_DOWNLOAD_TIMEOUT_MS) {
                    translator.downloadModelIfNeeded(conditions).awaitUnitSafe()
                } == true
                if (!downloaded) {
                    return@withContext TranslationResult(
                        success = false,
                        sourceLangLabel = srcLabel,
                        targetLangLabel = dstLabel,
                        originalText = rawText,
                        translatedText = "",
                        errorMessage = "Offline Hindi-English language pack abhi downloaded nahi hai. Ek baar internet on karke dubara scan karein, Sir.",
                    )
                }
            }

            val translated = withTimeoutOrNull(TRANSLATE_TIMEOUT_MS) {
                translator.translate(rawText).awaitSafe()
            }?.trim()

            if (!translated.isNullOrBlank()) {
                TranslationResult(
                    success = true,
                    sourceLangLabel = srcLabel,
                    targetLangLabel = dstLabel,
                    originalText = rawText,
                    translatedText = translated,
                )
            } else {
                TranslationResult(
                    success = false,
                    sourceLangLabel = srcLabel,
                    targetLangLabel = dstLabel,
                    originalText = rawText,
                    translatedText = "",
                    errorMessage = "Sir, is text ka offline translation abhi complete nahi ho paya.",
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ML Kit translation failed", t)
            TranslationResult(
                success = false,
                sourceLangLabel = srcLabel,
                targetLangLabel = dstLabel,
                originalText = rawText,
                translatedText = "",
                errorMessage = "Sir, translation engine error aaya.",
            )
        } finally {
            runCatching { translator.close() }
        }
    }

    private suspend fun isModelReady(
        modelManager: RemoteModelManager,
        langCode: String,
    ): Boolean {
        val model = TranslateRemoteModel.Builder(langCode).build()
        return modelManager.isModelDownloaded(model).awaitSafe() == true
    }

    private fun labelFor(code: String): String = when (code) {
        TranslateLanguage.HINDI -> "Hindi"
        TranslateLanguage.ENGLISH -> "English"
        else -> code.uppercase()
    }

    private suspend fun <T> Task<T>.awaitSafe(): T? = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { if (cont.isActive) cont.resume(it) }
        addOnFailureListener {
            Log.w(TAG, "ML Kit task error", it)
            if (cont.isActive) cont.resume(null)
        }
        addOnCanceledListener { if (cont.isActive) cont.resume(null) }
    }

    private suspend fun Task<Void>.awaitUnitSafe(): Boolean = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { if (cont.isActive) cont.resume(true) }
        addOnFailureListener {
            Log.w(TAG, "ML Kit model download error", it)
            if (cont.isActive) cont.resume(false)
        }
        addOnCanceledListener { if (cont.isActive) cont.resume(false) }
    }
}
