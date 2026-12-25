package com.indidevs.virtumic.dependencies

import android.media.AudioTrack
import com.indidevs.virtumic.core.AudioMission
import com.indidevs.virtumic.core.AudioPatch
import com.indidevs.virtumic.core.VMicEngine
import com.indidevs.virtumic.core.VMicHandle

/**
 * Wraps [VMicEngine] so that every caller asking for the same mission gets the same underlying handle.
 *
 * Why: each handle registers its own audio policy. Two handles for the same virtual mic would fight over it.
 * Playback and the voice changer share one handle this way. The real handle is closed only when the
 * last lease is closed.
 */
class SharedVMicEngine(private val delegate: VMicEngine) : VMicEngine {

    private class Entry(val handle: VMicHandle) {
        var refs = 0
    }

    private val lock = Any()
    private val entries = HashMap<AudioMission, Entry>()

    override fun deployMic(mission: AudioMission): VMicHandle = synchronized(lock) {
        val entry = entries[mission] ?: Entry(delegate.deployMic(mission)).also { entries[mission] = it }
        entry.refs++
        Lease(mission, entry)
    }

    private inner class Lease(
        private val key: AudioMission,
        private val entry: Entry
    ) : VMicHandle {
        private var released = false

        override val mission: AudioMission get() = key

        override fun sourceApp(uid: Int, presets: IntArray, start: Boolean): AudioPatch =
            entry.handle.sourceApp(uid, presets, start)

        override fun createManualTrack(): AudioTrack? = entry.handle.createManualTrack()

        override fun close() {
            synchronized(lock) {
                if (released) return
                released = true
                entry.refs--
                if (entry.refs <= 0) {
                    entries.remove(key)
                    runCatching { entry.handle.close() }
                }
            }
        }
    }
}
