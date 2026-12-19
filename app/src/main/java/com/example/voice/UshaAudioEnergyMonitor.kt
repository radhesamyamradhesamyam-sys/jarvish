package com.example.voice

import com.example.UshaBinaryBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Reusable zero-copy DirectByteBuffer audio frame processor backed by the native C++
 * `lib1usha_engine.so` RMS & zero-crossing energy analyzer.
 * Avoids heap allocations during real-time holographic orb animation and never fights
 * SpeechRecognizer for exclusive AudioRecord microphone access.
 */
class UshaAudioEnergyMonitor(
    sampleCount: Int = DEFAULT_SAMPLE_COUNT,
) {
    private val sampleLen = sampleCount.coerceAtLeast(64)
    private val byteLength = sampleLen * 2
    private val directPcmBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(byteLength)
        .order(ByteOrder.LITTLE_ENDIAN)

    private var phase = 0.0

    /**
     * Converts a real-time SpeechRecognizer RMS dB value into a 16-bit PCM frame inside
     * the reusable DirectByteBuffer and computes final normalized energy via native C++.
     */
    fun processRmsDb(rmsdB: Float): Float {
        val amplitude = ((rmsdB + 2f) / 14f).coerceIn(0f, 1f)
        val peak = (amplitude * 28000f).toDouble()
        val freqStep = (2.0 * PI * (180.0 + amplitude * 420.0)) / 16000.0

        directPcmBuffer.clear()
        for (i in 0 until sampleLen) {
            val harmonic = sin(phase) * 0.72 + sin(phase * 2.3) * 0.28
            val sample = (harmonic * peak).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            directPcmBuffer.putShort(sample.toShort())
            phase += freqStep
        }
        if (phase > 1000.0 * PI) phase = 0.0

        return UshaBinaryBridge.safeProcessAudioBuffer(directPcmBuffer, byteLength)
    }

    /**
     * Evaluates a raw 16-bit PCM chunk directly in C++ via zero-copy DirectByteBuffer.
     */
    fun processRawPcm(samples: ShortArray, count: Int = samples.size): Float {
        val n = count.coerceIn(0, minOf(samples.size, sampleLen))
        if (n <= 0) return 0f
        directPcmBuffer.clear()
        for (i in 0 until n) {
            directPcmBuffer.putShort(samples[i])
        }
        return UshaBinaryBridge.safeProcessAudioBuffer(directPcmBuffer, n * 2)
    }

    companion object {
        private const val DEFAULT_SAMPLE_COUNT = 256
    }
}
