package com.indidevs.virtumic.voice

import com.indidevs.virtumic.voice.VoiceEffect.BASS_BOOST
import com.indidevs.virtumic.voice.VoiceEffect.CHIPMUNK
import com.indidevs.virtumic.voice.VoiceEffect.DISTORTION
import com.indidevs.virtumic.voice.VoiceEffect.FORMANT
import com.indidevs.virtumic.voice.VoiceEffect.PITCH_DOWN
import com.indidevs.virtumic.voice.VoiceEffect.PITCH_UP
import com.indidevs.virtumic.voice.VoiceEffect.REVERB
import com.indidevs.virtumic.voice.VoiceEffect.ROBOT
import com.indidevs.virtumic.voice.dsp.Distortion
import com.indidevs.virtumic.voice.dsp.LowShelf
import com.indidevs.virtumic.voice.dsp.LpcFormantShifter
import com.indidevs.virtumic.voice.dsp.PitchShifter
import com.indidevs.virtumic.voice.dsp.Reverb
import com.indidevs.virtumic.voice.dsp.RingModulator
import kotlin.math.abs
import kotlin.math.pow

/**
 * The only path from the user's microphone to the output.
 *
 * Guarantees:
 * - There is no dry path. Every stage is full-wet, so [process] never returns the input unchanged.
 * - A knob setting that would do nothing (e.g. formant ratio 1.0, 0 semitones) is left out of the chain.
 * - If no stage is left, [process] writes silence. It never falls back to the raw input.
 *
 * Stage order: pitch, formant, robot, distortion, bass, reverb. Pitch goes first so the formant
 * shift is relative to the already-shifted voice.
 *
 * Not thread-safe: use from one audio thread.
 */
class VoiceChain(sampleRate: Int, settings: VoiceSettings) {

    private fun interface Stage {
        fun run(buf: FloatArray, n: Int)
    }

    private val stages = ArrayList<Stage>()

    /** True when at least one effect will actually change the voice. */
    val hasActiveStage: Boolean get() = stages.isNotEmpty()

    init {
        fun setting(effect: VoiceEffect): EffectSetting? = settings[effect]?.takeIf { it.enabled }

        var semitones = 0f
        setting(PITCH_UP)?.let { semitones += 1f + 11f * it.p1 }
        setting(PITCH_DOWN)?.let { semitones -= 1f + 11f * it.p1 }
        setting(CHIPMUNK)?.let { semitones += 4f + 8f * it.p1 }
        if (abs(semitones) >= 0.05f) {
            val shifter = PitchShifter(sampleRate)
            shifter.setSemitones(semitones)
            stages += Stage { buf, n -> shifter.process(buf, buf, n) }
        }

        setting(FORMANT)?.let {
            // 0.8x .. 1.25x, with 0.5 landing exactly on 1.0
            val ratio = 0.8 * 1.5625.pow(it.p1.toDouble())
            if (abs(ratio - 1.0) >= 0.02) {
                val shifter = LpcFormantShifter(
                    hop = sampleRate / 100,
                    winLen = sampleRate * 1024 / 48000
                )
                shifter.ratio = ratio
                stages += Stage { buf, n -> shifter.process(buf, buf, n) }
            }
        }

        setting(ROBOT)?.let {
            val freq = 30f * 10f.pow(it.p1)
            val depth = 0.5f + 0.5f * it.p2
            val ring = RingModulator(sampleRate, freq, depth)
            stages += Stage { buf, n -> ring.process(buf, n) }
        }

        setting(DISTORTION)?.let {
            val drive = 30f.pow(it.p1)
            val level = 0.4f + 0.6f * it.p2
            val dist = Distortion(drive, level)
            stages += Stage { buf, n -> dist.process(buf, n) }
        }

        setting(BASS_BOOST)?.let {
            val gainDb = 3f + 9f * it.p1
            val freq = 60f * (250f / 60f).pow(it.p2)
            val shelf = LowShelf(sampleRate, gainDb, freq)
            stages += Stage { buf, n -> shelf.process(buf, n) }
        }

        setting(REVERB)?.let {
            val reverb = Reverb(sampleRate, roomSize = it.p1, damping = 0.05f + 0.55f * it.p2)
            stages += Stage { buf, n -> reverb.process(buf, n) }
        }
    }

    /**
     * Writes the processed voice to [output]. [input] is only read.
     * With no active stage the output is silence.
     */
    fun process(input: FloatArray, output: FloatArray, n: Int) {
        if (stages.isEmpty()) {
            output.fill(0f, 0, n)
            return
        }
        System.arraycopy(input, 0, output, 0, n)
        for (stage in stages) stage.run(output, n)
        for (i in 0 until n) {
            val v = output[i]
            output[i] = if (v.isNaN()) 0f else v.coerceIn(-1f, 1f)
        }
    }
}
