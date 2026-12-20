package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.min

/**
 * Offline on-device photo and camera vision analyzer using Google ML Kit
 * (no API key or internet required).
 *
 * 1. Decodes the image safely from URI with EXIF rotation and memory-safe downsampling.
 * 2. Computes Laplacian sharpness variance & mean brightness to detect blurry/dark captures.
 * 3. Runs ML Kit Image Labeling and Latin Text Recognition to describe visible objects & text
 *    naturally in Hindi/Hinglish.
 */
class JarvishVisionAnalyzer(context: Context) {

    private val appContext = context.applicationContext

    suspend fun analyzePhoto(uriString: String, userQuestion: String = ""): String =
        withContext(Dispatchers.Default) {
            val uri = runCatching { Uri.parse(uriString) }.getOrNull()
                ?: return@withContext UNREADABLE_PHOTO_REPLY

            val bitmap = decodeScaledBitmap(uri, maxDimension = 1024)
                ?: return@withContext UNREADABLE_PHOTO_REPLY

            try {
                val quality = measureQuality(bitmap)
                if (quality.isBlurryOrDark) {
                    return@withContext BLURRY_OR_DARK_REPLY
                }

                val image = InputImage.fromBitmap(bitmap, 0)
                val labels = detectLabels(image)
                val detectedText = detectText(image)

                buildNaturalReply(
                    labels = labels,
                    detectedText = detectedText,
                    userQuestion = userQuestion,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Offline vision analysis failed", t)
                UNREADABLE_PHOTO_REPLY
            } finally {
                runCatching { bitmap.recycle() }
            }
        }

    private suspend fun detectLabels(image: InputImage): List<String> {
        val labeler = ImageLabeling.getClient(
            ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.55f)
                .build(),
        )
        return try {
            val result = labeler.process(image).awaitSafe() ?: emptyList()
            result
                .sortedByDescending { it.confidence }
                .mapNotNull { it.text?.trim()?.takeIf(String::isNotEmpty) }
                .distinct()
                .take(5)
        } finally {
            runCatching { labeler.close() }
        }
    }

    suspend fun scanAndTranslate(
        uriString: String,
        targetLangOverride: String? = null,
    ): String = withContext(Dispatchers.Default) {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
            ?: return@withContext UNREADABLE_PHOTO_REPLY

        val bitmap = decodeScaledBitmap(uri, maxDimension = 1280)
            ?: return@withContext UNREADABLE_PHOTO_REPLY

        try {
            val quality = measureQuality(bitmap)
            if (quality.isBlurryOrDark) {
                return@withContext BLURRY_OR_DARK_REPLY
            }

            val image = InputImage.fromBitmap(bitmap, 0)
            val extracted = detectText(image, maxChars = 600)
            if (extracted.length < 2) {
                return@withContext "Sir, is photo mein koi saaf text nahi mila. Thoda paas aur clear photo click karein."
            }

            val translated = JarvishOfflineTranslator.translateAuto(
                rawText = extracted,
                targetOverride = targetLangOverride,
            )
            if (translated.success) {
                "OCR Text (${translated.sourceLangLabel}):\n\"$extracted\"\n\nTranslation (${translated.targetLangLabel}):\n${translated.translatedText}"
            } else {
                "OCR Text:\n\"$extracted\"\n\n${translated.errorMessage.orEmpty()}"
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Offline OCR translation failed", t)
            UNREADABLE_PHOTO_REPLY
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    private suspend fun detectText(image: InputImage, maxChars: Int = 220): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val result = recognizer.process(image).awaitSafe()
            result?.text
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.take(maxChars)
                .orEmpty()
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private suspend fun buildNaturalReply(
        labels: List<String>,
        detectedText: String,
        userQuestion: String,
    ): String {
        val hasObjects = labels.isNotEmpty()
        val hasText = detectedText.length >= 2

        if (!hasObjects && !hasText) {
            return BLURRY_OR_DARK_REPLY
        }

        val lowerQ = userQuestion.lowercase()
        val askingTranslate = lowerQ.contains("translate") ||
            lowerQ.contains("anuvad") ||
            lowerQ.contains("meaning") ||
            lowerQ.contains("hindi mein") ||
            lowerQ.contains("english mein") ||
            lowerQ.contains("ocr") ||
            lowerQ.contains("अनुवाद")
        val askingText = askingTranslate ||
            lowerQ.contains("read") ||
            lowerQ.contains("text") ||
            lowerQ.contains("likha") ||
            lowerQ.contains("padh") ||
            lowerQ.contains("पढ़")

        if (askingTranslate && hasText) {
            val target = when {
                lowerQ.contains("english") -> "en"
                lowerQ.contains("hindi") -> "hi"
                else -> null
            }
            val result = JarvishOfflineTranslator.translateAuto(detectedText, target)
            if (result.success) {
                return "OCR Text (${result.sourceLangLabel}): \"$detectedText\"\n\nTranslation (${result.targetLangLabel}): ${result.translatedText}"
            }
            return "OCR Text: \"$detectedText\"\n\n${result.errorMessage.orEmpty()}"
        }

        return buildString {
            if (askingText && hasText) {
                append("Sir, is photo mein ye likha hai: \"$detectedText\".")
                if (hasObjects) {
                    append(" Saath hi ${labels.joinToString(", ")} dikh raha hai.")
                }
            } else {
                if (hasObjects) {
                    append("Sir, is photo mein mujhe ${labels.joinToString(", ")} dikh raha hai.")
                } else {
                    append("Sir, maine photo scan kar li hai.")
                }
                if (hasText) {
                    append(" Aur is par likha hai: \"$detectedText\".")
                }
            }
        }
    }

    private data class ImageQuality(
        val brightness: Double,
        val sharpnessVariance: Double,
    ) {
        val isBlurryOrDark: Boolean
            get() = brightness < DARK_BRIGHTNESS_THRESHOLD || sharpnessVariance < BLUR_VARIANCE_THRESHOLD
    }

    private fun measureQuality(bitmap: Bitmap): ImageQuality {
        val targetW = min(bitmap.width, 160).coerceAtLeast(16)
        val targetH = min(bitmap.height, 160).coerceAtLeast(16)
        val sample = if (bitmap.width != targetW || bitmap.height != targetH) {
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }

        try {
            val w = sample.width
            val h = sample.height
            val pixels = IntArray(w * h)
            sample.getPixels(pixels, 0, w, 0, 0, w, h)

            val gray = DoubleArray(w * h)
            var sumBrightness = 0.0
            for (i in pixels.indices) {
                val p = pixels[i]
                val lum = 0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)
                gray[i] = lum
                sumBrightness += lum
            }
            val avgBrightness = sumBrightness / pixels.size

            // Discrete Laplacian variance for blur/focus estimation
            var lapSum = 0.0
            var lapSqSum = 0.0
            var count = 0
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    val lap = gray[idx - 1] + gray[idx + 1] + gray[idx - w] + gray[idx + w] - 4.0 * gray[idx]
                    lapSum += lap
                    lapSqSum += lap * lap
                    count++
                }
            }
            val meanLap = if (count > 0) lapSum / count else 0.0
            val variance = if (count > 0) (lapSqSum / count) - (meanLap * meanLap) else 0.0

            return ImageQuality(
                brightness = avgBrightness,
                sharpnessVariance = variance.coerceAtLeast(0.0),
            )
        } finally {
            if (sample !== bitmap) {
                runCatching { sample.recycle() }
            }
        }
    }

    private fun decodeScaledBitmap(uri: Uri, maxDimension: Int): Bitmap? {
        return runCatching {
            val resolver = appContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > maxDimension * 2 ||
                (bounds.outHeight / sampleSize) > maxDimension * 2
            ) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: return null

            val rotation = readExifRotation(uri)
            if (rotation == 0) {
                decoded
            } else {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                if (rotated !== decoded) decoded.recycle()
                rotated
            }
        }.getOrNull()
    }

    private fun readExifRotation(uri: Uri): Int {
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        }.getOrDefault(0)
    }

    private suspend fun <T> Task<T>.awaitSafe(): T? = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { value ->
            if (cont.isActive) cont.resume(value)
        }
        addOnFailureListener { err ->
            Log.w(TAG, "ML Kit task failed", err)
            if (cont.isActive) cont.resume(null)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resume(null)
        }
    }

    companion object {
        private const val TAG = "JarvishVision"
        private const val DARK_BRIGHTNESS_THRESHOLD = 32.0
        private const val BLUR_VARIANCE_THRESHOLD = 45.0

        const val BLURRY_OR_DARK_REPLY =
            "Sir, ye photo thodi blur/dhundhli hai, saaf dikh nahi rahi—kya aap ek aur clear photo le sakte hain?"
        const val UNREADABLE_PHOTO_REPLY =
            "Sir, ye photo read nahi ho payi—kya aap ek aur clear photo bhej sakte hain?"
    }
}
