package com.example.services

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared in-process state bridge synchronizing Screen Capture, Floating Orb overlay controls,
 * and MainActivity / ChatViewModel without broadcast boilerplate.
 */
object JarvishServiceBridge {
    private val _isScreenSharing = MutableStateFlow(false)
    val isScreenSharing: StateFlow<Boolean> = _isScreenSharing.asStateFlow()

    private val _isOverlayVisible = MutableStateFlow(false)
    val isOverlayVisible: StateFlow<Boolean> = _isOverlayVisible.asStateFlow()

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _overlayPassThrough = MutableStateFlow(false)
    val overlayPassThrough: StateFlow<Boolean> = _overlayPassThrough.asStateFlow()

    fun setOverlayPassThrough(enabled: Boolean) {
        _overlayPassThrough.value = enabled
    }

    private val _latestFrameJpeg = MutableStateFlow<ByteArray?>(null)
    val latestFrameJpeg: StateFlow<ByteArray?> = _latestFrameJpeg.asStateFlow()

    private val _lastFrameTimestamp = MutableStateFlow(0L)
    val lastFrameTimestamp: StateFlow<Long> = _lastFrameTimestamp.asStateFlow()

    private val _isCoreServiceRunning = MutableStateFlow(false)
    val isCoreServiceRunning: StateFlow<Boolean> = _isCoreServiceRunning.asStateFlow()

    private val _pendingOverlayAction = MutableStateFlow<String?>(null)
    val pendingOverlayAction: StateFlow<String?> = _pendingOverlayAction.asStateFlow()

    private val _voiceAmplitude = MutableStateFlow(0f)
    val voiceAmplitude: StateFlow<Float> = _voiceAmplitude.asStateFlow()

    private val _isVoiceActive = MutableStateFlow(false)
    val isVoiceActive: StateFlow<Boolean> = _isVoiceActive.asStateFlow()

    private val _liveEmotion = MutableStateFlow("NEUTRAL")
    val liveEmotion: StateFlow<String> = _liveEmotion.asStateFlow()

    fun setLiveEmotion(emotion: String) {
        _liveEmotion.value = emotion.trim().uppercase().ifEmpty { "NEUTRAL" }
    }

    private val _requestedBrightness = MutableStateFlow<Float?>(null)
    val requestedBrightness: StateFlow<Float?> = _requestedBrightness.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    fun setAppInForeground(inForeground: Boolean) {
        _isAppInForeground.value = inForeground
    }

    private val _isAdvanceModeEnabled = MutableStateFlow(true)
    val isAdvanceModeEnabled: StateFlow<Boolean> = _isAdvanceModeEnabled.asStateFlow()

    fun setAdvanceModeEnabled(enabled: Boolean) {
        _isAdvanceModeEnabled.value = enabled
    }

    enum class JarvishOperatingMode {
        TALK,
        AUTOPILOT,
    }

    data class AutoPilotState(
        val isRunning: Boolean = false,
        val isPaused: Boolean = false,
        val goal: String = "",
        val domain: String = "GENERAL",
        val targetApp: String? = null,
        val currentStep: String = "",
        val stepCount: Int = 0,
        val speedMultiplier: Int = 2,
        val isAutoSpeed: Boolean = true,
        val lastAction: String = "",
        val elapsedSec: Int = 0,
    )

    private val _operatingMode = MutableStateFlow(JarvishOperatingMode.TALK)
    val operatingMode: StateFlow<JarvishOperatingMode> = _operatingMode.asStateFlow()

    fun setOperatingMode(mode: JarvishOperatingMode) {
        _operatingMode.value = mode
    }

    private val _autoPilotAutoSpeed = MutableStateFlow(true)
    val autoPilotAutoSpeed: StateFlow<Boolean> = _autoPilotAutoSpeed.asStateFlow()

    fun setAutoPilotAutoSpeed(enabled: Boolean) {
        _autoPilotAutoSpeed.value = enabled
        _autoPilotState.value = _autoPilotState.value.copy(isAutoSpeed = enabled)
    }

    private val _autoPilotSpeedMultiplier = MutableStateFlow(2)
    val autoPilotSpeedMultiplier: StateFlow<Int> = _autoPilotSpeedMultiplier.asStateFlow()

    fun setAutoPilotSpeedMultiplier(multiplier: Int, manualOverride: Boolean = true) {
        val clamped = multiplier.coerceIn(1, 5)
        _autoPilotSpeedMultiplier.value = clamped
        if (manualOverride) {
            _autoPilotAutoSpeed.value = false
        }
        _autoPilotState.value = _autoPilotState.value.copy(
            speedMultiplier = clamped,
            isAutoSpeed = _autoPilotAutoSpeed.value,
        )
        onAutoPilotSpeedChanged?.invoke(clamped)
    }

    private val _autoPilotState = MutableStateFlow(AutoPilotState())
    val autoPilotState: StateFlow<AutoPilotState> = _autoPilotState.asStateFlow()

    fun updateAutoPilotState(state: AutoPilotState) {
        _autoPilotState.value = state.copy(
            speedMultiplier = state.speedMultiplier.coerceIn(1, 5),
            isAutoSpeed = _autoPilotAutoSpeed.value,
        )
    }

    var onMuteToggleRequested: ((Boolean) -> Unit)? = null
    var onStopScreenShareRequested: (() -> Unit)? = null
    var onVoiceAskRequested: (() -> Unit)? = null
    var onStopCoreRequested: (() -> Unit)? = null
    var onContactsPermissionRequested: (() -> Unit)? = null
    var onThemeChangeRequested: ((darkMode: Boolean?) -> Unit)? = null
    var onClearChatsRequested: (() -> Unit)? = null
    var onVoiceTuningRequested: ((pitch: Float?, speed: Float?, languageTag: String?) -> Unit)? = null
    var onAdvanceModeChangeRequested: ((enabled: Boolean) -> Unit)? = null
    var onAutoPilotStopRequested: (() -> Unit)? = null
    var onAutoPilotPauseToggleRequested: (() -> Unit)? = null
    var onAutoPilotSpeedChanged: ((Int) -> Unit)? = null

    fun setRequestedBrightness(level: Float) {
        _requestedBrightness.value = level.coerceIn(0.05f, 1.0f)
    }

    fun setVoiceAmplitude(amplitude: Float) {
        _voiceAmplitude.value = amplitude.coerceIn(0f, 1f)
    }

    fun setVoiceActive(active: Boolean) {
        _isVoiceActive.value = active
        if (!active) {
            _voiceAmplitude.value = 0f
        }
    }

    fun requestOverlayAction(action: String) {
        _pendingOverlayAction.value = action
    }

    fun consumeOverlayAction(): String? {
        val current = _pendingOverlayAction.value
        _pendingOverlayAction.value = null
        return current
    }

    fun setCoreServiceRunning(running: Boolean) {
        _isCoreServiceRunning.value = running
    }

    fun setScreenSharing(active: Boolean) {
        _isScreenSharing.value = active
        if (!active) {
            _latestFrameJpeg.value = null
            _lastFrameTimestamp.value = 0L
        }
    }

    fun setOverlayVisible(visible: Boolean) {
        _isOverlayVisible.value = visible
    }

    fun setMicMuted(muted: Boolean) {
        _isMicMuted.value = muted
        if (muted) {
            _isVoiceActive.value = false
            _voiceAmplitude.value = 0f
        }
    }

    data class ActiveDeviceAction(
        val id: String,
        val title: String,
        val stage: String,
        val progressPercent: Int,
        val isFailed: Boolean = false,
        val isCompleted: Boolean = false,
        val updatedAt: Long = System.currentTimeMillis(),
    )

    private val _activeDeviceAction = MutableStateFlow<ActiveDeviceAction?>(null)
    val activeDeviceAction: StateFlow<ActiveDeviceAction?> = _activeDeviceAction.asStateFlow()

    fun publishDeviceAction(
        id: String,
        title: String,
        stage: String,
        progressPercent: Int,
        isFailed: Boolean = false,
        isCompleted: Boolean = false,
    ) {
        _activeDeviceAction.value = ActiveDeviceAction(
            id = id,
            title = title,
            stage = stage,
            progressPercent = progressPercent.coerceIn(0, 100),
            isFailed = isFailed,
            isCompleted = isCompleted,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun clearDeviceAction() {
        _activeDeviceAction.value = null
    }

    private val micOwnerLock = Any()

    @Volatile
    private var activeMicOwnerId: String? = null

    @Volatile
    private var activeMicReleaseCallback: (() -> Unit)? = null

    /**
     * Enforces strictly one active SpeechRecognizer owner across MainActivity and JarvishCoreService.
     * Automatically releases any previous owner before granting the microphone.
     */
    fun claimMicrophoneOwner(ownerId: String, onRelease: () -> Unit) {
        val previousToRelease: (() -> Unit)?
        synchronized(micOwnerLock) {
            if (activeMicOwnerId != null && activeMicOwnerId != ownerId) {
                previousToRelease = activeMicReleaseCallback
            } else {
                previousToRelease = null
            }
            activeMicOwnerId = ownerId
            activeMicReleaseCallback = onRelease
        }
        previousToRelease?.invoke()
    }

    fun releaseMicrophoneOwner(ownerId: String) {
        synchronized(micOwnerLock) {
            if (activeMicOwnerId == ownerId) {
                activeMicOwnerId = null
                activeMicReleaseCallback = null
            }
        }
    }

    fun publishFrame(jpegBytes: ByteArray) {
        _latestFrameJpeg.value = jpegBytes
        _lastFrameTimestamp.value = System.currentTimeMillis()
    }
}
