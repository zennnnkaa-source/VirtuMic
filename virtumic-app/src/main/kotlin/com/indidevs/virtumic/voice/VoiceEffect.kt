package com.indidevs.virtumic.voice

/**
 * Voice effects for the user's own microphone. Each effect has two normalised knobs (0..1);
 * [p1Label] / [p2Label] tell the UI what each knob does.
 */
enum class VoiceEffect(val label: String, val p1Label: String, val p2Label: String?) {
    PITCH_UP("Pitch Up", "Semitones", null),
    PITCH_DOWN("Pitch Down", "Semitones", null),
    FORMANT("Formant Shift", "Shift", null),
    ROBOT("Robot", "Frequency", "Depth"),
    REVERB("Reverb", "Room", "Damping"),
    DISTORTION("Distortion", "Drive", "Level"),
    BASS_BOOST("Bass Boost", "Gain", "Frequency"),
    CHIPMUNK("Chipmunk", "Pitch", null)
}

/** Per-effect state. Knobs are 0..1 and mapped to real units by [VoiceChain]. */
data class EffectSetting(
    val enabled: Boolean = false,
    val p1: Float = 0.5f,
    val p2: Float = 0.5f
)

typealias VoiceSettings = Map<VoiceEffect, EffectSetting>

fun defaultVoiceSettings(): VoiceSettings = VoiceEffect.values().associateWith { EffectSetting() }
