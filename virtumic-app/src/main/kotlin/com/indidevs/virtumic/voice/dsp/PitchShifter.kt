package com.indidevs.virtumic.voice.dsp

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase-vocoder pitch shifter (STFT with 4x overlap, after the classic smbPitchShift design).
 * Pitch and formants move together, which is what "Pitch Up / Down / Chipmunk" should sound like.
 * Latency is fftSize - hop samples. Mono only.
 *
 * [process] may be called with the same array for input and output.
 */
// 512 at narrowband/wideband rates keeps the frequency resolution useful and the latency under ~30 ms at 16 kHz.
internal class PitchShifter(sampleRate: Int, private val fftSize: Int = if (sampleRate < 32000) 512 else 1024) {
    private val overlap = 4
    private val hop = fftSize / overlap
    private val half = fftSize / 2
    private val latency = fftSize - hop
    private val fft = Fft(fftSize)
    private val window = FloatArray(fftSize) { (0.5 - 0.5 * cos(2.0 * PI * it / fftSize)).toFloat() }

    private val inFifo = FloatArray(fftSize)
    private val outFifo = FloatArray(hop)
    private val outAccum = FloatArray(fftSize)
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)

    private val lastPhase = DoubleArray(half + 1)
    private val sumPhase = DoubleArray(half + 1)
    private val anaMagn = DoubleArray(half + 1)
    private val anaFreq = DoubleArray(half + 1)
    private val synMagn = DoubleArray(half + 1)
    private val synFreq = DoubleArray(half + 1)

    private val freqPerBin = sampleRate.toDouble() / fftSize
    private val expct = 2.0 * PI * hop / fftSize
    // Hann^2 summed over 4x overlap is 1.5, so divide it out to keep unity gain at 0 semitones.
    private val accumScale = (4f / overlap) / 1.5f

    private var ratio = 1.0
    private var rover = latency

    /** Shift in semitones. 0 is identity. */
    fun setSemitones(semitones: Float) {
        ratio = 2.0.pow(semitones / 12.0)
    }

    fun reset() {
        inFifo.fill(0f)
        outFifo.fill(0f)
        outAccum.fill(0f)
        lastPhase.fill(0.0)
        sumPhase.fill(0.0)
        rover = latency
    }

    fun process(input: FloatArray, output: FloatArray, n: Int) {
        for (i in 0 until n) {
            val x = input[i]
            inFifo[rover] = x
            output[i] = outFifo[rover - latency]
            rover++
            if (rover >= fftSize) {
                rover = latency
                processFrame()
            }
        }
    }

    private fun processFrame() {
        for (k in 0 until fftSize) {
            re[k] = inFifo[k] * window[k]
            im[k] = 0f
        }
        fft.forward(re, im)

        for (k in 0..half) {
            val r = re[k].toDouble()
            val m = im[k].toDouble()
            val magn = 2.0 * sqrt(r * r + m * m)
            val phase = atan2(m, r)
            var tmp = phase - lastPhase[k]
            lastPhase[k] = phase
            tmp -= k * expct
            var qpd = (tmp / PI).toInt()
            qpd += if (qpd >= 0) (qpd and 1) else -(qpd and 1)
            tmp -= PI * qpd
            tmp = overlap * tmp / (2.0 * PI)
            tmp = k * freqPerBin + tmp * freqPerBin
            anaMagn[k] = magn
            anaFreq[k] = tmp
        }

        synMagn.fill(0.0)
        synFreq.fill(0.0)
        for (k in 0..half) {
            val index = (k * ratio).toInt()
            if (index <= half) {
                synMagn[index] += anaMagn[k]
                synFreq[index] = anaFreq[k] * ratio
            }
        }

        for (k in 0..half) {
            var tmp = synFreq[k] - k * freqPerBin
            tmp /= freqPerBin
            tmp = 2.0 * PI * tmp / overlap
            tmp += k * expct
            sumPhase[k] = wrapPhase(sumPhase[k] + tmp)
            val magn = synMagn[k]
            re[k] = (magn * cos(sumPhase[k])).toFloat()
            im[k] = (magn * sin(sumPhase[k])).toFloat()
        }
        for (k in half + 1 until fftSize) {
            re[k] = 0f
            im[k] = 0f
        }
        fft.inverse(re, im)

        for (k in 0 until fftSize) {
            outAccum[k] += window[k] * re[k] * accumScale
        }
        System.arraycopy(outAccum, 0, outFifo, 0, hop)
        System.arraycopy(outAccum, hop, outAccum, 0, fftSize - hop)
        outAccum.fill(0f, fftSize - hop, fftSize)
        System.arraycopy(inFifo, hop, inFifo, 0, fftSize - hop)
    }

    private fun wrapPhase(p: Double): Double {
        var x = p % (2.0 * PI)
        if (x > PI) x -= 2.0 * PI
        if (x < -PI) x += 2.0 * PI
        return x
    }
}
