package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.example.ui.components.JarvishTelemetryStrip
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
                    JarvishServiceBridge.setVoiceAmplitude(0.35f)
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.LISTENING)
                    } else {
                        chatViewModel.setVoiceListening(true)
                    }
                }

                override fun onRmsLevelChanged(level: Float) {
                    chatViewModel.updateLiveMicLevel(level)
                    JarvishServiceBridge.setVoiceAmplitude(level)
                }

                override fun onPartialTranscript(text: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.75f)
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.onLivePartialTranscript(text)
                    } else {
                        chatViewModel.setDictationTranscript(text)
                    }
                }

                override fun onFinalTranscript(text: String) {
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
                                voiceLoopController.speakReply(
                                    text = result.replyText,
                                    localeTag = localeTag,
                                    utteranceId = "msg_$msgId",
                                    emotion = result.emotion,
                                )
                            }
                        }
                    }
                }

                override fun onSpeakingStarted(utteranceId: String) {
                    crashAndWakeGuard.stopWakeMonitor()
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.55f)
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
                    JarvishServiceBridge.setVoiceAmplitude(0f)
                    chatViewModel.setSpeakingMessageId(null)
                    val state = chatViewModel.uiState.value
                    if (state.activeOverlay == ActiveScreenOverlay.LIVE_MODE && state.liveMuted) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.IDLE)
                    }
                }

                override fun onError(errorMessage: String?) {
                    JarvishServiceBridge.setVoiceActive(false)
                    chatViewModel.updateLiveMicLevel(0f)
                    chatViewModel.setVoiceListening(false)
                    if (!errorMessage.isNullOrBlank()) {
                        chatViewModel.showMessage(errorMessage)
                    }
                }

                override fun onIdle() {
                    JarvishServiceBridge.setVoiceActive(false)
                    chatViewModel.updateLiveMicLevel(0f)
                    chatViewModel.setVoiceListening(false)
                    chatViewModel.setSpeakingMessageId(null)
                    if (chatViewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                        chatViewModel.setLiveVoiceState(LiveVoiceState.IDLE)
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
                JarvishRootScreen(
                    viewModel = chatViewModel,
                    jarvishTts = jarvishTts,
                    voiceLoopController = voiceLoopController,
                )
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
            if (viewModel.uiState.value.liveMuted != muted) {
                viewModel.toggleLiveMute()
            }
            voiceLoopController.setMuted(muted)
        }
        JarvishServiceBridge.onStopScreenShareRequested = {
            viewModel.setLiveScreenShare(false)
        }
        JarvishServiceBridge.onStopCoreRequested = {
            voiceLoopController.stopLoop()
            viewModel.setLiveScreenShare(false)
            if (viewModel.uiState.value.activeOverlay == ActiveScreenOverlay.LIVE_MODE) {
                viewModel.closeOverlay()
            }
        }
        val crashAndWakeGuard = (context.applicationContext as JarvishApp).crashAndWakeGuard
        JarvishServiceBridge.onVoiceAskRequested = {
            if (crashAndWakeGuard.canRunVoice(context) && voiceLoopController.isRecognitionAvailable()) {
                crashAndWakeGuard.stopWakeMonitor()
                voiceLoopController.setMuted(false)
                voiceLoopController.bargeInAndListen()
            }
        }
        onDispose {
            JarvishServiceBridge.onMuteToggleRequested = null
            JarvishServiceBridge.onStopScreenShareRequested = null
            JarvishServiceBridge.onStopCoreRequested = null
            JarvishServiceBridge.onVoiceAskRequested = null
            JarvishServiceBridge.onContactsPermissionRequested = null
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

    // Pre-load and refresh permission statuses asynchronously on Dispatchers.IO so opening Settings has zero jank
    LaunchedEffect(Unit) {
        viewModel.refreshPermissionsAsync(context)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                JarvishServiceBridge.setAppInForeground(true)
                viewModel.refreshPermissionsAsync(context)
                viewModel.refreshClipboardSnippet(context)
                val app = context.applicationContext as JarvishApp
                viewModel.refreshAiReadyStatus(app.geminiBrain.isFirebaseReady())
                crashAndWakeGuard.syncOfflineQueueIfOnline(app.masterOrchestrator)
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                JarvishServiceBridge.setAppInForeground(false)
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            // Start compliant MediaProjection Foreground Service ONLY while screen sharing is active
            JarvishScreenCaptureService.start(context, result.resultCode, resultData)
            viewModel.setLiveScreenShare(true)

            if (uiState.activeOverlay != ActiveScreenOverlay.LIVE_MODE) {
                viewModel.attachItem(
                    PendingAttachment(
                        type = AttachmentType.SCREEN,
                        label = screenLabel,
                    ),
                )
            }

            // Start draggable glowing cyan floating orb over external apps (crash-guarded)
            val overlayStarted = if (crashAndWakeGuard.hasOverlayPermission()) {
                JarvishFloatingOverlayService.start(context)
            } else {
                false
            }
            if (!overlayStarted) {
                scope.launch {
                    val action = snackbarHostState.showSnackbar(
                        message = overlayPromptMsg,
                        actionLabel = overlayEnableAction,
                        duration = SnackbarDuration.Long,
                    )
                    if (action == SnackbarResult.ActionPerformed) {
                        crashAndWakeGuard.canLaunchFloatingOrb()
                    }
                }
            } else {
                viewModel.showMessage(screenShareOnMsg)
            }
        } else {
            viewModel.setLiveScreenShare(false)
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

    fun launchScreenShareFlow() {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching {
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            screenShareLauncher.launch(captureIntent)
        }.onFailure {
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
            return
        }
        val start = {
            if (voiceLoopController.isRecognitionAvailable()) {
                crashAndWakeGuard.stopWakeMonitor()
                viewModel.setVoiceListening(true)
                voiceLoopController.startSingleDictation(uiState.voiceLanguage.localeTag)
            } else {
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
        // Instant Cloud Circle launch directly on screen (zero loading screen)
        viewModel.openOverlay(ActiveScreenOverlay.LIVE_MODE)

        // Also show the free-draggable floating Cloud Circle bubble when overlay permission is granted
        if (crashAndWakeGuard.hasOverlayPermission() && !JarvishServiceBridge.isOverlayVisible.value) {
            JarvishFloatingOverlayService.start(context)
        }

        val startLoop = {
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
                    JarvishTelemetryStrip(
                        isListening = uiState.isVoiceListening,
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

            // Live Holographic Voice Mode Overlay (Continuous popup-free Speech-to-Speech loop)
            val overlayFade = tween<Float>(durationMillis = 220, easing = FastOutSlowInEasing)
            val overlaySlide = tween<IntOffset>(durationMillis = 220, easing = FastOutSlowInEasing)
            AnimatedVisibility(
                visible = uiState.activeOverlay == ActiveScreenOverlay.LIVE_MODE,
                enter = fadeIn(overlayFade) + slideInVertically(overlaySlide) { it / 10 },
                exit = fadeOut(overlayFade) + slideOutVertically(overlaySlide) { it / 10 },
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
                        viewModel.handleSpokenQuery(
                            transcript = promptText,
                            defaultTitle = defaultChatTitle,
                        ) { result, msgId ->
                            viewModel.setSpeakingMessageId(msgId)
                            voiceLoopController.speakReply(
                                text = result.replyText,
                                localeTag = uiState.voiceLanguage.localeTag,
                                utteranceId = "msg_$msgId",
                            )
                        }
                    },
                    onCoreTap = {
                        // Instant barge-in: tapping the star core stops TTS/wake monitor and listens immediately
                        crashAndWakeGuard.stopWakeMonitor()
                        if (crashAndWakeGuard.canRunVoice(context)) {
                            voiceLoopController.bargeInAndListen()
                        } else {
                            jarvishTts.stop()
                            pendingMicAction = { voiceLoopController.bargeInAndListen() }
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onToggleMute = {
                        val willMute = !uiState.liveMuted
                        viewModel.toggleLiveMute()
                        voiceLoopController.setMuted(willMute)
                    },
                    onToggleScreenShare = {
                        if (uiState.liveScreenShareActive) {
                            JarvishScreenCaptureService.stop(context)
                            JarvishFloatingOverlayService.stop(context)
                            viewModel.setLiveScreenShare(false)
                        } else {
                            launchScreenShareFlow()
                        }
                    },
                    onToggleSpeaker = viewModel::toggleLiveSpeaker,
                    onEndCall = {
                        voiceLoopController.stopLoop()
                        if (uiState.liveScreenShareActive) {
                            JarvishScreenCaptureService.stop(context)
                        }
                        JarvishFloatingOverlayService.stop(context)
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

            // Settings Overlay (Hindi/English Voice Language, Tuning & Permissions)
            AnimatedVisibility(
                visible = uiState.activeOverlay == ActiveScreenOverlay.SETTINGS,
                enter = fadeIn(overlayFade) + slideInVertically(overlaySlide) { it / 10 },
                exit = fadeOut(overlayFade) + slideOutVertically(overlaySlide) { it / 10 },
            ) {
                val app = remember(context) { context.applicationContext as JarvishApp }
                val biometricVault = remember(app) { app.biometricVault }
                var vaultUnlocked by remember { mutableStateOf(false) }
                var vaultLabels by remember { mutableStateOf(biometricVault.listLabels()) }
                var vaultStatusMessage by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(uiState.activeOverlay) {
                    if (uiState.activeOverlay == ActiveScreenOverlay.SETTINGS) {
                        vaultLabels = biometricVault.listLabels()
                    } else {
                        vaultUnlocked = false
                        vaultStatusMessage = null
                    }
                }

                SettingsOverlay(
                    isHudDarkMode = uiState.isHudDarkMode,
                    voiceLanguage = uiState.voiceLanguage,
                    autoListenLoop = uiState.autoListenLoop,
                    handsFreeWakeEnabled = uiState.handsFreeWakeEnabled,
                    voicePitch = uiState.voicePitch,
                    voiceSpeed = uiState.voiceSpeed,
                    speakInTextMode = uiState.speakInTextMode,
                    permissions = uiState.permissions,
                    conversationCount = uiState.conversations.size,
                    serverUrl = uiState.serverUrl,
                    serverToken = uiState.serverToken,
                    isTestingServer = uiState.isTestingServer,
                    serverStatusMessage = uiState.serverStatusMessage,
                    serverStatusOk = uiState.serverStatusOk,
                    learnedSkills = uiState.learnedSkills,
                    macros = uiState.macros,
                    onSelectHudDarkMode = viewModel::setHudDarkMode,
                    onSelectVoiceLanguage = viewModel::setVoiceLanguage,
                    onToggleAutoListen = viewModel::setAutoListenLoop,
                    onToggleHandsFreeWake = viewModel::setHandsFreeWakeEnabled,
                    onPitchChange = viewModel::setVoicePitch,
                    onSpeedChange = viewModel::setVoiceSpeed,
                    onToggleSpeakInTextMode = viewModel::setSpeakInTextMode,
                    onResetVoiceTuning = viewModel::resetVoiceTuningDefaults,
                    onTestVoice = {
                        jarvishTts.setSpeakerEnabled(true)
                        jarvishTts.setVoiceTuning(uiState.voicePitch, uiState.voiceSpeed)
                        val sample = if (uiState.voiceLanguage == VoiceLanguage.HINDI) {
                            testVoiceHi
                        } else {
                            testVoiceEn
                        }
                        jarvishTts.speak(
                            text = sample,
                            preferredLocaleTag = uiState.voiceLanguage.localeTag,
                            utteranceId = "settings_test_voice",
                        )
                    },
                    onServerUrlChange = viewModel::setServerUrl,
                    onServerTokenChange = viewModel::setServerToken,
                    onTestServerConnection = viewModel::testServerConnection,
                    windowsPcUrl = uiState.windowsPcUrl,
                    isTestingPcLink = uiState.isTestingPcLink,
                    pcLinkStatusMessage = uiState.pcLinkStatusMessage,
                    pcLinkStatusOk = uiState.pcLinkStatusOk,
                    onWindowsPcUrlChange = viewModel::setWindowsPcUrl,
                    onTestPcLink = viewModel::testWindowsPcConnection,
                    appFactoryUrl = uiState.appFactoryUrl,
                    factoryLastJobId = uiState.factoryLastJobId,
                    factoryStatusMessage = uiState.factoryStatusMessage,
                    factoryStatusOk = uiState.factoryStatusOk,
                    isCheckingFactory = uiState.isCheckingFactory,
                    isPollingFactory = uiState.isPollingFactory,
                    onAppFactoryUrlChange = viewModel::setAppFactoryUrl,
                    onCheckFactoryStatus = viewModel::checkAppFactoryStatus,
                    onToggleFactoryAutoPoll = { viewModel.toggleFactoryAutoPoll(context) },
                    onAddLearnedSkill = viewModel::addLearnedSkill,
                    onDeleteLearnedSkill = viewModel::deleteLearnedSkill,
                    onClearAllLearnedSkills = viewModel::clearAllLearnedSkills,
                    onAddStartWorkPreset = viewModel::addStartWorkMacroPreset,
                    onAddGamingPreset = viewModel::addGamingSetupMacroPreset,
                    onRunMacro = viewModel::runMacro,
                    onDeleteMacro = viewModel::deleteMacro,
                    onCreateStarterCode = viewModel::createWorkspaceStarterCode,
                    onRequestMicrophone = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onRequestCamera = {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onOpenAccessibilitySettings = {
                        SystemPermissionHelper.openAccessibilitySettings(context)
                    },
                    onOpenOverlaySettings = {
                        SystemPermissionHelper.openOverlaySettings(context)
                    },
                    onOpenBatterySettings = {
                        SystemPermissionHelper.openBatteryOptimizationSettings(context)
                    },
                    onOpenNotificationSettings = {
                        SystemPermissionHelper.openNotificationListenerSettings(context)
                    },
                    onClearHistory = {
                        voiceLoopController.stopSpeakingOnly()
                        viewModel.clearAllConversations()
                        viewModel.showMessage(historyClearedMsg)
                    },
                    onClose = {
                        vaultUnlocked = false
                        vaultStatusMessage = null
                        viewModel.closeOverlay()
                    },
                    vaultUnlocked = vaultUnlocked,
                    vaultLabels = vaultLabels,
                    vaultStatusMessage = vaultStatusMessage,
                    onUnlockVault = {
                        val activity = context as? Activity
                        if (activity == null) {
                            vaultStatusMessage = "Unable to launch biometric prompt."
                        } else {
                            biometricVault.authenticate(
                                activity = activity,
                                onSuccess = {
                                    vaultUnlocked = true
                                    vaultLabels = biometricVault.listLabels()
                                    vaultStatusMessage = null
                                },
                                onError = { msg ->
                                    vaultUnlocked = false
                                    vaultStatusMessage = msg
                                },
                            )
                        }
                    },
                    onLockVault = {
                        vaultUnlocked = false
                        vaultStatusMessage = null
                    },
                    onSaveVaultEntry = { label, value ->
                        val saved = biometricVault.saveSecret(label, value)
                        if (saved) {
                            vaultLabels = biometricVault.listLabels()
                            vaultStatusMessage = "Saved securely on device."
                        } else {
                            vaultStatusMessage = "Unable to save entry. Check label and value."
                        }
                        saved
                    },
                    onReadVaultEntry = { label ->
                        if (vaultUnlocked) biometricVault.readSecret(label) else null
                    },
                    onDeleteVaultEntry = { label ->
                        biometricVault.deleteSecret(label)
                        vaultLabels = biometricVault.listLabels()
                    },
                )
            }
        }
    }
}
