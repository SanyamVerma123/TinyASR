package com.tinyflow.app.asr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Transparent, ASR-safe real-time DSP Voice Enhancer.
 * Preserves clean linear speech for Silero VAD + TinyASR:
 * 1. Gentle 80 Hz 1st-order high-pass IIR filter (fan hum, AC rumble, desk bumps).
 * 2. Zero nonlinear tanh distortion and zero consonant-eating noise gate.
 * 3. Mild linear makeup gain only when the mic signal is very quiet (peak-safe).
 */
class VoiceEnhancer(sampleRate: Int = 16000) {
    private val hpAlpha: Float
    private var prevIn = 0f
    private var prevOut = 0f
    private var rmsSmooth = 0.02f

    init {
        val rc = 1.0 / (2.0 * PI * 80.0)
        val dt = 1.0 / sampleRate.toDouble()
        hpAlpha = (rc / (rc + dt)).toFloat()
    }

    fun reset() {
        prevIn = 0f
        prevOut = 0f
        rmsSmooth = 0.02f
    }

    /** Filters chunk in-place (linear, distortion-free) and returns normalized level [0..1]. */
    fun processInPlace(pcm: FloatArray, length: Int): Float {
        if (length <= 0) return 0f
        val a = hpAlpha
        var pIn = prevIn
        var pOut = prevOut

        var sumSq = 0.0
        var peak = 0f
        for (i in 0 until length) {
            val x = pcm[i]
            val y = a * (pOut + x - pIn)
            pIn = x
            pOut = y
            pcm[i] = y
            sumSq += (y * y)
            val ay = abs(y)
            if (ay > peak) peak = ay
        }
        prevIn = pIn
        prevOut = pOut

        val rms = sqrt(sumSq / length).toFloat()
        rmsSmooth = rmsSmooth * 0.92f + rms * 0.08f

        var gain = 1.0f
        if (rmsSmooth in 0.002f..0.05f) {
            gain = min(1.8f, 0.055f / rmsSmooth)
            if (peak * gain > 0.95f) gain = 0.95f / max(0.001f, peak)
        }

        if (gain != 1.0f) {
            for (i in 0 until length) {
                pcm[i] = (pcm[i] * gain).coerceIn(-0.98f, 0.98f)
            }
        }

        return (rms * 8.5f).coerceIn(0f, 1f)
    }
}
