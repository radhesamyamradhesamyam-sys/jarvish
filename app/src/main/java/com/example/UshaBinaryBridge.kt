package com.example

import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Thin JNI bridge loading the native C++ ARM64/ARMv7 binary engine (`lib1usha_engine.so`).
 * Provides O(1) 64-bit FNV-1a binary hash dispatch, zero-copy DirectByteBuffer audio RMS
 * energy calculation, and microsecond native math expression evaluation.
 */
object UshaBinaryBridge {

    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("1usha_engine")
        true
    }.getOrDefault(false)

    @JvmStatic
    external fun computeHash64(input: String): Long

    @JvmStatic
    external fun dispatchBinaryCommand(rawInput: String): String

    @JvmStatic
    external fun processAudioBuffer(directPcmBuffer: ByteBuffer, length: Int): Float

    @JvmStatic
    external fun evalMathNative(expression: String): Double

    fun safeComputeHash64(input: String): Long {
        if (isNativeLoaded) {
            return runCatching { computeHash64(input) }.getOrElse { fnv1aFallback(input) }
        }
        return fnv1aFallback(input)
    }

    fun safeDispatch(rawInput: String): String {
        if (isNativeLoaded) {
            return runCatching { dispatchBinaryCommand(rawInput) }.getOrElse { "NET_QUERY|${rawInput.trim()}" }
        }
        return "NET_QUERY|${rawInput.trim()}"
    }

    fun safeProcessAudioBuffer(directPcmBuffer: ByteBuffer, length: Int): Float {
        if (length <= 1) return 0f
        if (isNativeLoaded && directPcmBuffer.isDirect) {
            return runCatching { processAudioBuffer(directPcmBuffer, length) }.getOrDefault(0f)
        }
        return computeRmsFallback(directPcmBuffer, length)
    }

    fun safeEvalMath(expression: String): Double {
        if (isNativeLoaded) {
            return runCatching { evalMathNative(expression) }.getOrDefault(Double.NaN)
        }
        return Double.NaN
    }

    private fun fnv1aFallback(input: String): Long {
        var hash = -3750763034362895579L // 14695981039346656037ULL
        for (ch in input) {
            val lower = if (ch in 'A'..'Z') (ch.code + 32) else ch.code
            hash = hash xor (lower and 0xFF).toLong()
            hash *= 1099511628211L
        }
        return hash
    }

    private fun computeRmsFallback(buffer: ByteBuffer, length: Int): Float {
        val dup = buffer.duplicate()
        val safeLen = min(length, dup.capacity())
        val samples = safeLen / 2
        if (samples <= 0) return 0f
        var sumSq = 0.0
        var i = 0
        while (i + 1 < safeLen) {
            val lo = dup.get(i).toInt() and 0xFF
            val hi = dup.get(i + 1).toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
            i += 2
        }
        return sqrt(sumSq / samples).toFloat().coerceIn(0f, 1f)
    }
}
