package com.example.data.repository

import com.example.data.local.ConversationEntity
import com.example.data.local.JarvishDao
import com.example.data.local.MessageEntity
import com.example.data.local.PreferencesStore
import com.example.data.local.VoiceLanguage
import kotlinx.coroutines.flow.Flow

class JarvishRepository(
    private val dao: JarvishDao,
    private val preferencesStore: PreferencesStore,
) {
    val conversations: Flow<List<ConversationEntity>> = dao.observeConversations()
    val voiceLanguage: Flow<VoiceLanguage> = preferencesStore.voiceLanguage

    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
        dao.observeMessages(conversationId)

    suspend fun createConversation(title: String): Long {
        val now = System.currentTimeMillis()
        val safeTitle = title.trim().ifEmpty { "New conversation" }.take(56)
        return dao.insertConversation(
            ConversationEntity(
                title = safeTitle,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    suspend fun saveUserMessage(
        conversationId: Long?,
        content: String,
        attachmentUri: String? = null,
        attachmentLabel: String? = null,
        attachmentType: String? = null,
        defaultTitle: String = "New conversation",
    ): Long {
        val now = System.currentTimeMillis()
        val derivedTitle = when {
            content.isNotBlank() -> content.trim().lineSequence().first().take(48)
            !attachmentLabel.isNullOrBlank() -> attachmentLabel.take(48)
            else -> defaultTitle
        }

        val targetConversationId = if (conversationId == null) {
            dao.insertConversation(
                ConversationEntity(
                    title = derivedTitle,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } else {
            dao.touchConversation(conversationId, now)
            conversationId
        }

        dao.insertMessage(
            MessageEntity(
                conversationId = targetConversationId,
                role = "user",
                content = content.trim(),
                attachmentUri = attachmentUri,
                attachmentLabel = attachmentLabel,
                attachmentType = attachmentType,
                timestamp = now,
            ),
        )
        return targetConversationId
    }

    suspend fun saveAssistantMessage(
        conversationId: Long,
        content: String,
        isPlaceholderAi: Boolean = false,
        isVoiceReply: Boolean = false,
    ): Long {
        val now = System.currentTimeMillis()
        dao.touchConversation(conversationId, now)
        val tag = when {
            isPlaceholderAi && isVoiceReply -> "voice_placeholder_ai"
            isPlaceholderAi -> "placeholder_ai"
            isVoiceReply -> "voice_device"
            else -> "device"
        }
        return dao.insertMessage(
            MessageEntity(
                conversationId = conversationId,
                role = "assistant",
                content = content.trim(),
                attachmentType = tag,
                timestamp = now,
            ),
        )
    }

    suspend fun deleteConversation(id: Long) {
        dao.deleteConversation(id)
    }

    suspend fun clearAllConversations() {
        dao.clearAllConversations()
    }

    suspend fun setVoiceLanguage(language: VoiceLanguage) =
        preferencesStore.setVoiceLanguage(language)
}
