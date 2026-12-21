package com.example.voice

/**
 * Emotional prosody & barge-in facade over the single shared [JarvishTextToSpeech] engine.
 * Keeps one audio/TTS session so Android audio focus, male neural voice selection, and
 * `MODE_IN_COMMUNICATION` echo cancellation never conflict across duplicate engines.
 */
class JarvishEmotionalVoice(
    private val ttsEngine: JarvishTextToSpeech,
    private val onSpeakingStateChanged: ((Boolean) -> Unit)? = null,
) {
    /**
     * Queues a sentence with emotion-tuned pitch & speech rate (`HAPPY`, `CARING`, `EXCITED`,
     * `SERIOUS`, `NEUTRAL`) for natural sentence-by-sentence streaming output.
     */
    fun speakWithEmotion(
        sentence: String,
        emotion: String,
        preferredLocaleTag: String = "hi-IN",
        queueAdd: Boolean = true,
        utteranceId: String = "tts_${java.util.UUID.randomUUID()}",
    ) {
        if (sentence.isBlank()) return
        onSpeakingStateChanged?.invoke(true)
        ttsEngine.speakWithEmotion(
            text = sentence,
            emotion = emotion,
            preferredLocaleTag = preferredLocaleTag,
            utteranceId = utteranceId,
            queueAdd = queueAdd,
        )
    }

    fun markStreamTurnComplete(utteranceId: String) {
        ttsEngine.enqueueCompletionMarker(utteranceId)
    }

    /**
     * Instant barge-in: halts any active or queued TTS immediately when the user speaks.
     */
    fun interruptImmediately() {
        ttsEngine.interruptImmediately()
        onSpeakingStateChanged?.invoke(false)
    }

    fun shutdown() {
        ttsEngine.shutdown()
    }
}
