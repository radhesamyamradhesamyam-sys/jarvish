package com.example.voice

import android.util.Log
import com.example.core.JarvishGeminiBrain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real-time Gemini Live / ChatGPT Plus style voice coordinator:
 * - Instant barge-in: cancels any active AI stream and interrupts TTS immediately.
 * - Supports both standalone streaming via [processUserVoiceInput] and incremental turn
 *   streaming via [beginStreamTurn] / [onStreamChunk] / [finishStreamTurn] (used alongside
 *   device-command routing in `JarvishHybridBrain`).
 * - Extracts each completed sentence on `.`, `?`, `!`, `।`, `\n` and queues it directly into
 *   [JarvishEmotionalVoice.speakWithEmotion] so Jarvish begins speaking before generation finishes.
 * - Tags intermediate sentences with `stream_part_` so the continuous mic loop waits until the
 *   final utterance completes before reopening the microphone.
 */
class JarvishLiveCoordinator(
    private val scope: CoroutineScope,
    private val brain: JarvishGeminiBrain,
    private val voice: JarvishEmotionalVoice,
    private val onUiTextUpdate: (text: String, emotion: String) -> Unit,
    private val onStreamFinished: ((finalText: String, emotion: String) -> Unit)? = null,
    private val onError: ((Throwable) -> Unit)? = null,
) {
    private var currentJob: Job? = null
    private var activeLocaleTag: String = "hi-IN"
    private var spokenLength: Int = 0
    private var spokeAnyChunk: Boolean = false
    private val partCounter = AtomicInteger(0)

    fun isStreaming(): Boolean = currentJob?.isActive == true

    fun hasSpokenChunks(): Boolean = spokeAnyChunk

    fun beginStreamTurn(preferredLocaleTag: String) {
        activeLocaleTag = preferredLocaleTag
        spokenLength = 0
        spokeAnyChunk = false
        partCounter.set(0)
    }

    /**
     * Feeds a cumulative streamed chunk from `JarvishHybridBrain` / `JarvishGeminiBrain`.
     * Immediately queues any newly completed sentence into emotional TTS.
     */
    fun onStreamChunk(fullText: String, emotion: String) {
        onUiTextUpdate(fullText, emotion)
        if (fullText.length <= spokenLength) return

        var remaining = fullText.substring(spokenLength)
        while (true) {
            val sentenceEnd = remaining.indexOfAny(SENTENCE_DELIMITERS)
            if (sentenceEnd == -1) break
            val sentenceToSpeak = remaining.substring(0, sentenceEnd + 1).trim()
            if (sentenceToSpeak.isNotEmpty()) {
                val partId = "${STREAM_PART_PREFIX}${partCounter.incrementAndGet()}"
                voice.speakWithEmotion(
                    sentence = sentenceToSpeak,
                    emotion = emotion,
                    preferredLocaleTag = activeLocaleTag,
                    queueAdd = true,
                    utteranceId = partId,
                )
                spokeAnyChunk = true
            }
            spokenLength += sentenceEnd + 1
            remaining = if (spokenLength < fullText.length) {
                fullText.substring(spokenLength)
            } else {
                ""
            }
        }
    }

    /**
     * Flushes any trailing unspoken phrase when a streamed reply finishes, attaching
     * [finalUtteranceId] so the voice loop resumes listening only after the last word is spoken.
     */
    fun finishStreamTurn(
        finalText: String,
        emotion: String,
        finalUtteranceId: String,
    ) {
        val tail = if (finalText.length > spokenLength) {
            finalText.substring(spokenLength).trim()
        } else {
            ""
        }
        if (tail.isNotEmpty()) {
            voice.speakWithEmotion(
                sentence = tail,
                emotion = emotion,
                preferredLocaleTag = activeLocaleTag,
                queueAdd = true,
                utteranceId = finalUtteranceId,
            )
            spokeAnyChunk = true
        } else if (spokeAnyChunk) {
            voice.markStreamTurnComplete(finalUtteranceId)
        }
        spokenLength = finalText.length
        onStreamFinished?.invoke(finalText, emotion)
    }

    /**
     * Standalone real-time streaming turn directly against [JarvishGeminiBrain.askJarvishStream].
     */
    fun processUserVoiceInput(
        userText: String,
        isVoiceMode: Boolean = true,
        preferHindi: Boolean = true,
        preferredLocaleTag: String = "hi-IN",
    ) {
        cancel()
        beginStreamTurn(preferredLocaleTag)

        currentJob = scope.launch {
            var latestText = ""
            var latestEmotion = "NEUTRAL"

            try {
                brain.askJarvishStream(
                    userQuery = userText,
                    isVoiceMode = isVoiceMode,
                    preferHindi = preferHindi,
                ).collect { chunk ->
                    latestText = chunk.cleanText
                    latestEmotion = chunk.emotion
                    onStreamChunk(latestText, latestEmotion)
                }

                finishStreamTurn(
                    finalText = latestText,
                    emotion = latestEmotion,
                    finalUtteranceId = "live_${System.currentTimeMillis()}",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Live streaming voice turn failed", e)
                onError?.invoke(e)
            }
        }
    }

    /**
     * Stops any in-flight stream and halts active/queued speech immediately (barge-in).
     */
    fun cancel() {
        currentJob?.cancel()
        currentJob = null
        spokenLength = 0
        spokeAnyChunk = false
        voice.interruptImmediately()
    }

    companion object {
        private const val TAG = "JarvishLiveCoordinator"
        const val STREAM_PART_PREFIX = "stream_part_"
        private val SENTENCE_DELIMITERS = charArrayOf('.', '?', '!', '।', '\n')
    }
}
