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
import com.example.ui.state.PendingAttachment
import android.content.Context
import com.example.ai.JarvishSmartBrain
import com.example.ai.ResponseMode
import com.example.util.ClipboardSnippet
import com.example.util.DevicePermissionStatus
import com.example.util.JarvishClipboardHelper
import com.example.util.SystemPermissionHelper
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
            autoListenLoop = settingsManager.isAutoListenLoopEnabled(),
            voicePitch = settingsManager.getVoicePitch(),
            voiceSpeed = settingsManager.getVoiceSpeed(),
            speakInTextMode = settingsManager.isSpeakInTextModeEnabled(),
            serverUrl = settingsManager.getServerUrl(),
            serverToken = settingsManager.getServerToken(),
            windowsPcUrl = settingsManager.getWindowsPcUrl(),
            appFactoryUrl = settingsManager.getFactoryUrl(),
            factoryLastJobId = appFactoryClient?.getLastJobId(),
            isAiReady = initialIsAiReady,
            learnedSkills = learningAndServer?.getAllSkills().orEmpty(),
            macros = macroEngine?.getAllMacros().orEmpty(),
            isHudDarkMode = settingsManager.isHudDarkModeEnabled(),
            handsFreeWakeEnabled = settingsManager.isHandsFreeWakeEnabled(),
        ),
    )
    val uiState: StateFlow<JarvishUiState> = _uiState.asStateFlow()

    private val activeConversationIdFlow = MutableStateFlow<Long?>(null)

    private val activeMessagesFlow = activeConversationIdFlow.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else repository.observeMessages(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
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
            repository.voiceLanguage.collect { lang ->
                val synced = if (settingsManager.getVoiceLanguage().startsWith("hi")) {
                    VoiceLanguage.HINDI
                } else {
                    lang
                }
                _uiState.update { it.copy(voiceLanguage = synced) }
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
                attachment?.type == AttachmentType.OCR_TRANSLATE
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

            val result = hybridBrain.process(
                userInput = cleaned,
                languageTag = current.voiceLanguage.localeTag,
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
        _uiState.update { state ->
            val newMuted = !state.liveMuted
            state.copy(
                liveMuted = newMuted,
                liveVoiceState = if (newMuted && state.liveVoiceState == LiveVoiceState.LISTENING) {
                    LiveVoiceState.IDLE
                } else {
                    state.liveVoiceState
                },
                liveMicLevel = if (newMuted) 0f else state.liveMicLevel,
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
        }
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
                    val isTerminal = upperStatus == "COMPLETED" || upperStatus == "FAILED"
                    _uiState.update {
                        it.copy(
                            factoryLastJobId = client.getLastJobId(),
                            factoryStatusMessage = res.message,
                            factoryStatusOk = res.success && upperStatus != "FAILED",
                            isPollingFactory = !isTerminal && res.success,
                        )
                    }
                    if (isTerminal) {
                        JarvishNotifier.notifyTaskComplete(
                            context = appContext,
                            title = if (upperStatus == "COMPLETED") {
                                "App-Factory Build Complete"
                            } else {
                                "App-Factory Build Failed"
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
                initialIsAiReady,
            ) as T
        }
    }
}
