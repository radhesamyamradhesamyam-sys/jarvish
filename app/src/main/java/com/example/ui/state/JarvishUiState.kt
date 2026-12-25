package com.example.ui.state

import com.example.LearnedSkill
import com.example.automation.JarvishMacro
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.VoiceLanguage
import com.example.util.ClipboardSnippet
import com.example.util.DevicePermissionStatus

enum class LiveVoiceState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
}

enum class AttachmentType(val storageKey: String) {
    PHOTO("photo"),
    CAMERA("camera"),
    OCR_TRANSLATE("ocr_translate"),
    FILE("file"),
    CANVAS("canvas"),
    SCREEN("screen"),
}

data class PendingAttachment(
    val type: AttachmentType,
    val label: String,
    val uri: String? = null,
    val previewText: String? = null,
)

enum class CanvasViewMode {
    SPLIT,
    CODE,
    CANVAS,
}

enum class ActiveModalSheet {
    NONE,
    ATTACHMENTS,
    LIVE_ATTACHMENTS,
    DEVICE_CONTROL,
}

enum class ActiveScreenOverlay {
    NONE,
    LIVE_MODE,
    CODE_CANVAS,
    SETTINGS,
}

data class MissionProjectItem(
    val id: String,
    val name: String,
    val subtitle: String,
    val statusBadge: String,
    val progressPercent: Int,
    val isRunning: Boolean,
    val isCompleted: Boolean,
    val isFailed: Boolean,
    val repoUrl: String? = null,
    val buildUrl: String? = null,
    val updatedAt: Long = 0L,
    val dayLabel: String? = null,
    val deliverables: List<com.example.brain.DailyDeliverable> = emptyList(),
)

data class JarvishUiState(
    val conversations: List<ConversationEntity> = emptyList(),
    val activeConversationId: Long? = null,
    val activeMessages: List<MessageEntity> = emptyList(),
    val searchQuery: String = "",
    val inputText: String = "",
    val pendingAttachment: PendingAttachment? = null,
    val isVoiceListening: Boolean = false,
    val voiceLanguage: VoiceLanguage = VoiceLanguage.ENGLISH,
    val activeSheet: ActiveModalSheet = ActiveModalSheet.NONE,
    val activeOverlay: ActiveScreenOverlay = ActiveScreenOverlay.NONE,
    val liveVoiceState: LiveVoiceState = LiveVoiceState.IDLE,
    val liveMicLevel: Float = 0f,
    val liveMuted: Boolean = false,
    val liveSpeakerOn: Boolean = true,
    val liveScreenShareActive: Boolean = false,
    val liveTranscript: String = "",
    val canvasContent: String = DEFAULT_CANVAS_TEMPLATE,
    val canvasViewMode: CanvasViewMode = CanvasViewMode.SPLIT,
    val permissions: DevicePermissionStatus = DevicePermissionStatus(),
    val speakingMessageId: Long? = null,
    val isProcessingReply: Boolean = false,
    val autoListenLoop: Boolean = true,
    val voicePitch: Float = 0.78f,
    val voiceSpeed: Float = 0.98f,
    val speakInTextMode: Boolean = false,
    val serverUrl: String = "",
    val serverToken: String = "",
    val isTestingServer: Boolean = false,
    val serverStatusMessage: String? = null,
    val serverStatusOk: Boolean = false,
    val windowsPcUrl: String = "",
    val isTestingPcLink: Boolean = false,
    val pcLinkStatusMessage: String? = null,
    val pcLinkStatusOk: Boolean = false,
    val appFactoryUrl: String = "",
    val factoryLastJobId: String? = null,
    val factoryStatusMessage: String? = null,
    val factoryStatusOk: Boolean = false,
    val isCheckingFactory: Boolean = false,
    val isPollingFactory: Boolean = false,
    val currentEmotion: String = "NEUTRAL",
    val isAiReady: Boolean = false,
    val learnedSkills: List<LearnedSkill> = emptyList(),
    val macros: List<JarvishMacro> = emptyList(),
    val isHudDarkMode: Boolean = false,
    val handsFreeWakeEnabled: Boolean = true,
    val clipboardSnippet: ClipboardSnippet? = null,
    val statusBannerMessage: String? = null,
    val missionActiveTitle: String? = null,
    val missionActiveStage: String = "Idle",
    val missionActiveProgress: Int = 0,
    val missionActiveFailed: Boolean = false,
    val missionProjects: List<MissionProjectItem> = emptyList(),
    val cloudServerEndpoint: String? = null,
    val isMissionBusy: Boolean = false,
    val operatingMode: com.example.services.JarvishServiceBridge.JarvishOperatingMode =
        com.example.services.JarvishServiceBridge.JarvishOperatingMode.TALK,
    val autoPilotSpeed: Int = 2,
    val autoPilotState: com.example.services.JarvishServiceBridge.AutoPilotState =
        com.example.services.JarvishServiceBridge.AutoPilotState(),
) {
    val filteredConversations: List<ConversationEntity>
        get() = if (searchQuery.isBlank()) {
            conversations
        } else {
            val q = searchQuery.trim().lowercase()
            conversations.filter { it.title.lowercase().contains(q) }
        }
}

const val DEFAULT_CANVAS_TEMPLATE = """// Jarvish Canvas — Kotlin Example
data class AssistantStatus(
    val mode: String = "Standby",
    val language: String = "en-IN",
    val screenShare: Boolean = false
)

fun formatGreeting(name: String): String {
    return "What’s next, ${'$'}name?"
}"""
