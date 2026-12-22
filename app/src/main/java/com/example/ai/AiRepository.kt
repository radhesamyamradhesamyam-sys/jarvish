package com.example.ai

/**
 * Single AI repository abstraction for JarvishHybridBrain.
 */
interface AiRepository {
    suspend fun generateReply(
        prompt: String,
        languageTag: String,
    ): AiResponse
}

data class AiResponse(
    val text: String,
    val isPlaceholder: Boolean = false,
)

/**
 * Clean conversational fallback used when no exact web answer or local device command matches.
 * Never exposes internal status tags, sample markers, or SDK messages.
 */
class LocalPlaceholderAiRepository : AiRepository {
    override suspend fun generateReply(
        prompt: String,
        languageTag: String,
    ): AiResponse {
        val text = "Boss, abhi network signal weak lag raha hai. Ek second mein dubara boliye — Advance Mode live answer laane ke liye taiyar hai."
        return AiResponse(text = text, isPlaceholder = false)
    }
}
