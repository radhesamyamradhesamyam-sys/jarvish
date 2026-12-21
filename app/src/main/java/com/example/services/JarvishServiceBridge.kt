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

    var onMuteToggleRequested: ((Boolean) -> Unit)? = null
    var onStopScreenShareRequested: (() -> Unit)? = null
    var onVoiceAskRequested: (() -> Unit)? = null
    var onStopCoreRequested: (() -> Unit)? = null
    var onContactsPermissionRequested: (() -> Unit)? = null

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

    fun publishFrame(jpegBytes: ByteArray) {
        _latestFrameJpeg.value = jpegBytes
        _lastFrameTimestamp.value = System.currentTimeMillis()
    }
}
