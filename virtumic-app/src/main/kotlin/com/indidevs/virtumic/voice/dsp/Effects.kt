package com.indidevs.virtumic.voice.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/*
 * All effects are full-wet: each one replaces its input with a transformed signal and has no dry path.
 * That is what keeps the unprocessed voice out of the output.
 */

/** RBJ low-shelf biquad (S = 1). Used for Bass Boost. */
internal class LowShelf(sampleRate: Int, gainDb: Float, frequency: Float) {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var z1 = 0.0
    private var z2 = 0.0

    init {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * frequency / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / 2.0 * sqrt(2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val na0 = (a + 1) + (a - 1) * cosW + twoSqrtAAlpha
        b0 = a * ((a + 1) - (a - 1) * cosW + twoSqrtAAlpha) / na0
        b1 = 2.0 * a * ((a - 1) - (a + 1) * cosW) / na0
        b2 = a * ((a + 1) - (a - 1) * cosW - twoSqrtAAlpha) / na0
        a1 = -2.0 * ((a - 1) + (a + 1) * cosW) / na0
        a2 = ((a + 1) + (a - 1) * cosW - twoSqrtAAlpha) / na0
    }

    fun process(buf: FloatArray, n: Int) {
        for (i in 0 until n) {
            val x = buf[i].toDouble()
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            buf[i] = y.toFloat()
        }
    }
}

/** Freeverb-style mono reverb: 8 damped combs into 4 allpasses. Output is wet only. */
internal class Reverb(sampleRate: Int, roomSize: Float, damping: Float) {
    private val combDelays = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
    private val allpassDelays = intArrayOf(556, 441, 341, 225)
    private val combBuf = Array(combDelays.size) { FloatArray(scale(combDelays[it], sampleRate)) }
    private val combIdx = IntArray(combDelays.size)
    private val combStore = FloatArray(combDelays.size)
    private val apBuf = Array(allpassDelays.size) { FloatArray(scale(allpassDelays[it], sampleRate)) }
    private val apIdx = IntArray(allpassDelays.size)
    private val feedback = 0.70f + 0.25f * roomSize.coerceIn(0f, 1f)
    private val damp = damping.coerceIn(0f, 0.9f)

    private fun scale(delay: Int, sampleRate: Int): Int = maxOf(1, delay * sampleRate / 44100)

    fun process(buf: FloatArray, n: Int) {
        for (i in 0 until n) {
            val input = buf[i] * 0.015f
            var wet = 0f
            for (c in combBuf.indices) {
                val buffer = combBuf[c]
                val idx = combIdx[c]
                val out = buffer[idx]
                combStore[c] = out * (1f - damp) + combStore[c] * damp
                buffer[idx] = input + combStore[c] * feedback
                combIdx[c] = if (idx + 1 == buffer.size) 0 else idx + 1
                wet += out
            }
            for (a in apBuf.indices) {
                val buffer = apBuf[a]
                val idx = apIdx[a]
                val bufOut = buffer[idx]
                val out = -wet + bufOut
                buffer[idx] = wet + bufOut * 0.5f
                apIdx[a] = if (idx + 1 == buffer.size) 0 else idx + 1
                wet = out
            }
            buf[i] = wet * 3f
        }
    }
}

/** Soft-clipping distortion. [level] sets the output gain. */
internal class Distortion(private val drive: Float, private val level: Float) {
    private val norm = tanh(drive.toDouble()).toFloat()

    fun process(buf: FloatArray, n: Int) {
        for (i in 0 until n) {
            buf[i] = tanh((drive * buf[i]).toDouble()).toFloat() / norm * level
        }
    }
}

/** Ring modulator with a sine carrier. [depth] 1.0 is a full ring mod; lower keeps some of the original. */
internal class RingModulator(sampleRate: Int, frequency: Float, private val depth: Float) {
    private val step = 2.0 * PI * frequency / sampleRate
    private var phase = 0.0

    fun process(buf: FloatArray, n: Int) {
        for (i in 0 until n) {
            val carrier = sin(phase).toFloat()
            phase += step
            if (phase > 2.0 * PI) phase -= 2.0 * PI
            buf[i] = buf[i] * ((1f - depth) + depth * carrier)
        }
    }
}
