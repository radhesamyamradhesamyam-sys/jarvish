package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.UshaLearningAndServer
import com.example.UshaSettingsManager
import com.example.ai.HybridBrainResult
import com.example.ai.JarvishHybridBrain
import com.example.ai.UshaRemoteServerClient
import com.example.automation.JarvishAppAndBuildHelper
import com.example.automation.JarvishAppFactoryClient
import com.example.automation.JarvishMacro
import com.example.automation.JarvishMacroEngine
import com.example.automation.JarvishProjectAndDeviceHub
import com.example.data.local.VoiceLanguage
import com.example.data.repository.JarvishRepository
import com.example.services.JarvishNotifier
import com.example.services.JarvishServiceBridge
import com.example.ui.state.ActiveModalSheet
import com.example.ui.state.ActiveScreenOverlay
import com.example.ui.state.AttachmentType
import com.example.ui.state.CanvasViewMode
import com.example.ui.state.JarvishUiState
import com.example.ui.state.LiveVoiceState
import com.example.ui.state.MissionProjectItem
import com.example.ui.state.PendingAttachment
import android.content.Context
import com.example.ai.JarvishSmartBrain
import com.example.ai.ResponseMode
import com.example.util.ClipboardSnippet
import com.example.util.DevicePermissionStatus
import com.example.util.JarvishClipboardHelper
import com.example.util.SystemPermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dual-mode ChatViewModel:
 * 1. Silent Text-to-Text mode: runs JarvishHybridBrain and logs the reply without auto-speaking.
 * 2. Continuous Voice-to-Speech mode: logs spoken user queries and voice replies into Room history,
 *    delegating TTS & soundboard playback to JarvishVoiceLoopController.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val repository: JarvishRepository,
    private val hybridBrain: JarvishHybridBrain,
    private val settingsManager: UshaSettingsManager,
    private val remoteServerClient: UshaRemoteServerClient = UshaRemoteServerClient(),
    private val learningAndServer: UshaLearningAndServer? = null,
    private val appAndBuildHelper: JarvishAppAndBuildHelper? = null,
    private val macroEngine: JarvishMacroEngine? = null,
    private val smartBrain: JarvishSmartBrain? = null,
    private val appFactoryClient: JarvishAppFactoryClient? = null,
    private val projectHub: JarvishProjectAndDeviceHub? = null,
    initialIsAiReady: Boolean = false,
) : ViewModel() {

    private var factoryPollJob: Job? = null

    private val _uiState = MutableStateFlow(
        JarvishUiState(
            voiceLanguage = if (settingsManager.getVoiceLanguage().startsWith("hi")) {
                VoiceLanguage.HINDI
            } else {
                VoiceLanguage.ENGLISH
            },
            autoListenLoop = true,
            voicePitch = settingsManager.getVoicePitch(),
            voiceSpeed = settingsManager.getVoiceSpeed(),
            speakInTextMode = true,
            serverUrl = settingsManager.getServerUrl(),
            serverToken = settingsManager.getServerToken(),
            windowsPcUrl = settingsManager.getWindowsPcUrl(),
            appFactoryUrl = settingsManager.getFactoryUrl(),
            factoryLastJobId = appFactoryClient?.getLastJobId(),
            isAiReady = initialIsAiReady,
            learnedSkills = learningAndServer?.getAllSkills().orEmpty(),
            macros = macroEngine?.getAllMacros().orEmpty(),
            isHudDarkMode = settingsManager.isHudDarkModeEnabled(),
            handsFreeWakeEnabled = true,
            cloudServerEndpoint = resolveCloudEndpoint(appFactoryClient, settingsManager),
        ),
    )
    val uiState: StateFlow<JarvishUiState> = _uiState.asStateFlow()

    private val activeConversationIdFlow = MutableStateFlow<Long?>(null)

    private val activeMessagesFlow = activeConversationIdFlow.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else repository.observeMessages(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // Autonomous mode: keep core hands-free voice loop, wake monitor & auto-speak active in background
        settingsManager.setAutoListenLoop(true)
        settingsManager.setHandsFreeWakeEnabled(true)
        settingsManager.setSpeakInTextMode(true)
        refreshMissionMonitor()
        viewModelScope.launch {
            repository.conversations.collect { list ->
                _uiState.update { state ->
                    val stillExists = state.activeConversationId == null ||
                        list.any { it.id == state.activeConversationId }
                    if (!stillExists) {
                        activeConversationIdFlow.value = null
                    }
                    state.copy(
                        conversations = list,
                        activeConversationId = if (stillExists) state.activeConversationId else null,
                    )
                }
            }
        }
        viewModelScope.launch {
            activeMessagesFlow.collect { messages ->
                _uiState.update { it.copy(activeMessages = messages) }
            }
        }
        viewModelScope.launch {
            JarvishServiceBridge.operatingMode.collect { mode ->
                _uiState.update { it.copy(operatingMode = mode) }
            }
        }
        viewModelScope.launch {
            JarvishServiceBridge.autoPilotSpeedMultiplier.collect { speed ->
                _uiState.update { it.copy(autoPilotSpeed = speed) }
            }
        }
        viewModelScope.launch {
            JarvishServiceBridge.autoPilotState.collect { ap ->
                _uiState.update { it.copy(autoPilotState = ap) }
            }
        }
        viewModelScope.launch {
            repository.voiceLanguage.collect { lang ->
                val synced = if (settingsManager.getVoiceLanguage().startsWith("hi")) {
                    VoiceLanguage.HINDI
                } else {
                    lang
                }
                _uiState.update { it.copy(voiceLanguage = synced) }
            }
        }
        viewModelScope.launch {
            JarvishServiceBridge.activeDeviceAction.collect {
                refreshMissionMonitor()
            }
        }
    }

    fun onInputChanged(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun startNewChat() {
        hybridBrain.clearConversationContext()
        activeConversationIdFlow.value = null
        _uiState.update {
            it.copy(
                activeConversationId = null,
                activeMessages = emptyList(),
                inputText = "",
                pendingAttachment = null,
                speakingMessageId = null,
                activeOverlay = ActiveScreenOverlay.NONE,
                activeSheet = ActiveModalSheet.NONE,
            )
        }
    }

    fun selectConversation(id: Long) {
        activeConversationIdFlow.value = id
        _uiState.update {
            it.copy(
                activeConversationId = id,
                speakingMessageId = null,
                activeOverlay = ActiveScreenOverlay.NONE,
                activeSheet = ActiveModalSheet.NONE,
            )
        }
    }

    fun deleteConversation(id: Long) {
        viewModelScope.launch {
            repository.deleteConversation(id)
            if (_uiState.value.activeConversationId == id) {
                activeConversationIdFlow.value = null
                _uiState.update {
                    it.copy(
                        activeConversationId = null,
                        activeMessages = emptyList(),
                        speakingMessageId = null,
                    )
                }
            }
        }
    }

    fun clearAllConversations() {
        hybridBrain.clearConversationContext()
        viewModelScope.launch {
            repository.clearAllConversations()
            activeConversationIdFlow.value = null
            _uiState.update {
                it.copy(
                    activeConversationId = null,
                    activeMessages = emptyList(),
                    speakingMessageId = null,
                )
            }
        }
    }

    /**
     * SILENT TEXT-TO-TEXT MODE:
     * Typing and sending saves the user message, runs JarvishHybridBrain,
     * and inserts the reply into the chat thread WITHOUT auto-speaking.
     */
    fun sendTextMessage(
        defaultTitle: String,
        onCommandExecuted: (() -> Unit)? = null,
        onAutoSpeakReply: ((HybridBrainResult, Long) -> Unit)? = null,
    ) {
        val current = _uiState.value
        val text = current.inputText.trim()
        val attachment = current.pendingAttachment
        if (text.isEmpty() && attachment == null) return

        viewModelScope.launch {
            val savedConvId = repository.saveUserMessage(
                conversationId = current.activeConversationId,
                content = text,
                attachmentUri = attachment?.uri,
                attachmentLabel = attachment?.label,
                attachmentType = attachment?.type?.storageKey,
                defaultTitle = defaultTitle,
            )
            activeConversationIdFlow.value = savedConvId
            _uiState.update {
                it.copy(
                    activeConversationId = savedConvId,
                    inputText = "",
                    pendingAttachment = null,
                    isVoiceListening = false,
                    isProcessingReply = true,
                )
            }

            val isImageAttachment = attachment?.type == AttachmentType.PHOTO ||
                attachment?.type == AttachmentType.CAMERA ||
                attachment?.type == AttachmentType.OCR_TRANSLATE ||
                attachment?.type == AttachmentType.SCREEN
            val query = if (isImageAttachment) {
                text
            } else {
                text.ifBlank { attachment?.label.orEmpty() }
            }
            val result = hybridBrain.process(
                userInput = query,
                languageTag = current.voiceLanguage.localeTag,
                attachmentUri = attachment?.uri,
                attachmentType = attachment?.type?.storageKey,
                isVoiceMode = false,
            )

            val assistantMsgId = repository.saveAssistantMessage(
                conversationId = savedConvId,
                content = result.replyText,
                isPlaceholderAi = result.isPlaceholderAi,
                isVoiceReply = false,
            )

            val normalizedEmotion = result.emotion.trim().uppercase().ifEmpty { "NEUTRAL" }
            JarvishServiceBridge.setLiveEmotion(normalizedEmotion)
            _uiState.update {
                it.copy(
                    isProcessingReply = false,
                    currentEmotion = normalizedEmotion,
                    factoryLastJobId = appFactoryClient?.getLastJobId() ?: it.factoryLastJobId,
                    learnedSkills = if (result.learnedSkillChanged) {
                        learningAndServer?.getAllSkills().orEmpty()
                    } else {
                        it.learnedSkills
                    },
                    activeOverlay = if (result.openCanvas) {
                        ActiveScreenOverlay.CODE_CANVAS
                    } else {
                        it.activeOverlay
                    },
                )
            }

            if (result.executedDeviceCommand) {
                refreshMissionMonitor()
                onCommandExecuted?.invoke()
            }
            // Enforce dual mode: text chat stays silent unless caller explicitly opts in
            if (onAutoSpeakReply != null && current.speakInTextMode) {
                onAutoSpeakReply(result, assistantMsgId)
            }
        }
    }

    /**
     * CONTINUOUS SPEECH-TO-SPEECH MODE:
     * Logs the spoken query into the main Room chat history, runs JarvishHybridBrain,
     * logs the voice reply into Room, and invokes onReplyReady so JarvishVoiceLoopController
     * speaks it (or plays jarvish_done.mp3 after executing a device command).
     */
    fun handleSpokenQuery(
        transcript: String,
        defaultTitle: String,
        onPartialStreamChunk: ((text: String, emotion: String) -> Unit)? = null,
        onReplyReady: (HybridBrainResult, Long) -> Unit,
    ) {
        val cleaned = transcript.trim()
        if (cleaned.isEmpty()) return

        val current = _uiState.value
        _uiState.update {
            it.copy(
                liveVoiceState = LiveVoiceState.THINKING,
                liveTranscript = cleaned,
                isProcessingReply = true,
            )
        }

        viewModelScope.launch {
            val savedConvId = repository.saveUserMessage(
                conversationId = current.activeConversationId,
                content = cleaned,
                defaultTitle = defaultTitle,
            )
            activeConversationIdFlow.value = savedConvId
            _uiState.update { it.copy(activeConversationId = savedConvId) }

            val sharingActive = JarvishServiceBridge.isScreenSharing.value
            if (sharingActive) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.example.services.JarvishScreenCaptureService.captureFrameNow(waitMs = 350L)
                }
            }
            val result = hybridBrain.process(
                userInput = cleaned,
                languageTag = current.voiceLanguage.localeTag,
                attachmentType = if (sharingActive) "screen" else null,
                isVoiceMode = true,
                onPartialChunk = if (onPartialStreamChunk != null) {
                    { chunk ->
                        val chunkEmotion = chunk.emotion.trim().uppercase().ifEmpty { "NEUTRAL" }
                        JarvishServiceBridge.setLiveEmotion(chunkEmotion)
                        _uiState.update {
                            it.copy(
                                liveTranscript = chunk.cleanText,
                                currentEmotion = chunkEmotion,
                            )
                        }
                        onPartialStreamChunk(chunk.cleanText, chunkEmotion)
                    }
                } else {
                    null
                },
            )

            val assistantMsgId = repository.saveAssistantMessage(
                conversationId = savedConvId,
                content = result.replyText,
                isPlaceholderAi = result.isPlaceholderAi,
                isVoiceReply = true,
            )

            val finalEmotion = result.emotion.trim().uppercase().ifEmpty { "NEUTRAL" }
            JarvishServiceBridge.setLiveEmotion(finalEmotion)
            _uiState.update {
                it.copy(
                    liveTranscript = result.replyText,
                    currentEmotion = finalEmotion,
                    isProcessingReply = false,
                    factoryLastJobId = appFactoryClient?.getLastJobId() ?: it.factoryLastJobId,
                    learnedSkills = if (result.learnedSkillChanged) {
                        learningAndServer?.getAllSkills().orEmpty()
                    } else {
                        it.learnedSkills
                    },
                    activeOverlay = if (result.openCanvas) {
                        ActiveScreenOverlay.CODE_CANVAS
                    } else {
                        it.activeOverlay
                    },
                )
            }

            if (result.executedDeviceCommand) {
                refreshMissionMonitor()
            }
            onReplyReady(result, assistantMsgId)
        }
    }

    fun setSpeakingMessageId(messageId: Long?) {
        _uiState.update { it.copy(speakingMessageId = messageId) }
    }

    fun attachItem(attachment: PendingAttachment) {
        _uiState.update {
            it.copy(
                pendingAttachment = attachment,
                activeSheet = ActiveModalSheet.NONE,
            )
        }
    }

    fun clearPendingAttachment() {
        _uiState.update { it.copy(pendingAttachment = null) }
    }

    fun openSheet(sheet: ActiveModalSheet) {
        _uiState.update { it.copy(activeSheet = sheet) }
    }

    fun closeSheet() {
        _uiState.update { it.copy(activeSheet = ActiveModalSheet.NONE) }
    }

    fun openOverlay(overlay: ActiveScreenOverlay) {
        _uiState.update {
            it.copy(
                activeOverlay = overlay,
                activeSheet = ActiveModalSheet.NONE,
            )
        }
    }

    fun closeOverlay() {
        _uiState.update {
            it.copy(
                activeOverlay = ActiveScreenOverlay.NONE,
                liveVoiceState = LiveVoiceState.IDLE,
                liveMicLevel = 0f,
                liveTranscript = "",
                isProcessingReply = false,
            )
        }
    }

    fun setVoiceListening(listening: Boolean) {
        _uiState.update { it.copy(isVoiceListening = listening) }
    }

    fun onLivePartialTranscript(transcript: String) {
        _uiState.update {
            it.copy(
                liveTranscript = transcript,
                liveVoiceState = LiveVoiceState.LISTENING,
            )
        }
    }

    fun setDictationTranscript(transcript: String) {
        _uiState.update { it.copy(inputText = transcript) }
    }

    fun setLiveVoiceState(voiceState: LiveVoiceState) {
        _uiState.update { it.copy(liveVoiceState = voiceState) }
    }

    fun setLiveTranscript(text: String) {
        _uiState.update { it.copy(liveTranscript = text) }
    }

    fun updateLiveMicLevel(level: Float) {
        _uiState.update { it.copy(liveMicLevel = level.coerceIn(0f, 1f)) }
    }

    fun setCurrentEmotion(emotion: String) {
        val normalized = emotion.trim().uppercase().ifEmpty { "NEUTRAL" }
        JarvishServiceBridge.setLiveEmotion(normalized)
        _uiState.update { it.copy(currentEmotion = normalized) }
    }

    fun refreshAiReadyStatus(ready: Boolean) {
        _uiState.update { it.copy(isAiReady = ready) }
    }

    fun toggleLiveMute() {
        setLiveMuted(!_uiState.value.liveMuted)
    }

    fun setLiveMuted(muted: Boolean) {
        _uiState.update { state ->
            state.copy(
                liveMuted = muted,
                liveVoiceState = if (muted && state.liveVoiceState == LiveVoiceState.LISTENING) {
                    LiveVoiceState.IDLE
                } else {
                    state.liveVoiceState
                },
                liveMicLevel = if (muted) 0f else state.liveMicLevel,
            )
        }
    }

    fun toggleLiveSpeaker() {
        _uiState.update { it.copy(liveSpeakerOn = !it.liveSpeakerOn) }
    }

    fun setLiveScreenShare(active: Boolean) {
        _uiState.update { it.copy(liveScreenShareActive = active) }
    }

    fun setVoiceLanguage(language: VoiceLanguage) {
        settingsManager.setVoiceLanguage(language.localeTag)
        _uiState.update { it.copy(voiceLanguage = language) }
        viewModelScope.launch {
            repository.setVoiceLanguage(language)
        }
    }

    fun setAutoListenLoop(enabled: Boolean) {
        settingsManager.setAutoListenLoop(enabled)
        _uiState.update { it.copy(autoListenLoop = enabled) }
    }

    fun setVoicePitch(pitch: Float) {
        val clamped = pitch.coerceIn(UshaSettingsManager.MIN_PITCH, UshaSettingsManager.MAX_PITCH)
        settingsManager.setVoicePitch(clamped)
        _uiState.update { it.copy(voicePitch = clamped) }
    }

    fun setVoiceSpeed(speed: Float) {
        val clamped = speed.coerceIn(UshaSettingsManager.MIN_SPEED, UshaSettingsManager.MAX_SPEED)
        settingsManager.setVoiceSpeed(clamped)
        _uiState.update { it.copy(voiceSpeed = clamped) }
    }

    fun toggleHudDarkMode() {
        setHudDarkMode(!_uiState.value.isHudDarkMode)
    }

    fun setHudDarkMode(enabled: Boolean) {
        settingsManager.setHudDarkMode(enabled)
        _uiState.update { it.copy(isHudDarkMode = enabled) }
    }

    fun setOperatingMode(mode: JarvishServiceBridge.JarvishOperatingMode) {
        JarvishServiceBridge.setOperatingMode(mode)
        _uiState.update { it.copy(operatingMode = mode) }
    }

    fun setAutoPilotSpeed(multiplier: Int) {
        val clamped = multiplier.coerceIn(1, 5)
        JarvishServiceBridge.setAutoPilotSpeedMultiplier(clamped)
        _uiState.update { it.copy(autoPilotSpeed = clamped) }
    }

    fun toggleAutoPilotPause() {
        JarvishServiceBridge.onAutoPilotPauseToggleRequested?.invoke()
    }

    fun stopAutoPilot() {
        JarvishServiceBridge.onAutoPilotStopRequested?.invoke()
    }

    fun setHandsFreeWakeEnabled(enabled: Boolean) {
        settingsManager.setHandsFreeWakeEnabled(enabled)
        _uiState.update { it.copy(handsFreeWakeEnabled = enabled) }
    }

    fun setSpeakInTextMode(enabled: Boolean) {
        settingsManager.setSpeakInTextMode(enabled)
        _uiState.update { it.copy(speakInTextMode = enabled) }
    }

    fun resetVoiceTuningDefaults() {
        setVoicePitch(UshaSettingsManager.DEFAULT_PITCH)
        setVoiceSpeed(UshaSettingsManager.DEFAULT_SPEED)
    }

    fun setServerUrl(url: String) {
        settingsManager.setServerUrl(url)
        _uiState.update { it.copy(serverUrl = url, serverStatusMessage = null) }
    }

    fun setServerToken(token: String) {
        settingsManager.setServerToken(token)
        _uiState.update { it.copy(serverToken = token, serverStatusMessage = null) }
    }

    fun testServerConnection() {
        val current = _uiState.value
        _uiState.update { it.copy(isTestingServer = true, serverStatusMessage = null) }
        viewModelScope.launch {
            val res = remoteServerClient.checkHealth(current.serverUrl, current.serverToken)
            _uiState.update {
                it.copy(
                    isTestingServer = false,
                    serverStatusMessage = res.reply,
                    serverStatusOk = !res.isError,
                )
            }
        }
    }

    fun setWindowsPcUrl(url: String) {
        settingsManager.setWindowsPcUrl(url)
        _uiState.update { it.copy(windowsPcUrl = url, pcLinkStatusMessage = null) }
    }

    fun testWindowsPcConnection() {
        _uiState.update { it.copy(isTestingPcLink = true, pcLinkStatusMessage = null) }
        viewModelScope.launch {
            val res = hybridBrain.testWindowsPcConnection()
            _uiState.update {
                it.copy(
                    isTestingPcLink = false,
                    pcLinkStatusMessage = res.reply,
                    pcLinkStatusOk = res.success,
                )
            }
        }
    }

    fun setAppFactoryUrl(url: String) {
        settingsManager.setFactoryUrl(url)
        _uiState.update {
            it.copy(
                appFactoryUrl = url,
                factoryStatusMessage = null,
            )
        }
    }

    fun checkAppFactoryStatus() {
        val client = appFactoryClient ?: return
        _uiState.update {
            it.copy(
                isCheckingFactory = true,
                factoryStatusMessage = null,
                factoryLastJobId = client.getLastJobId(),
            )
        }
        viewModelScope.launch {
            val res = client.checkAppBuildStatus()
            _uiState.update {
                it.copy(
                    isCheckingFactory = false,
                    factoryLastJobId = client.getLastJobId(),
                    factoryStatusMessage = res.message,
                    factoryStatusOk = res.success,
                )
            }
            refreshMissionMonitor()
        }
    }

    fun applyVoiceThemeCommand(darkMode: Boolean?) {
        val next = darkMode ?: !_uiState.value.isHudDarkMode
        setHudDarkMode(next)
    }

    fun applyVoiceTuningCommand(pitch: Float?, speed: Float?, languageTag: String?) {
        pitch?.let { setVoicePitch(it) }
        speed?.let { setVoiceSpeed(it) }
        if (!languageTag.isNullOrBlank()) {
            val lang = if (languageTag.startsWith("hi", ignoreCase = true)) {
                VoiceLanguage.HINDI
            } else {
                VoiceLanguage.ENGLISH
            }
            setVoiceLanguage(lang)
        }
    }

    fun refreshMissionMonitor() {
        viewModelScope.launch {
            val (merged, activeTitle, activeStage, activeProgress, activeFailed, endpoint, lastJobId, hasRunning) =
                withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val liveDevice = JarvishServiceBridge.activeDeviceAction.value
                        ?.takeIf { !it.isCompleted || (now - it.updatedAt) < 10 * 60 * 1000L }
                    val deviceItems = listOfNotNull(
                        liveDevice?.let { act ->
                            val isRunning = !act.isCompleted && !act.isFailed
                            MissionProjectItem(
                                id = "device_${act.id}",
                                name = act.title,
                                subtitle = act.stage,
                                statusBadge = when {
                                    act.isFailed -> "Failed"
                                    act.isCompleted -> "Done"
                                    else -> "Live"
                                },
                                progressPercent = act.progressPercent.coerceIn(0, 100),
                                isRunning = isRunning,
                                isCompleted = act.isCompleted,
                                isFailed = act.isFailed,
                                repoUrl = null,
                                buildUrl = null,
                                updatedAt = act.updatedAt,
                            )
                        },
                    )

                    val resolvedEndpoint = resolveCloudEndpoint(appFactoryClient, settingsManager)
                    val agencyLiveItems = if (!resolvedEndpoint.isNullOrBlank()) {
                        val agencyClient = com.example.brain.JarvishAgencySyncClient(
                            serverBaseUrl = resolvedEndpoint,
                            serverToken = settingsManager?.getServerToken().orEmpty(),
                        )
                        agencyClient.fetchLiveMissionProjects().map { proj ->
                            val upper = proj.status.uppercase()
                            val isCompleted = upper == "COMPLETED" || upper == "DONE"
                            val isPaused = upper == "PAUSED"
                            val isFailed = upper == "FAILED" || upper == "ERROR"
                            val isRunning = !isCompleted && !isFailed && !isPaused
                            val badge = when {
                                isCompleted -> "Completed"
                                isFailed -> "Failed"
                                isPaused -> "Paused"
                                else -> "ACTIVE"
                            }
                            MissionProjectItem(
                                id = "agency_${proj.projectId}",
                                name = proj.title,
                                subtitle = "${proj.agentRole.replace('_', ' ')} · ${proj.deliverables.size} deliverables",
                                statusBadge = badge,
                                progressPercent = proj.progressPercent.coerceIn(0, 100),
                                isRunning = isRunning,
                                isCompleted = isCompleted,
                                isFailed = isFailed,
                                repoUrl = null,
                                buildUrl = null,
                                updatedAt = now,
                                dayLabel = "Day ${proj.currentDay} / ${proj.durationDays}",
                                deliverables = proj.deliverables,
                            )
                        }
                    } else {
                        emptyList()
                    }
                    val liveAgencyIds = agencyLiveItems.map { it.id.removePrefix("agency_") }.toHashSet()

                    val factoryItems = appFactoryClient?.listJobs().orEmpty()
                        .filterNot { it.jobKind == JarvishAppFactoryClient.JOB_KIND_AGENCY && it.jobId in liveAgencyIds }
                        .map { job ->
                            val upper = job.status.uppercase()
                            val isCompleted = upper == "COMPLETED" || upper == "APK_READY" || upper == "DONE" || upper == "PUBLISHED"
                            val isFailed = upper == "FAILED" || upper == "ERROR"
                            val isRunning = !isCompleted && !isFailed && upper != "PAUSED"
                            val isCartoon = job.jobKind == JarvishAppFactoryClient.JOB_KIND_CARTOON_2D
                            val isAgency = job.jobKind == JarvishAppFactoryClient.JOB_KIND_AGENCY
                            val badge = when {
                                upper == "PUBLISHED" -> "Published"
                                isCompleted -> "Completed"
                                isFailed -> "Failed"
                                upper == "PAUSED" -> "Paused"
                                isAgency -> "ACTIVE"
                                else -> "In Progress"
                            }
                            val safeRepo = job.repoUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                            val safeBuild = job.actionsUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                            val displayName = if (isCartoon) "2D Cartoon · ${job.appName}" else job.appName
                            MissionProjectItem(
                                id = "factory_${job.jobId}",
                                name = displayName,
                                subtitle = job.error?.takeIf { it.isNotBlank() } ?: job.stageLabel,
                                statusBadge = badge,
                                progressPercent = job.progressPercent.coerceIn(0, 100),
                                isRunning = isRunning,
                                isCompleted = isCompleted,
                                isFailed = isFailed,
                                repoUrl = safeRepo,
                                buildUrl = safeBuild,
                                updatedAt = job.updatedAt,
                                dayLabel = if (isAgency) job.stageLabel.substringBefore(" •").takeIf { it.startsWith("Day ") } else null,
                            )
                        }

                    val hubItems = projectHub?.listProjects().orEmpty().map { entry ->
                        val lowerStatus = entry.status.lowercase()
                        val isCompleted = lowerStatus.contains("complete") || lowerStatus.contains("ready") || lowerStatus.contains("done")
                        val isFailed = lowerStatus.contains("fail") || lowerStatus.contains("error")
                        val isRunning = lowerStatus.contains("build") || lowerStatus.contains("run") ||
                            lowerStatus.contains("progress") || lowerStatus.contains("sync") || lowerStatus.contains("deploy")
                        val progress = when {
                            isCompleted -> 100
                            isFailed -> 20
                            lowerStatus.contains("deploy") || lowerStatus.contains("push") -> 75
                            lowerStatus.contains("build") -> 60
                            isRunning -> 40
                            else -> 0
                        }
                        val badge = when {
                            isCompleted -> "Completed"
                            isFailed -> "Failed"
                            isRunning -> "In Progress"
                            else -> "Ready"
                        }
                        val safeUrl = entry.repoOrPath.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                        val sub = buildString {
                            append(entry.lastAction.ifBlank { entry.status })
                            if (entry.targetDevice.isNotBlank()) {
                                append(" · ")
                                append(entry.targetDevice.replace('_', ' '))
                            }
                        }
                        MissionProjectItem(
                            id = "hub_${entry.id}",
                            name = entry.name,
                            subtitle = sub,
                            statusBadge = badge,
                            progressPercent = progress,
                            isRunning = isRunning,
                            isCompleted = isCompleted,
                            isFailed = isFailed,
                            repoUrl = safeUrl,
                            buildUrl = null,
                            updatedAt = entry.updatedAt,
                        )
                    }

                    val mergedList = (agencyLiveItems + deviceItems + factoryItems + hubItems).sortedByDescending { it.updatedAt }
                    val activeRunning = mergedList.firstOrNull { it.isRunning }
                    val latest = activeRunning ?: mergedList.firstOrNull()

                    val title: String?
                    val stage: String
                    val progress: Int
                    val failed: Boolean

                    if (activeRunning != null) {
                        title = activeRunning.name
                        stage = activeRunning.subtitle
                        progress = activeRunning.progressPercent
                        failed = false
                    } else if (latest != null && latest.isCompleted) {
                        title = latest.name
                        stage = latest.subtitle.ifBlank { if (latest.statusBadge == "Published") "Published" else "Completed" }
                        progress = 100
                        failed = false
                    } else if (latest != null && latest.isFailed) {
                        title = latest.name
                        stage = latest.subtitle.ifBlank { "Failed" }
                        progress = latest.progressPercent
                        failed = true
                    } else {
                        title = null
                        stage = "Idle"
                        progress = 0
                        failed = false
                    }

                    MissionSnapshot(
                        merged = mergedList,
                        activeTitle = title,
                        activeStage = stage,
                        activeProgress = progress,
                        activeFailed = failed,
                        endpoint = resolveCloudEndpoint(appFactoryClient, settingsManager),
                        lastJobId = appFactoryClient?.getLastJobId(),
                        hasRunning = activeRunning != null,
                    )
                }

            _uiState.update {
                it.copy(
                    missionActiveTitle = activeTitle,
                    missionActiveStage = activeStage,
                    missionActiveProgress = activeProgress,
                    missionActiveFailed = activeFailed,
                    missionProjects = merged,
                    cloudServerEndpoint = endpoint,
                    isMissionBusy = it.isCheckingFactory || it.isPollingFactory || hasRunning,
                    factoryLastJobId = lastJobId ?: it.factoryLastJobId,
                )
            }
        }
    }

    private data class MissionSnapshot(
        val merged: List<MissionProjectItem>,
        val activeTitle: String?,
        val activeStage: String,
        val activeProgress: Int,
        val activeFailed: Boolean,
        val endpoint: String?,
        val lastJobId: String?,
        val hasRunning: Boolean,
    )

    private fun resolveCloudEndpoint(
        factoryClient: JarvishAppFactoryClient?,
        settings: UshaSettingsManager,
    ): String? {
        return factoryClient?.getConfiguredBaseUrl()
            ?: settings.getFactoryUrl().trim().takeIf { it.isNotEmpty() }
            ?: settings.getServerUrl().trim().takeIf { it.isNotEmpty() }
    }

    fun toggleFactoryAutoPoll(context: Context) {
        val client = appFactoryClient ?: return
        if (factoryPollJob?.isActive == true) {
            factoryPollJob?.cancel()
            factoryPollJob = null
            _uiState.update { it.copy(isPollingFactory = false) }
            return
        }
        val appContext = context.applicationContext
        _uiState.update {
            it.copy(
                isPollingFactory = true,
                factoryLastJobId = client.getLastJobId(),
            )
        }
        factoryPollJob = viewModelScope.launch {
            try {
                while (isActive) {
                    val res = client.checkAppBuildStatus()
                    val upperStatus = res.status?.uppercase().orEmpty()
                    val isSuccessTerminal = upperStatus == "COMPLETED" || upperStatus == "PUBLISHED" || upperStatus == "APK_READY"
                    val isTerminal = isSuccessTerminal || upperStatus == "FAILED"
                    _uiState.update {
                        it.copy(
                            factoryLastJobId = client.getLastJobId(),
                            factoryStatusMessage = res.message,
                            factoryStatusOk = res.success && upperStatus != "FAILED",
                            isPollingFactory = !isTerminal && res.success,
                        )
                    }
                    refreshMissionMonitor()
                    if (isTerminal) {
                        JarvishNotifier.notifyTaskComplete(
                            context = appContext,
                            title = if (isSuccessTerminal) {
                                "JARVIS Cloud Mission Complete"
                            } else {
                                "JARVIS Cloud Mission Failed"
                            },
                            body = res.message,
                        )
                        break
                    }
                    if (!res.success) {
                        break
                    }
                    delay(10_000L)
                }
            } finally {
                _uiState.update { it.copy(isPollingFactory = false) }
                factoryPollJob = null
            }
        }
    }

    override fun onCleared() {
        factoryPollJob?.cancel()
        factoryPollJob = null
        super.onCleared()
    }

    fun addLearnedSkill(trigger: String, action: String) {
        val manager = learningAndServer ?: return
        val saved = manager.saveSkill(trigger, action)
        if (saved != null) {
            _uiState.update { it.copy(learnedSkills = manager.getAllSkills()) }
        }
    }

    fun deleteLearnedSkill(trigger: String) {
        val manager = learningAndServer ?: return
        if (manager.removeSkill(trigger)) {
            _uiState.update { it.copy(learnedSkills = manager.getAllSkills()) }
        }
    }

    fun clearAllLearnedSkills() {
        val manager = learningAndServer ?: return
        manager.clearAllSkills()
        _uiState.update { it.copy(learnedSkills = emptyList()) }
    }

    fun addStartWorkMacroPreset() {
        val engine = macroEngine ?: return
        engine.saveMacro("start work", JarvishMacroEngine.startWorkPreset())
        _uiState.update {
            it.copy(
                macros = engine.getAllMacros(),
                statusBannerMessage = "Saved 'start work' macro",
            )
        }
    }

    fun addGamingSetupMacroPreset() {
        val engine = macroEngine ?: return
        engine.saveMacro("gaming setup", JarvishMacroEngine.gamingSetupPreset())
        _uiState.update {
            it.copy(
                macros = engine.getAllMacros(),
                statusBannerMessage = "Saved 'gaming setup' macro",
            )
        }
    }

    fun deleteMacro(trigger: String) {
        val engine = macroEngine ?: return
        if (engine.deleteMacro(trigger)) {
            _uiState.update { it.copy(macros = engine.getAllMacros()) }
        }
    }

    fun runMacro(macro: JarvishMacro) {
        val engine = macroEngine ?: return
        viewModelScope.launch {
            val report = engine.executeMacro(macro)
            _uiState.update { it.copy(statusBannerMessage = report.summary) }
        }
    }

    fun createWorkspaceStarterCode() {
        val helper = appAndBuildHelper ?: return
        val file = helper.createStarterProjectFile(
            templateType = JarvishAppAndBuildHelper.TEMPLATE_COMPOSE,
            copyToClipboard = true,
        )
        val msg = if (file != null) {
            "Created ${file.name} and copied to clipboard"
        } else {
            "Unable to create starter code"
        }
        _uiState.update { it.copy(statusBannerMessage = msg) }
    }

    fun updateCanvasContent(content: String) {
        _uiState.update { it.copy(canvasContent = content) }
    }

    fun setCanvasViewMode(mode: CanvasViewMode) {
        _uiState.update { it.copy(canvasViewMode = mode) }
    }

    fun sendCanvasToChat(label: String) {
        val snippet = _uiState.value.canvasContent.trim()
        if (snippet.isEmpty()) return
        _uiState.update {
            it.copy(
                pendingAttachment = PendingAttachment(
                    type = AttachmentType.CANVAS,
                    label = label,
                    previewText = snippet.take(160),
                ),
                inputText = if (it.inputText.isBlank()) snippet.take(240) else it.inputText,
                activeOverlay = ActiveScreenOverlay.NONE,
            )
        }
    }

    fun updatePermissions(status: DevicePermissionStatus) {
        _uiState.update { it.copy(permissions = status) }
    }

    fun refreshPermissionsAsync(context: Context, onComplete: (() -> Unit)? = null) {
        val appCtx = context.applicationContext
        viewModelScope.launch {
            val status = SystemPermissionHelper.checkAllAsync(appCtx)
            _uiState.update { it.copy(permissions = status) }
            onComplete?.invoke()
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(statusBannerMessage = message) }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    fun refreshClipboardSnippet(context: Context) {
        val snippet = JarvishClipboardHelper.readCurrentSnippet(context)
        _uiState.update { it.copy(clipboardSnippet = snippet) }
    }

    fun dismissClipboardSnippet(snippet: ClipboardSnippet) {
        JarvishClipboardHelper.dismissSnippet(snippet)
        _uiState.update { it.copy(clipboardSnippet = null) }
    }

    fun summarizeClipboardSnippet(snippet: ClipboardSnippet, defaultTitle: String) {
        JarvishClipboardHelper.dismissSnippet(snippet)
        _uiState.update { it.copy(clipboardSnippet = null) }
        val current = _uiState.value
        viewModelScope.launch {
            val convId = repository.saveUserMessage(
                conversationId = current.activeConversationId,
                content = "Summarize clipboard: ${snippet.preview}",
                defaultTitle = defaultTitle,
            )
            activeConversationIdFlow.value = convId
            _uiState.update { it.copy(activeConversationId = convId, isProcessingReply = true) }

            val summary = smartBrain?.summarizeClipboardText(snippet.rawText, ResponseMode.TEXT)
                ?: hybridBrain.process(
                    userInput = "summarize clipboard",
                    languageTag = current.voiceLanguage.localeTag,
                    isVoiceMode = false,
                ).replyText

            repository.saveAssistantMessage(
                conversationId = convId,
                content = summary,
                isPlaceholderAi = false,
                isVoiceReply = false,
            )
            _uiState.update { it.copy(isProcessingReply = false) }
        }
    }

    fun saveClipboardToMemory(snippet: ClipboardSnippet, confirmationMsg: String) {
        JarvishClipboardHelper.dismissSnippet(snippet)
        smartBrain?.saveNote(snippet.rawText)
        _uiState.update {
            it.copy(
                clipboardSnippet = null,
                statusBannerMessage = confirmationMsg,
            )
        }
    }

    fun runOcrTranslateCapture(uriString: String, label: String, defaultTitle: String) {
        val current = _uiState.value
        viewModelScope.launch {
            val convId = repository.saveUserMessage(
                conversationId = current.activeConversationId,
                content = "Scan & Translate",
                attachmentUri = uriString,
                attachmentLabel = label,
                attachmentType = AttachmentType.OCR_TRANSLATE.storageKey,
                defaultTitle = defaultTitle,
            )
            activeConversationIdFlow.value = convId
            _uiState.update { it.copy(activeConversationId = convId, isProcessingReply = true) }

            val result = hybridBrain.process(
                userInput = "",
                languageTag = current.voiceLanguage.localeTag,
                attachmentUri = uriString,
                attachmentType = AttachmentType.OCR_TRANSLATE.storageKey,
                isVoiceMode = false,
            )

            repository.saveAssistantMessage(
                conversationId = convId,
                content = result.replyText,
                isPlaceholderAi = false,
                isVoiceReply = false,
            )
            _uiState.update { it.copy(isProcessingReply = false) }
        }
    }

    class Factory(
        private val repository: JarvishRepository,
        private val hybridBrain: JarvishHybridBrain,
        private val settingsManager: UshaSettingsManager,
        private val remoteServerClient: UshaRemoteServerClient = UshaRemoteServerClient(),
        private val learningAndServer: UshaLearningAndServer? = null,
        private val appAndBuildHelper: JarvishAppAndBuildHelper? = null,
        private val macroEngine: JarvishMacroEngine? = null,
        private val smartBrain: JarvishSmartBrain? = null,
        private val appFactoryClient: JarvishAppFactoryClient? = null,
        private val projectHub: JarvishProjectAndDeviceHub? = null,
        private val initialIsAiReady: Boolean = false,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(
                repository,
                hybridBrain,
                settingsManager,
                remoteServerClient,
                learningAndServer,
                appAndBuildHelper,
                macroEngine,
                smartBrain,
                appFactoryClient,
                projectHub,
                initialIsAiReady,
            ) as T
        }
    }
}
