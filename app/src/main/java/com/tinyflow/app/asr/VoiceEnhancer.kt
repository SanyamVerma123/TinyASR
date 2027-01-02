package com.tinyflow.app.asr

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Zero-dependency real-time DSP Voice Enhancer & Noise Remover.
 * Runs in parallel on the high-priority audio capture thread right before TinyASR:
 * 1. 80 Hz high-pass IIR filter (fan hum, AC rumble, wind, desk bumps).
 * 2. Adaptive noise-floor estimator + soft-knee noise gate (attenuates hiss without clipping words).
 * 3. Gentle Automatic Gain Control (AGC) + soft tanh limiter for crisp, consistent speech levels.
 */
class VoiceEnhancer(sampleRate: Int = 16000) {
    private val hpAlpha: Float
    private var prevIn = 0f
    private var prevOut = 0f

    private var noiseFloor = 0.008f
    private var gateGain = 1.0f
    private var agcGain = 1.6f

    init {
        val rc = 1.0 / (2.0 * PI * 80.0)
        val dt = 1.0 / sampleRate.toDouble()
        hpAlpha = (rc / (rc + dt)).toFloat()
    }

    fun reset() {
        prevIn = 0f
        prevOut = 0f
        noiseFloor = 0.008f
        gateGain = 1.0f
        agcGain = 1.6f
    }

    /** Enhances chunk in-place and returns normalized live speech level [0..1]. */
    fun processInPlace(pcm: FloatArray, length: Int): Float {
        if (length <= 0) return 0f
        val a = hpAlpha
        var pIn = prevIn
        var pOut = prevOut

        var sumSq = 0.0
        for (i in 0 until length) {
            val x = pcm[i]
            val y = a * (pOut + x - pIn)
            pIn = x
            pOut = y
            pcm[i] = y
            sumSq += (y * y)
        }
        prevIn = pIn
        prevOut = pOut

        val rms = sqrt(sumSq / length).toFloat()

        // Adaptive noise floor tracking
        noiseFloor = if (rms < noiseFloor * 1.6f) {
            noiseFloor * 0.90f + rms * 0.10f
        } else {
            min(0.045f, noiseFloor * 0.996f + rms * 0.004f)
        }

        val thresh = max(0.009f, noiseFloor * 1.85f)
        val ratio = (rms / thresh).coerceIn(0f, 1f)
        val targetGate = if (rms >= thresh) 1.0f else max(0.22f, ratio * ratio)
        val gateSmooth = if (targetGate > gateGain) 0.55f else 0.16f
        gateGain += (targetGate - gateGain) * gateSmooth

        if (rms > thresh * 1.25f) {
            val desired = (0.11f / max(0.015f, rms)).coerceIn(0.95f, 3.8f)
            agcGain += (desired - agcGain) * 0.08f
        }

        val totalGain = gateGain * agcGain
        var outSq = 0.0
        for (i in 0 until length) {
            val v = (tanh((pcm[i] * totalGain * 1.15f).toDouble()) * 0.94).toFloat()
            pcm[i] = v
            outSq += (v * v)
        }
        return (sqrt(outSq / length).toFloat() * 5.2f).coerceIn(0f, 1f)
    }
}
