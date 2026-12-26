package com.indidevs.virtumic.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import com.indidevs.virtumic.core.AudioMission
import com.indidevs.virtumic.core.VMicEngine
import com.indidevs.virtumic.core.VMicHandle

/**
 * Realtime voice changer: microphone -> [VoiceChain] -> virtual mic injection track.
 *
 * Only the chain output is written to the injection track. The raw microphone buffer is never written there.
 * Any failure stops the engine and clears the track, so nothing is injected after an error.
 *
 * Route: on the test device Roblox only picked up the virtual mic when the mission was
 * [MediaRecorder.AudioSource.VOICE_RECOGNITION] at 16 kHz stereo (see the route probe log). So the voice mission
 * uses exactly that. Other sample rates and presets were not routed.
 *
 * The microphone is read with [MediaRecorder.AudioSource.CAMCORDER], which is not one of the presets the
 * loopback policy matches. That keeps our own capture from being routed back into the virtual mic (feedback).
 */
class VoiceChangerEngine(
    private val context: Context,
    private val vmic: VMicEngine,
    initialSettings: VoiceSettings,
    private val onStopped: (error: String?) -> Unit
) {
    companion object {
        private const val TAG = "VoiceChangerEngine"
        const val SAMPLE_RATE = 16000
        private val VOICE_PRESETS = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        private const val CHANNELS = 2
    }

    @Volatile private var chain: VoiceChain? = null
    @Volatile private var settings: VoiceSettings = initialSettings
    @Volatile private var running = false
    @Volatile var hasActiveStage = false
        private set

    private var blockFrames = SAMPLE_RATE / 200 // 5 ms
    private var handle: VMicHandle? = null
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    private var released = false

    val isRunning: Boolean get() = running

    /** Returns null on success or a user-facing error. */
    @SuppressLint("MissingPermission")
    fun start(): String? {
        if (running) return null
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return "ต้องให้สิทธิ์ไมค์ก่อน"
        }

        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        val h = try {
            vmic.deployMic(AudioMission(format, VOICE_PRESETS))
        } catch (e: Exception) {
            Log.e(TAG, "deployMic failed", e)
            return "เปิด virtual mic ไม่ได้: ${e.message}"
        }

        val t = try {
            h.createManualTrack()
        } catch (e: Exception) {
            Log.e(TAG, "createManualTrack failed", e)
            null
        }
        if (t == null) {
            h.close()
            return "สร้างช่องส่งเสียงไม่ได้ (virtual mic ยังไม่พร้อม)"
        }

        val minIn = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minIn <= 0) {
            t.release()
            h.close()
            return "อุปกรณ์ไม่รองรับการอัดที่ $SAMPLE_RATE Hz"
        }
        blockFrames = SAMPLE_RATE / 200
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minIn, blockFrames * 2 * 4)
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord failed", e)
            null
        }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            rec?.release()
            t.release()
            h.close()
            return "เปิดไมค์ไม่ได้"
        }

        handle = h
        track = t
        record = rec
        released = false
        chain = VoiceChain(SAMPLE_RATE, settings)
        hasActiveStage = chain?.hasActiveStage == true
        running = true

        return try {
            rec.startRecording()
            t.play()
            thread = Thread({ loop(rec, t) }, "VoiceChanger").also { it.start() }
            null
        } catch (e: Exception) {
            Log.e(TAG, "failed to start voice loop", e)
            running = false
            release()
            "เริ่มการทำงานไม่ได้: ${e.message}"
        }
    }

    /** Applies new knobs. Resets the effect state, which can cause a small click. */
    fun updateSettings(newSettings: VoiceSettings) {
        settings = newSettings
        val c = VoiceChain(SAMPLE_RATE, newSettings)
        chain = c
        hasActiveStage = c.hasActiveStage
    }

    fun stop() {
        running = false
    }

    private fun loop(rec: AudioRecord, t: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val inShort = ShortArray(blockFrames)
        val inF = FloatArray(blockFrames)
        val outF = FloatArray(blockFrames)
        val outS = ShortArray(blockFrames * CHANNELS)
        var failure: String? = null
        try {
            while (running) {
                val n = rec.read(inShort, 0, blockFrames)
                if (n < 0) {
                    failure = "อ่านไมค์ไม่ได้ (code $n)"
                    break
                }
                if (n == 0) continue

                for (i in 0 until n) inF[i] = inShort[i] / 32768f

                val c = chain
                if (c == null) {
                    outF.fill(0f, 0, n)
                } else {
                    c.process(inF, outF, n)
                }

                for (i in 0 until n) {
                    val s = (outF[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    for (ch in 0 until CHANNELS) outS[i * CHANNELS + ch] = s
                }
                val written = t.write(outS, 0, n * CHANNELS, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    failure = "ส่งเสียงออกไม่ได้ (code $written)"
                    break
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "voice loop crashed", e)
            failure = "ข้อผิดพลาด: ${e.message}"
        } finally {
            running = false
            release()
            onStopped(failure)
        }
    }

    private fun release() {
        synchronized(this) {
            if (released) return
            released = true
        }
        record?.let { r ->
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        track?.let { t ->
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        handle?.let { h -> runCatching { h.close() } }
        record = null
        track = null
        handle = null
        chain = null
        hasActiveStage = false
    }
}
