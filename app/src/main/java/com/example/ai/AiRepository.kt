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
        val text = "Sir, is baare mein mujhe exact jaankari nahi mili, kya aap thoda aur detail mein bata sakte hain?"
        return AiResponse(text = text, isPlaceholder = false)
    }
}
