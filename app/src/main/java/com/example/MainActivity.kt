package com.example

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import androidx.core.content.ContextCompat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.configureAppCheck
import com.example.data.local.VoiceLanguage
import com.example.ui.ChatViewModel
import com.example.ui.components.AttachmentBottomSheet
import com.example.ui.components.DeviceControlBottomSheet
import com.example.ui.components.JarvishDrawerContent
import com.example.ui.components.LiveAttachmentBottomSheet
import com.example.ui.components.JarvishEmptyHomeState
import com.example.ui.components.JarvishFloatingInputBar
import com.example.ui.components.JarvishMessageList
import com.example.ui.components.JarvishTopBar
import com.example.ui.components.SmartClipboardBanner
import com.example.ui.screens.CodeCanvasOverlay
import com.example.ui.screens.LiveModeOverlay
import com.example.ui.screens.SettingsOverlay
import com.example.ui.state.ActiveModalSheet
import com.example.ui.state.ActiveScreenOverlay
import com.example.ui.state.AttachmentType
import com.example.ui.state.LiveVoiceState
import com.example.ui.state.PendingAttachment
import com.example.floating.GeminiReactiveCloudOrb
import com.example.floating.JarvishInstantOrbService
import com.example.permissions.JarvishPermissionChain
import com.example.services.JarvishCoreService
import com.example.services.JarvishFloatingOverlayService
import com.example.services.JarvishNotifier
import com.example.services.JarvishScreenCaptureService
import com.example.services.JarvishServiceBridge
import com.example.ui.theme.HudObsidianBg
import com.example.ui.theme.JarvishHudColors
import com.example.ui.theme.JarvishTheme
import com.example.util.JarvishClipboardHelper
import com.example.util.SystemPermissionHelper
import com.example.voice.JarvishSoundClip
import com.example.voice.JarvishEmotionalVoice
import com.example.voice.JarvishLiveCoordinator
import com.example.voice.JarvishTextToSpeech
import com.example.voice.JarvishVoiceLoopController
import com.example.voice.VoiceLoopCallbacks
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val chatViewModel: ChatViewModel by viewModels {
        val app = application as JarvishApp
        ChatViewModel.Factory(
            app.repository,
            app.hybridBrain,
            app.settingsManager,
            app.remoteServerClient,
            app.learningAndServer,
            app.appAndBuildHelper,
            app.macroEngine,
            app.smartBrain,
            app.appFactoryClient,
            app.projectHub,
            app.geminiBrain.isFirebaseReady(),
        )
    }

    private lateinit var jarvishTts: JarvishTextToSpeech
    private lateinit var emotionalVoice: JarvishEmotionalVoice
    private lateinit var liveCoordinator: JarvishLiveCoordinator
    private lateinit var voiceLoopController: JarvishVoiceLoopController
    private val crashAndWakeGuard: JarvishCrashAndWakeGuard by lazy {
        (application as JarvishApp).crashAndWakeGuard
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)

        val jarvishApp = application as JarvishApp
        jarvishTts = JarvishTextToSpeech(this)
        emotionalVoice = JarvishEmotionalVoice(jarvishTts)
        liveCoordinator = JarvishLiveCoordinator(
            scope = lifecycleScope,
            brain = jarvishApp.geminiBrain,
            voice = emotionalVoice,
            onUiTextUpdate = { text, emotion ->
                chatViewModel.setCurrentEmotion(emotion)
                if (chatViewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                    chatViewModel.setLiveVoiceState(LiveVoiceState.SPEAKING)
                }
                chatViewModel.setDictationTranscript(text)
            },
        )
        voiceLoopController = JarvishVoiceLoopController(
            context = this,
            tts = jarvishTts,
            callbacks = object : VoiceLoopCallbacks {
                override fun onListeningStarted() {
                    crashAndWakeGuard.stopWakeMonitor()
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.28f)
                    JarvishInstantOrbService.liveModeState.value = "LISTENING"
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.28f
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.LISTENING)
                    } else {
                        chatViewModel.setVoiceListening(true)
                    }
                }

                override fun onRmsLevelChanged(level: Float) {
                    val clamped = level.coerceIn(0.10f, 1.0f)
                    chatViewModel.updateLiveMicLevel(clamped)
                    JarvishServiceBridge.setVoiceAmplitude(clamped)
                    JarvishInstantOrbService.liveAmplitude.floatValue = clamped
                }

                override fun onPartialTranscript(text: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.75f)
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.75f
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.onLivePartialTranscript(text)
                    } else {
                        chatViewModel.setDictationTranscript(text)
                    }
                }

                override fun onFinalTranscript(text: String) {
                    JarvishInstantOrbService.liveModeState.value = "THINKING"
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.24f
                    submitLivePrompt(text)
                }

                override fun onSpeakingStarted(utteranceId: String) {
                    crashAndWakeGuard.stopWakeMonitor()
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.58f)
                    JarvishInstantOrbService.liveModeState.value = "SPEAKING"
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.58f
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.SPEAKING)
                    }
                    if (utteranceId.startsWith("msg_")) {
                        utteranceId.removePrefix("msg_").toLongOrNull()?.let { id ->
                            chatViewModel.setSpeakingMessageId(id)
                        }
                    }
                }

                override fun onSpeakingFinished(utteranceId: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.10f)
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    chatViewModel.setSpeakingMessageId(null)
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE && state.liveMuted) {
                        JarvishInstantOrbService.liveModeState.value = "IDLE"
                        chatViewModel.setLiveVoiceState(LiveVoiceState.IDLE)
                    }
                }

                override fun onError(errorMessage: String?) {
                    JarvishServiceBridge.setVoiceActive(false)
                    JarvishInstantOrbService.liveModeState.value = "IDLE"
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    chatViewModel.updateLiveMicLevel(0.10f)
                    chatViewModel.setVoiceListening(false)
                    if (chatViewModel.uiState.value.activeOverlay != ActiveScreenOverlay.LIVE_MODE &&
                        !JarvishServiceBridge.isScreenSharing.value
                    ) {
                        JarvishInstantOrbService.stop(this@MainActivity)
                    }
                    if (!errorMessage.isNullOrBlank()) {
                        chatViewModel.showMessage(errorMessage)
                    }
                }

                override fun onIdle() {
                    JarvishServiceBridge.setVoiceActive(false)
                    JarvishInstantOrbService.liveModeState.value = "IDLE"
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    chatViewModel.updateLiveMicLevel(0.10f)
                    chatViewModel.setVoiceListening(false)
                    chatViewModel.setSpeakingMessageId(null)
                    if (chatViewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.IDLE)
                    } else if (!JarvishServiceBridge.isScreenSharing.value) {
                        JarvishInstantOrbService.stop(this@MainActivity)
                    }
                }

                override fun onVoiceBargeIn() {
                    // Cancel any remaining streamed TTS chunks so Jarvish doesn't talk back over the user
                    liveCoordinator.cancel()
                    chatViewModel.setSpeakingMessageId(null)
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.56f)
                    JarvishInstantOrbService.liveModeState.value = "LISTENING"
                    JarvishInstantOrbService.liveAmplitude.floatValue = 0.56f
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.LISTENING)
                    } else {
                        chatViewModel.setVoiceListening(true)
                    }
                }
            },
        )

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.White.toArgb(), Color.White.toArgb()),
            navigationBarStyle = SystemBarStyle.light(Color.White.toArgb(), Color.White.toArgb()),
        )

        // Ensure task completion channel exists and clear any stale idle notification on launch
        JarvishNotifier.ensureChannel(this)
        if (!JarvishServiceBridge.isScreenSharing.value) {
            JarvishNotifier.cancelIdleServiceNotifications(this)
        }

        // Play custom Jarvish ready clip strictly ONCE per app process launch
        jarvishTts.playReadyOnce()

        handleOverlayIntent(intent)

        setContent {
            val rootUiState by chatViewModel.uiState.collectAsStateWithLifecycle()
            val isDarkHud = rootUiState.isHudDarkMode
            LaunchedEffect(isDarkHud) {
                if (isDarkHud) {
                    val obsidian = HudObsidianBg.toArgb()
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(obsidian),
                        navigationBarStyle = SystemBarStyle.dark(obsidian),
                    )
                } else {
                    val white = Color.White.toArgb()
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(white, white),
                        navigationBarStyle = SystemBarStyle.light(white, white),
                    )
                }
            }
            JarvishTheme(isHudDarkMode = isDarkHud) {
                val onboardingPrefs = remember {
                    getSharedPreferences("jarvish_onboarding_prefs", Context.MODE_PRIVATE)
                }
                var showAccessibilityPrompt by remember {
                    val alreadyShown = onboardingPrefs.getBoolean("accessibility_prompt_shown", false)
                    val enabled = UshaSystemPermissions.isAccessibilityEnabled(
                        this@MainActivity,
                        com.example.services.JarvishAccessibilityService::class.java,
                    )
                    mutableStateOf(!alreadyShown && !enabled)
                }

                JarvishRootScreen(
                    viewModel = chatViewModel,
                    jarvishTts = jarvishTts,
                    voiceLoopController = voiceLoopController,
                    onLivePromptSubmit = ::submitLivePrompt,
                )

                if (showAccessibilityPrompt) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            onboardingPrefs.edit().putBoolean("accessibility_prompt_shown", true).apply()
                            showAccessibilityPrompt = false
                        },
                        containerColor = Color.White,
                        titleContentColor = Color(0xFF111111),
                        textContentColor = Color(0xFF444444),
                        title = {
                            androidx.compose.material3.Text(
                                text = "Enable Accessibility",
                                color = Color(0xFF111111),
                            )
                        },
                        text = {
                            androidx.compose.material3.Text(
                                text = "Android does not allow apps to auto-enable Accessibility on install. Turn on Jarvish once in Accessibility Settings so it can tap, slide, and type live on screen.",
                                color = Color(0xFF444444),
                            )
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    onboardingPrefs.edit().putBoolean("accessibility_prompt_shown", true).apply()
                                    showAccessibilityPrompt = false
                                    UshaSystemPermissions.openAccessibilitySettings(this@MainActivity)
                                },
                                modifier = Modifier.testTag("accessibility_setup_open_button"),
                            ) {
                                androidx.compose.material3.Text(
                                    text = "Open Settings",
                                    color = Color(0xFF111111),
                                )
                            }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    onboardingPrefs.edit().putBoolean("accessibility_prompt_shown", true).apply()
                                    showAccessibilityPrompt = false
                                },
                                modifier = Modifier.testTag("accessibility_setup_later_button"),
                            ) {
                                androidx.compose.material3.Text(
                                    text = "Not now",
                                    color = Color(0xFF666666),
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    private fun submitLivePrompt(text: String) {
        chatViewModel.setVoiceListening(false)
        // Automatic dual mode: speaking via Mic or Live mode = spoken voice reply only
        jarvishTts.setSpeakerEnabled(true)
        val localeTag = chatViewModel.uiState.value.voiceLanguage.localeTag
        liveCoordinator.beginStreamTurn(localeTag)
        chatViewModel.handleSpokenQuery(
            transcript = text,
            defaultTitle = getString(R.string.drawer_default_chat_title),
            onPartialStreamChunk = { partialText, emotion ->
                runOnUiThread {
                    liveCoordinator.onStreamChunk(partialText, emotion)
                }
            },
        ) { result, msgId ->
            chatViewModel.setCurrentEmotion(result.emotion)
            chatViewModel.setSpeakingMessageId(msgId)
            when {
                result.playDoneClipOnly -> {
                    liveCoordinator.cancel()
                    voiceLoopController.playDoneClip()
                }
                liveCoordinator.hasSpokenChunks() -> {
                    liveCoordinator.finishStreamTurn(
                        finalText = result.replyText,
                        emotion = result.emotion,
                        finalUtteranceId = "msg_$msgId",
                    )
                }
                else -> {
                    if (result.replyText.isNotBlank()) {
                        voiceLoopController.speakReply(
                            text = result.replyText,
                            localeTag = localeTag,
                            utteranceId = "msg_$msgId",
                            emotion = result.emotion,
                        )
                    } else if (!chatViewModel.uiState.value.liveMuted &&
                        chatViewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE
                    ) {
                        voiceLoopController.bargeInAndListen()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOverlayIntent(intent)
    }

    private fun handleOverlayIntent(intent: Intent?) {
        val action = intent?.getStringExtra(JarvishFloatingOverlayService.EXTRA_OVERLAY_ACTION) ?: return
        intent.removeExtra(JarvishFloatingOverlayService.EXTRA_OVERLAY_ACTION)
        JarvishServiceBridge.requestOverlayAction(action)
    }

    override fun onDestroy() {
        crashAndWakeGuard.stopWakeMonitor()
        liveCoordinator.cancel()
        // Ensure SpeechRecognizer, MediaPlayer, and TextToSpeech are released cleanly
        voiceLoopController.destroy()
        super.onDestroy()
    }
}

@Composable
private fun JarvishRootScreen(
    viewModel: ChatViewModel,
    jarvishTts: JarvishTextToSpeech,
    voiceLoopController: JarvishVoiceLoopController,
    onLivePromptSubmit: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraForOcrTranslate by remember { mutableStateOf(false) }
    var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val defaultChatTitle = stringResource(R.string.drawer_default_chat_title)
    val photoLabel = stringResource(R.string.attachment_photo_label)
    val cameraLabel = stringResource(R.string.attachment_camera_label)
    val ocrLabel = stringResource(R.string.attachment_ocr_label)
    val clipboardSavedMsg = stringResource(R.string.clipboard_saved_msg)
    val clipboardOpenFailedMsg = stringResource(R.string.clipboard_open_failed)
    val fileLabel = stringResource(R.string.attachment_file_label)
    val canvasLabel = stringResource(R.string.attachment_canvas_label)
    val screenLabel = stringResource(R.string.attachment_screen_label)
    val voiceUnavailableMsg = stringResource(R.string.voice_unavailable)
    val voicePermDeniedMsg = stringResource(R.string.voice_permission_denied)
    val cameraPermDeniedMsg = stringResource(R.string.camera_permission_denied)
    val cameraErrorMsg = stringResource(R.string.camera_launch_error)
    val screenShareOnMsg = stringResource(R.string.screen_share_active_msg)
    val screenShareDeniedMsg = stringResource(R.string.screen_share_denied_msg)
    val deepResearchPrefix = stringResource(R.string.deep_research_prefix)
    val historyClearedMsg = stringResource(R.string.settings_history_cleared)
    val overlayPromptMsg = stringResource(R.string.overlay_permission_prompt)
    val overlayEnableAction = stringResource(R.string.overlay_action_enable)
    val testVoiceEn = stringResource(R.string.settings_test_voice_en)
    val testVoiceHi = stringResource(R.string.settings_test_voice_hi)

    val contactsPermDeniedMsg = stringResource(R.string.contacts_permission_denied)
    val isScreenSharingActive by JarvishServiceBridge.isScreenSharing.collectAsStateWithLifecycle()
    val requestedBrightness by JarvishServiceBridge.requestedBrightness.collectAsStateWithLifecycle()

    LaunchedEffect(requestedBrightness) {
        val target = requestedBrightness ?: return@LaunchedEffect
        val activity = context as? Activity ?: return@LaunchedEffect
        val lp = activity.window.attributes
        lp.screenBrightness = target.coerceIn(0.05f, 1.0f)
        activity.window.attributes = lp
    }

    // Keep voice controller language, tuning, auto-listen loop, speaker state, and service bridge synced with UI
    LaunchedEffect(uiState.voiceLanguage) {
        voiceLoopController.setLanguageTag(uiState.voiceLanguage.localeTag)
    }
    LaunchedEffect(uiState.voicePitch, uiState.voiceSpeed) {
        jarvishTts.setVoiceTuning(uiState.voicePitch, uiState.voiceSpeed)
    }
    LaunchedEffect(uiState.autoListenLoop) {
        voiceLoopController.setAutoListenLoopEnabled(uiState.autoListenLoop)
    }
    LaunchedEffect(uiState.liveSpeakerOn) {
        jarvishTts.setSpeakerEnabled(uiState.liveSpeakerOn)
    }
    LaunchedEffect(uiState.liveMuted) {
        JarvishServiceBridge.setMicMuted(uiState.liveMuted)
    }
    LaunchedEffect(isScreenSharingActive) {
        viewModel.setLiveScreenShare(isScreenSharingActive)
    }

    // Receive Mute, Stop Screen Share, and Ask Jarvish actions from Floating Orb or Notification
    DisposableEffect(Unit) {
        JarvishServiceBridge.onMuteToggleRequested = { muted ->
            JarvishServiceBridge.setMicMuted(muted)
            viewModel.setLiveMuted(muted)
            voiceLoopController.setMuted(muted)
        }
        JarvishServiceBridge.onStopScreenShareRequested = {
            viewModel.setLiveScreenShare(false)
        }
        JarvishServiceBridge.onStopCoreRequested = {
            voiceLoopController.stopLoop()
            JarvishServiceBridge.setMicMuted(false)
            viewModel.setLiveMuted(false)
            viewModel.setLiveScreenShare(false)
            if (viewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                viewModel.closeOverlay()
            }
        }
        val crashAndWakeGuard = (context.applicationContext as JarvishApp).crashAndWakeGuard
        JarvishServiceBridge.onVoiceAskRequested = {
            if (crashAndWakeGuard.canRunVoice(context) && voiceLoopController.isRecognitionAvailable()) {
                crashAndWakeGuard.stopWakeMonitor()
                JarvishServiceBridge.setMicMuted(false)
                viewModel.setLiveMuted(false)
                voiceLoopController.setMuted(false)
                voiceLoopController.bargeInAndListen()
            }
        }
        JarvishServiceBridge.onThemeChangeRequested = { darkMode ->
            viewModel.applyVoiceThemeCommand(darkMode)
        }
        JarvishServiceBridge.onClearChatsRequested = {
            voiceLoopController.stopSpeakingOnly()
            viewModel.clearAllConversations()
        }
        JarvishServiceBridge.onVoiceTuningRequested = { pitch, speed, languageTag ->
            viewModel.applyVoiceTuningCommand(pitch, speed, languageTag)
            val state = viewModel.uiState.value
            jarvishTts.setVoiceTuning(pitch ?: state.voicePitch, speed ?: state.voiceSpeed)
        }
        JarvishServiceBridge.onAdvanceModeChangeRequested = { enabled ->
            viewModel.refreshAiReadyStatus(enabled)
        }
        onDispose {
            JarvishServiceBridge.onMuteToggleRequested = null
            JarvishServiceBridge.onStopScreenShareRequested = null
            JarvishServiceBridge.onStopCoreRequested = null
            JarvishServiceBridge.onVoiceAskRequested = null
            JarvishServiceBridge.onContactsPermissionRequested = null
            JarvishServiceBridge.onThemeChangeRequested = null
            JarvishServiceBridge.onClearChatsRequested = null
            JarvishServiceBridge.onVoiceTuningRequested = null
            JarvishServiceBridge.onAdvanceModeChangeRequested = null
        }
    }

    val crashAndWakeGuard = remember {
        (context.applicationContext as JarvishApp).crashAndWakeGuard
    }
    LaunchedEffect(
        uiState.handsFreeWakeEnabled,
        uiState.activeOverlay,
        uiState.liveVoiceState,
        uiState.liveMuted,
        uiState.isVoiceListening,
        uiState.speakingMessageId,
        uiState.permissions.microphoneGranted,
    ) {
        val shouldArmInLive = uiState.handsFreeWakeEnabled &&
            uiState.activeOverlay == ActiveScreenOverlay.LIVE_MODE &&
            uiState.liveVoiceState == LiveVoiceState.IDLE &&
            !uiState.liveMuted &&
            !uiState.isVoiceListening &&
            uiState.speakingMessageId == null &&
            crashAndWakeGuard.canRunVoice(context)
        if (shouldArmInLive) {
            crashAndWakeGuard.startHandsFreeWakeMonitor {
                if (viewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE &&
                    !viewModel.uiState.value.liveMuted
                ) {
                    voiceLoopController.bargeInAndListen()
                }
            }
        } else if (!uiState.handsFreeWakeEnabled || uiState.liveMuted || uiState.isVoiceListening || uiState.speakingMessageId != null) {
            crashAndWakeGuard.stopWakeMonitor()
        }
    }

    val initialRuntimePermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        viewModel.refreshPermissionsAsync(context)
    }

    // Pre-load permissions asynchronously and request standard runtime permissions ONCE in a single popup
    LaunchedEffect(Unit) {
        viewModel.refreshPermissionsAsync(context)
        val missingRuntime = JarvishPermissionChain.getMissingRuntimePermissions(context)
        if (missingRuntime.isNotEmpty() && !JarvishPermissionChain.hasRequestedInitialRuntime(context)) {
            JarvishPermissionChain.markInitialRuntimeRequested(context)
            initialRuntimePermissionsLauncher.launch(missingRuntime)
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                JarvishServiceBridge.setAppInForeground(true)
                // Reclaim single mic ownership smoothly if returning to Jarvish while Screen Share is active
                JarvishCoreService.pauseVoice(context)
                val resumeState = viewModel.uiState.value
                if (resumeState.activeOverlay == ActiveScreenOverlay.LIVE_MODE &&
                    !resumeState.liveMuted &&
                    crashAndWakeGuard.canRunVoice(context)
                ) {
                    voiceLoopController.startLiveSession(
                        languageTag = resumeState.voiceLanguage.localeTag,
                        playWelcomeClip = false,
                    )
                }

                viewModel.refreshPermissionsAsync(context)
                viewModel.refreshClipboardSnippet(context)
                viewModel.refreshMissionMonitor()
                val app = context.applicationContext as JarvishApp
                viewModel.refreshAiReadyStatus(app.geminiBrain.isFirebaseReady())
                crashAndWakeGuard.syncOfflineQueueIfOnline(app.masterOrchestrator)

                // Permanently hide the overlay snackbar as soon as Overlay permission is granted
                if (JarvishPermissionChain.hasOverlayPermission(context)) {
                    val currentBanner = snackbarHostState.currentSnackbarData
                    if (currentBanner?.visuals?.message == overlayPromptMsg) {
                        currentBanner.dismiss()
                    }
                }

                // Auto-advance the 1-tap special role setup chain (Overlay -> Battery -> Accessibility)
                (context as? Activity)?.let { activity ->
                    if (JarvishPermissionChain.isChainActive(activity)) {
                        JarvishPermissionChain.advanceChainOnResume(activity)
                    }
                }
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                JarvishServiceBridge.setAppInForeground(false)
                val pauseState = viewModel.uiState.value
                val sharingOrStarting = JarvishServiceBridge.isScreenSharing.value || pauseState.liveScreenShareActive
                val liveOrSharing = pauseState.activeOverlay == ActiveScreenOverlay.LIVE_MODE || sharingOrStarting
                if ((liveOrSharing || pauseState.isVoiceListening) && crashAndWakeGuard.hasOverlayPermission()) {
                    JarvishInstantOrbService.start(
                        context = context,
                        mode = if (pauseState.liveMuted) "IDLE" else "LISTENING",
                        screenSharing = sharingOrStarting,
                        amplitude = if (pauseState.liveMuted) 0.10f else 0.30f,
                    )
                }
                if (liveOrSharing) {
                    // Always yield Activity SpeechRecognizer in background so Android 12+ doesn't starve the mic
                    voiceLoopController.pauseForHandoff()
                    // Hand off hands-free mic + Screen Vision seamlessly to JarvishCoreService when unmuted
                    // with a brief release delay so Activity's SpeechRecognizer frees the mic HAL first.
                    if (!pauseState.liveMuted &&
                        !JarvishServiceBridge.isMicMuted.value &&
                        crashAndWakeGuard.canRunVoice(context)
                    ) {
                        JarvishCoreService.askVoice(context, handoffDelayMs = 260L)
                    }
                }
                if (!JarvishServiceBridge.isCoreServiceRunning.value) {
                    crashAndWakeGuard.stopWakeMonitor()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(uiState.statusBannerMessage) {
        uiState.statusBannerMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeMessage()
        }
    }

    // Zero-permission Photo Picker
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            val name = SystemPermissionHelper.resolveDisplayName(context, uri, photoLabel)
            viewModel.attachItem(
                PendingAttachment(
                    type = AttachmentType.PHOTO,
                    label = name,
                    uri = uri.toString(),
                ),
            )
        }
    }

    // Real Camera capture launcher (supports normal vision & instant OCR+Translate)
    val cameraCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { saved ->
        val uri = pendingCameraUri
        val forOcrTranslate = pendingCameraForOcrTranslate
        if (saved && uri != null) {
            if (forOcrTranslate) {
                viewModel.runOcrTranslateCapture(
                    uriString = uri.toString(),
                    label = ocrLabel,
                    defaultTitle = defaultChatTitle,
                )
            } else {
                viewModel.attachItem(
                    PendingAttachment(
                        type = AttachmentType.CAMERA,
                        label = cameraLabel,
                        uri = uri.toString(),
                    ),
                )
            }
        }
        pendingCameraUri = null
        pendingCameraForOcrTranslate = false
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.updatePermissions(SystemPermissionHelper.checkAll(context))
        if (granted) {
            runCatching {
                val uri = SystemPermissionHelper.createCameraCaptureUri(context)
                pendingCameraUri = uri
                cameraCaptureLauncher.launch(uri)
            }.onFailure {
                viewModel.showMessage(cameraErrorMsg)
            }
        } else {
            viewModel.showMessage(cameraPermDeniedMsg)
        }
    }

    // SAF File picker (zero broad storage permission)
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = SystemPermissionHelper.resolveDisplayName(context, uri, fileLabel)
            viewModel.attachItem(
                PendingAttachment(
                    type = AttachmentType.FILE,
                    label = name,
                    uri = uri.toString(),
                ),
            )
        }
    }

    // Android 13+ notification permission launcher for persistent FGS notification
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    // Official MediaProjection Screen Share consent dialog -> Foreground Service + Floating Orb
    val screenShareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val resultData = result.data
        if (result.resultCode == Activity.RESULT_OK && resultData != null) {
            // Attach instant floating Cloud Circle Orb FIRST before MediaProjection setup
            val overlayGranted = JarvishPermissionChain.hasOverlayPermission(context)
            val overlayStarted = if (overlayGranted) {
                JarvishInstantOrbService.start(
                    context = context,
                    mode = "LISTENING",
                    screenSharing = true,
                    amplitude = 0.34f,
                )
            } else {
                false
            }
            viewModel.setLiveScreenShare(true)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            // Start compliant MediaProjection Foreground Service ONLY while screen sharing is active
            JarvishScreenCaptureService.start(context, result.resultCode, resultData)

            if (uiState.activeOverlay != ActiveScreenOverlay.LIVE_MODE) {
                viewModel.attachItem(
                    PendingAttachment(
                        type = AttachmentType.SCREEN,
                        label = screenLabel,
                    ),
                )
            }

            JarvishFloatingOverlayService.stop(context)
            if (!overlayGranted) {
                if (snackbarHostState.currentSnackbarData == null) {
                    scope.launch {
                        val action = snackbarHostState.showSnackbar(
                            message = overlayPromptMsg,
                            actionLabel = overlayEnableAction,
                            duration = SnackbarDuration.Long,
                        )
                        if (action == SnackbarResult.ActionPerformed) {
                            val activity = context as? Activity
                            if (activity != null) {
                                JarvishPermissionChain.startSpecialRoleChain(activity)
                            } else {
                                crashAndWakeGuard.canLaunchFloatingOrb()
                            }
                        }
                    }
                }
            } else if (overlayStarted) {
                viewModel.showMessage(screenShareOnMsg)
                (context as? Activity)?.moveTaskToBack(true)
            }
        } else {
            viewModel.setLiveScreenShare(false)
            if (uiState.activeOverlay != ActiveScreenOverlay.LIVE_MODE &&
                !uiState.isVoiceListening &&
                !JarvishServiceBridge.isScreenSharing.value
            ) {
                JarvishInstantOrbService.stop(context)
            }
            viewModel.showMessage(screenShareDeniedMsg)
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            viewModel.showMessage(contactsPermDeniedMsg)
        }
    }
    LaunchedEffect(Unit) {
        JarvishServiceBridge.onContactsPermissionRequested = {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.updatePermissions(SystemPermissionHelper.checkAll(context))
        if (granted) {
            pendingMicAction?.invoke()
        } else {
            viewModel.showMessage(voicePermDeniedMsg)
        }
        pendingMicAction = null
    }

    fun launchCameraFlow(forOcrTranslate: Boolean = false) {
        pendingCameraForOcrTranslate = forOcrTranslate
        val status = SystemPermissionHelper.checkAll(context)
        if (status.cameraGranted) {
            runCatching {
                val uri = SystemPermissionHelper.createCameraCaptureUri(context)
                pendingCameraUri = uri
                cameraCaptureLauncher.launch(uri)
            }.onFailure {
                pendingCameraForOcrTranslate = false
                viewModel.showMessage(cameraErrorMsg)
            }
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == JarvishInstantOrbService.ACTION_ORB_TAPPED) {
                    crashAndWakeGuard.stopWakeMonitor()
                    // Unmute automatically when user taps the orb so it immediately responds
                    JarvishServiceBridge.setMicMuted(false)
                    viewModel.setLiveMuted(false)
                    voiceLoopController.setMuted(false)
                    JarvishInstantOrbService.liveMutedState.value = false
                    JarvishInstantOrbService.liveModeState.value = "LISTENING"
                    if (!JarvishServiceBridge.isAppInForeground.value) {
                        JarvishCoreService.askVoice(context)
                    } else if (crashAndWakeGuard.canRunVoice(context)) {
                        voiceLoopController.bargeInAndListen()
                    } else {
                        jarvishTts.stop()
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(JarvishInstantOrbService.ACTION_ORB_TAPPED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    fun launchScreenShareFlow() {
        // Instant Cloud Orb attach BEFORE awaiting MediaProjection consent callback
        if (crashAndWakeGuard.hasOverlayPermission()) {
            JarvishInstantOrbService.start(
                context = context,
                mode = "LISTENING",
                amplitude = 0.34f,
            )
            JarvishFloatingOverlayService.stop(context)
        }
        if (JarvishServiceBridge.isScreenSharing.value) {
            (context as? Activity)?.moveTaskToBack(true)
            return
        }
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching {
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            screenShareLauncher.launch(captureIntent)
        }.onFailure {
            if (uiState.activeOverlay != ActiveScreenOverlay.LIVE_MODE &&
                !uiState.isVoiceListening &&
                !JarvishServiceBridge.isScreenSharing.value
            ) {
                JarvishInstantOrbService.stop(context)
            }
            viewModel.showMessage(screenShareDeniedMsg)
        }
    }

    val pendingOverlayAction by JarvishServiceBridge.pendingOverlayAction.collectAsStateWithLifecycle()
    LaunchedEffect(pendingOverlayAction) {
        val action = pendingOverlayAction ?: return@LaunchedEffect
        JarvishServiceBridge.consumeOverlayAction()
        when (action) {
            JarvishFloatingOverlayService.OVERLAY_ACTION_CAMERA -> launchCameraFlow()
            JarvishFloatingOverlayService.OVERLAY_ACTION_PHOTOS -> {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }
            JarvishFloatingOverlayService.OVERLAY_ACTION_SCREEN_SHARE -> launchScreenShareFlow()
        }
    }

    fun toggleBottomBarVoiceInput() {
        if (uiState.isVoiceListening) {
            voiceLoopController.stopSingleDictation()
            viewModel.setVoiceListening(false)
            if (uiState.activeOverlay != ActiveScreenOverlay.LIVE_MODE &&
                !JarvishServiceBridge.isScreenSharing.value
            ) {
                JarvishInstantOrbService.stop(context)
            }
            return
        }
        val start = {
            if (voiceLoopController.isRecognitionAvailable()) {
                crashAndWakeGuard.stopWakeMonitor()
                // Show cloud circle IMMEDIATELY (frame 1, < 1s) when turning Mic ON
                if (crashAndWakeGuard.hasOverlayPermission()) {
                    JarvishInstantOrbService.start(
                        context = context,
                        mode = "LISTENING",
                        amplitude = 0.34f,
                    )
                    JarvishFloatingOverlayService.stop(context)
                }
                viewModel.setVoiceListening(true)
                voiceLoopController.startSingleDictation(uiState.voiceLanguage.localeTag)
            } else {
                viewModel.setVoiceListening(false)
                if (!JarvishServiceBridge.isScreenSharing.value) {
                    JarvishInstantOrbService.stop(context)
                }
                viewModel.showMessage(voiceUnavailableMsg)
            }
        }
        if (crashAndWakeGuard.canRunVoice(context)) {
            start()
        } else {
            pendingMicAction = start
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun launchLiveMode() {
        crashAndWakeGuard.stopWakeMonitor()
        voiceLoopController.stopSingleDictation()
        viewModel.setVoiceListening(false)
        // Instant Cloud Circle launch directly on screen (frame 1, zero loading screen)
        viewModel.openOverlay(ActiveScreenOverlay.LIVE_MODE)

        // Immediately attach the floating Cloud Circle Orb on WindowManager before SpeechRecognizer callbacks
        if (crashAndWakeGuard.hasOverlayPermission()) {
            JarvishInstantOrbService.start(
                context = context,
                mode = "LISTENING",
                amplitude = 0.34f,
            )
            JarvishFloatingOverlayService.stop(context)
        }

        val startLoop = {
            JarvishServiceBridge.setMicMuted(false)
            viewModel.setLiveMuted(false)
            voiceLoopController.setMuted(false)
            voiceLoopController.startLiveSession(
                languageTag = uiState.voiceLanguage.localeTag,
                playWelcomeClip = false,
            )
        }
        if (crashAndWakeGuard.canRunVoice(context)) {
            startLoop()
        } else {
            pendingMicAction = startLoop
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = uiState.activeOverlay == ActiveScreenOverlay.NONE,
        drawerContent = {
            JarvishDrawerContent(
                conversations = uiState.filteredConversations,
                activeConversationId = uiState.activeConversationId,
                searchQuery = uiState.searchQuery,
                onSearchQueryChanged = viewModel::onSearchQueryChanged,
                onNewChatClick = {
                    voiceLoopController.stopSpeakingOnly()
                    viewModel.startNewChat()
                    scope.launch {
                        drawerState.animateTo(
                            targetValue = DrawerValue.Closed,
                            anim = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        )
                    }
                },
                onConversationClick = { id ->
                    voiceLoopController.stopSpeakingOnly()
                    viewModel.selectConversation(id)
                    scope.launch {
                        drawerState.animateTo(
                            targetValue = DrawerValue.Closed,
                            anim = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        )
                    }
                },
                onDeleteConversation = viewModel::deleteConversation,
                onSettingsClick = {
                    viewModel.refreshPermissionsAsync(context)
                    scope.launch {
                        drawerState.animateTo(
                            targetValue = DrawerValue.Closed,
                            anim = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        )
                        viewModel.openOverlay(ActiveScreenOverlay.SETTINGS)
                    }
                },
            )
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(JarvishHudColors.background),
        ) {
            Scaffold(
                containerColor = JarvishHudColors.background,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    JarvishTopBar(
                        isHudDarkMode = uiState.isHudDarkMode,
                        isAiReady = uiState.isAiReady,
                        onToggleTheme = viewModel::toggleHudDarkMode,
                        onMenuClick = {
                            scope.launch {
                                drawerState.animateTo(
                                    targetValue = DrawerValue.Open,
                                    anim = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                )
                            }
                        },
                        onNewChatClick = {
                            voiceLoopController.stopSpeakingOnly()
                            viewModel.startNewChat()
                        },
                    )
                },
                bottomBar = {
                    JarvishFloatingInputBar(
                        inputText = uiState.inputText,
                        pendingAttachment = uiState.pendingAttachment,
                        isListening = uiState.isVoiceListening,
                        micLevel = uiState.liveMicLevel,
                        isAutoPilotMode = uiState.operatingMode ==
                            JarvishServiceBridge.JarvishOperatingMode.AUTOPILOT,
                        onInputChanged = viewModel::onInputChanged,
                        onAttachmentClick = { viewModel.openSheet(ActiveModalSheet.ATTACHMENTS) },
                        onRemoveAttachment = viewModel::clearPendingAttachment,
                        onMicClick = { toggleBottomBarVoiceInput() },
                        onLiveModeClick = { launchLiveMode() },
                        onSendClick = {
                            // Automatic dual mode: typing in text box = silent text reply only
                            viewModel.sendTextMessage(
                                defaultTitle = defaultChatTitle,
                            )
                        },
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .background(JarvishHudColors.background),
                ) {
                    com.example.ui.components.JarvishModeAndSpeedBar(
                        operatingMode = uiState.operatingMode,
                        speedMultiplier = uiState.autoPilotSpeed,
                        autoPilotState = uiState.autoPilotState,
                        onSelectMode = viewModel::setOperatingMode,
                        onSelectSpeed = viewModel::setAutoPilotSpeed,
                        onTogglePause = viewModel::toggleAutoPilotPause,
                        onStop = viewModel::stopAutoPilot,
                    )
                    SmartClipboardBanner(
                        snippet = uiState.clipboardSnippet,
                        onOpenLink = { snippet ->
                            val url = snippet.extractedUrl
                            if (url != null && JarvishClipboardHelper.openUrl(context, url)) {
                                viewModel.dismissClipboardSnippet(snippet)
                            } else {
                                viewModel.showMessage(clipboardOpenFailedMsg)
                            }
                        },
                        onSummarize = { snippet ->
                            viewModel.summarizeClipboardSnippet(snippet, defaultChatTitle)
                        },
                        onSaveToMemory = { snippet ->
                            viewModel.saveClipboardToMemory(snippet, clipboardSavedMsg)
                        },
                        onDismiss = viewModel::dismissClipboardSnippet,
                    )
                    if (uiState.activeMessages.isEmpty()) {
                        JarvishEmptyHomeState(
                            micLevel = uiState.liveMicLevel,
                            isListening = uiState.isVoiceListening,
                            onCoreClick = { launchLiveMode() },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        JarvishMessageList(
                            messages = uiState.activeMessages,
                            speakingMessageId = uiState.speakingMessageId,
                            isProcessingReply = uiState.isProcessingReply,
                            onReadAloudClick = { message ->
                                if (uiState.speakingMessageId == message.id) {
                                    voiceLoopController.stopSpeakingOnly()
                                    viewModel.setSpeakingMessageId(null)
                                } else {
                                    jarvishTts.setSpeakerEnabled(true)
                                    viewModel.setSpeakingMessageId(message.id)
                                    voiceLoopController.speakReply(
                                        text = message.content,
                                        localeTag = uiState.voiceLanguage.localeTag,
                                        utteranceId = "msg_${message.id}",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            // Attachment Bottom Sheet (+ Button)
            if (uiState.activeSheet == ActiveModalSheet.ATTACHMENTS) {
                AttachmentBottomSheet(
                    onDismiss = viewModel::closeSheet,
                    onPhotosClick = {
                        viewModel.closeSheet()
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onCameraClick = {
                        viewModel.closeSheet()
                        launchCameraFlow()
                    },
                    onScreenShareClick = {
                        viewModel.closeSheet()
                        launchScreenShareFlow()
                    },
                    onFilesClick = {
                        viewModel.closeSheet()
                        filePickerLauncher.launch(arrayOf("*/*"))
                    },
                    onScanTranslateClick = {
                        viewModel.closeSheet()
                        launchCameraFlow(forOcrTranslate = true)
                    },
                    onCodeCanvasClick = {
                        viewModel.openOverlay(ActiveScreenOverlay.CODE_CANVAS)
                    },
                    onDeepResearchClick = {
                        viewModel.closeSheet()
                        val existing = uiState.inputText.trim()
                        if (existing.isNotEmpty()) {
                            viewModel.onInputChanged("$deepResearchPrefix$existing")
                            viewModel.sendTextMessage(defaultTitle = defaultChatTitle)
                        } else {
                            viewModel.onInputChanged(deepResearchPrefix)
                        }
                    },
                    onDeviceControlClick = {
                        viewModel.refreshPermissionsAsync(context) {
                            viewModel.openSheet(ActiveModalSheet.DEVICE_CONTROL)
                        }
                    },
                )
            }

            // Screen 4: Compact Live Mode `+` Bottom Sheet (Camera, Screen share, Photos)
            if (uiState.activeSheet == ActiveModalSheet.LIVE_ATTACHMENTS) {
                LiveAttachmentBottomSheet(
                    onDismiss = viewModel::closeSheet,
                    onCameraClick = {
                        viewModel.closeSheet()
                        launchCameraFlow()
                    },
                    onScreenShareClick = {
                        viewModel.closeSheet()
                        launchScreenShareFlow()
                    },
                    onPhotosClick = {
                        viewModel.closeSheet()
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                )
            }

            // Device Control Sheet (Accessibility & Overlay quick toggles)
            if (uiState.activeSheet == ActiveModalSheet.DEVICE_CONTROL) {
                DeviceControlBottomSheet(
                    permissions = uiState.permissions,
                    onDismiss = viewModel::closeSheet,
                    onOpenAccessibilitySettings = {
                        SystemPermissionHelper.openAccessibilitySettings(context)
                    },
                    onOpenOverlaySettings = {
                        SystemPermissionHelper.openOverlaySettings(context)
                    },
                    onOpenNotificationSettings = {
                        SystemPermissionHelper.openNotificationListenerSettings(context)
                    },
                )
            }

            // Instant frame-1 Cloud Circle fallback while mic/screen share is ON
            // (yields immediately once WindowManager floating orb attaches so there is never a duplicate)
            val isSystemOrbAttached by JarvishInstantOrbService.isOrbAttachedState
            val showInAppInstantOrb = (uiState.isVoiceListening || uiState.liveScreenShareActive) &&
                uiState.activeOverlay != ActiveScreenOverlay.LIVE_MODE &&
                !isSystemOrbAttached
            if (showInAppInstantOrb) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 64.dp, end = 12.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { launchLiveMode() },
                        )
                        .testTag("instant_in_app_cloud_orb"),
                ) {
                    GeminiReactiveCloudOrb(
                        mode = if (uiState.liveMuted) "IDLE" else "LISTENING",
                        voiceAmplitude = maxOf(uiState.liveMicLevel, 0.30f),
                        orbSize = 82.dp,
                        emotion = uiState.currentEmotion,
                        isMuted = uiState.liveMuted,
                        isScreenSharing = uiState.liveScreenShareActive,
                        enableGestures = false,
                        contentDescriptionText = stringResource(R.string.cd_jarvish_core),
                    )
                }
            }

            // Live Holographic Voice Mode Overlay (instant cloud circle appearance < 0.1s)
            val overlayFade = tween<Float>(durationMillis = 180, easing = FastOutSlowInEasing)
            val overlaySlide = tween<IntOffset>(durationMillis = 180, easing = FastOutSlowInEasing)
            val liveInstantFade = tween<Float>(durationMillis = 80, easing = FastOutSlowInEasing)
            AnimatedVisibility(
                visible = uiState.activeOverlay == ActiveScreenOverlay.LIVE_MODE,
                enter = fadeIn(liveInstantFade),
                exit = fadeOut(overlayFade),
            ) {
                LiveModeOverlay(
                    voiceState = uiState.liveVoiceState,
                    micLevel = uiState.liveMicLevel,
                    muted = uiState.liveMuted,
                    speakerOn = uiState.liveSpeakerOn,
                    screenShareActive = uiState.liveScreenShareActive,
                    transcript = uiState.liveTranscript,
                    currentEmotion = uiState.currentEmotion,
                    voiceLanguage = uiState.voiceLanguage,
                    onMenuClick = {
                        scope.launch {
                            drawerState.animateTo(
                                targetValue = DrawerValue.Open,
                                anim = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                            )
                        }
                    },
                    onOpenLiveSheet = {
                        viewModel.openSheet(ActiveModalSheet.LIVE_ATTACHMENTS)
                    },
                    onOpenSettings = {
                        viewModel.refreshPermissionsAsync(context)
                        viewModel.openOverlay(ActiveScreenOverlay.SETTINGS)
                    },
                    onOpenDeviceControl = {
                        viewModel.refreshPermissionsAsync(context) {
                            viewModel.openSheet(ActiveModalSheet.DEVICE_CONTROL)
                        }
                    },
                    onToggleLanguage = {
                        val nextLang = if (uiState.voiceLanguage == VoiceLanguage.HINDI) {
                            VoiceLanguage.ENGLISH
                        } else {
                            VoiceLanguage.HINDI
                        }
                        viewModel.setVoiceLanguage(nextLang)
                    },
                    onQuickPromptSend = { promptText ->
                        onLivePromptSubmit(promptText)
                    },
                    onCoreTap = {
                        // Instant unmute + barge-in: tapping the core always wakes mic & stops TTS immediately
                        crashAndWakeGuard.stopWakeMonitor()
                        if (uiState.liveMuted || JarvishServiceBridge.isMicMuted.value) {
                            JarvishServiceBridge.setMicMuted(false)
                            viewModel.setLiveMuted(false)
                            voiceLoopController.setMuted(false)
                            JarvishInstantOrbService.liveMutedState.value = false
                        }
                        if (crashAndWakeGuard.canRunVoice(context)) {
                            voiceLoopController.bargeInAndListen()
                        } else {
                            jarvishTts.stop()
                            pendingMicAction = {
                                JarvishServiceBridge.setMicMuted(false)
                                viewModel.setLiveMuted(false)
                                voiceLoopController.setMuted(false)
                                voiceLoopController.bargeInAndListen()
                            }
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onToggleMute = {
                        val willMute = !uiState.liveMuted
                        // Update bridge synchronously before pausing SpeechRecognizer so services stay alive in muted state.
                        JarvishServiceBridge.setMicMuted(willMute)
                        viewModel.setLiveMuted(willMute)
                        voiceLoopController.setMuted(willMute)
                        JarvishInstantOrbService.liveMutedState.value = willMute
                        if (!willMute && !jarvishTts.isSpeaking()) {
                            JarvishInstantOrbService.liveModeState.value = "LISTENING"
                            JarvishInstantOrbService.liveAmplitude.floatValue = 0.30f
                        }
                    },
                    onToggleScreenShare = {
                        if (uiState.liveScreenShareActive) {
                            JarvishScreenCaptureService.stop(context)
                            JarvishFloatingOverlayService.stop(context)
                            JarvishInstantOrbService.stop(context)
                            viewModel.setLiveScreenShare(false)
                        } else {
                            launchScreenShareFlow()
                        }
                    },
                    onToggleSpeaker = viewModel::toggleLiveSpeaker,
                    onEndCall = {
                        voiceLoopController.stopLoop()
                        JarvishServiceBridge.setMicMuted(false)
                        viewModel.setLiveMuted(false)
                        if (uiState.liveScreenShareActive) {
                            JarvishScreenCaptureService.stop(context)
                        }
                        JarvishFloatingOverlayService.stop(context)
                        JarvishInstantOrbService.stop(context)
                        JarvishCoreService.stop(context)
                        viewModel.setLiveScreenShare(false)
                        viewModel.closeOverlay()
                    },
                )
            }

            // Code & Canvas Side-by-Side Viewer Overlay
            AnimatedVisibility(
                visible = uiState.activeOverlay == ActiveScreenOverlay.CODE_CANVAS,
                enter = fadeIn(overlayFade) + slideInVertically(overlaySlide) { it / 10 },
                exit = fadeOut(overlayFade) + slideOutVertically(overlaySlide) { it / 10 },
            ) {
                CodeCanvasOverlay(
                    content = uiState.canvasContent,
                    viewMode = uiState.canvasViewMode,
                    onContentChanged = viewModel::updateCanvasContent,
                    onViewModeChanged = viewModel::setCanvasViewMode,
                    onSendToChat = { viewModel.sendCanvasToChat(canvasLabel) },
                    onCopied = { msg -> viewModel.showMessage(msg) },
                    onClose = viewModel::closeOverlay,
                )
            }

            // Live Project & Mission Monitor (replaces manual Settings controls)
            AnimatedVisibility(
                visible = uiState.activeOverlay == ActiveScreenOverlay.SETTINGS,
                enter = fadeIn(overlayFade) + slideInVertically(overlaySlide) { it / 10 },
                exit = fadeOut(overlayFade) + slideOutVertically(overlaySlide) { it / 10 },
            ) {
                LaunchedEffect(uiState.activeOverlay) {
                    if (uiState.activeOverlay == ActiveScreenOverlay.SETTINGS) {
                        viewModel.refreshMissionMonitor()
                        viewModel.refreshPermissionsAsync(context)
                    }
                }

                SettingsOverlay(
                    activeTitle = uiState.missionActiveTitle,
                    activeStage = uiState.missionActiveStage,
                    activeProgress = uiState.missionActiveProgress,
                    activeFailed = uiState.missionActiveFailed,
                    isMissionBusy = uiState.isMissionBusy,
                    projects = uiState.missionProjects,
                    permissions = uiState.permissions,
                    cloudServerEndpoint = uiState.cloudServerEndpoint,
                    serverStatusMessage = uiState.factoryStatusMessage ?: uiState.serverStatusMessage,
                    serverStatusOk = uiState.factoryStatusOk || uiState.serverStatusOk,
                    isCheckingFactory = uiState.isCheckingFactory,
                    isPollingFactory = uiState.isPollingFactory,
                    onRefreshMission = {
                        viewModel.refreshMissionMonitor()
                        if (!uiState.cloudServerEndpoint.isNullOrBlank()) {
                            viewModel.checkAppFactoryStatus()
                        }
                    },
                    onToggleAutoPoll = { viewModel.toggleFactoryAutoPoll(context) },
                    onRequestMicrophone = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onOpenOverlaySettings = {
                        SystemPermissionHelper.openOverlaySettings(context)
                    },
                    onOpenAccessibilitySettings = {
                        SystemPermissionHelper.openAccessibilitySettings(context)
                    },
                    onClose = viewModel::closeOverlay,
                )
            }
        }
    }
}
