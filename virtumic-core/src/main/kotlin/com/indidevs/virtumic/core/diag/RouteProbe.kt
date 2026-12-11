package com.indidevs.virtumic.core.diag

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.indidevs.virtumic.core.AudioMission
import com.indidevs.virtumic.core.VMicEngine
import com.indidevs.virtumic.core.VMicHandle
import kotlin.concurrent.thread

/**
 * Finds the injection setup that [targetPackage] actually picks up.
 *
 * Walks every (preset set x format) candidate in the pool. For each candidate it deploys a
 * loopback injection, then waits for the target to open a recording (toggle voice chat).
 * If the target's recording lands on the REMOTE_SUBMIT loopback device, that candidate is
 * a match. Otherwise the next candidate is tried. The search ends when the pool is empty.
 *
 * Everything goes to the file written by [DiagLog].
 */
class RouteProbe(
    private val context: Context,
    private val targetPackage: String
) {
    private class Candidate(
        val presets: IntArray,
        val channelCount: Int,
        val sampleRate: Int,
        val label: String
    )

    private companion object {
        val ALL_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.DEFAULT,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_PERFORMANCE,
            MediaRecorder.AudioSource.CAMCORDER
        )

        // Each source on its own, then the full default list together.
        val PRESET_SETS: List<IntArray> =
            ALL_SOURCES.map { intArrayOf(it) } + listOf(AudioMission.DEFAULT_PRESETS)

        // 48k stereo first. 16k is last because it band-limits voice to 8 kHz.
        val FORMATS = listOf(48000 to 2, 48000 to 1, 44100 to 2, 44100 to 1, 16000 to 2, 16000 to 1)

        const val SETTLE_MS = 1500L
        const val RETRY_MS = 1500L
        const val MAX_DEPLOY_RETRIES = 2
    }

    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val pool = ArrayList<Candidate>()

    private var targetUid: Int? = null
    private var running = false
    private var attemptNo = 0
    private var current: Candidate? = null
    private var matched: Candidate? = null
    private var handle: VMicHandle? = null
    private var track: AudioTrack? = null
    private var writerToken: Any? = null
    private var awaitingRecording = false
    private var retriesLeft = 0
    private var observedSource: Int? = null
    private var observedFormat: AudioFormat? = null

    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            handler.post { onConfigChanged(configs) }
        }
    }

    private val evaluateRunnable = Runnable { evaluate() }

    fun start() {
        if (running) return
        DiagLog.open(context)

        targetUid = try {
            context.packageManager.getApplicationInfo(targetPackage, 0).uid
        } catch (e: Exception) {
            DiagLog.log("target package not found: $targetPackage", e)
            return
        }
        DiagLog.log("START target=$targetPackage uid=$targetUid")

        buildPool()
        running = true
        AudioInputProbe.dumpAll(context)
            .filter { isTarget(it) }
            .forEach { learn(it) }
        audioManager.registerAudioRecordingCallback(callback, handler)
        DiagLog.log("candidates=${pool.size}")

        advance()
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacksAndMessages(null)
        try {
            audioManager.unregisterAudioRecordingCallback(callback)
        } catch (e: Exception) {
            DiagLog.log("unregister EXCEPTION ${e.message}", e)
        }
        closeCurrent()
        current = null
        DiagLog.log("=== RouteProbe stopped attempts=$attemptNo match=${matched?.label} ===")
    }

    private fun buildPool() {
        pool.clear()
        for ((rate, channels) in FORMATS) {
            for (set in PRESET_SETS) {
                val names = set.joinToString("+") { audioSourceName(it) }
                pool.add(Candidate(set, channels, rate, "presets=$names sr=$rate ch=$channels"))
            }
        }
    }

    /** Picks the candidate that matches the target's observed source and format first. */
    private fun pickNext(): Candidate? {
        val src = observedSource
        val fmt = observedFormat
        val best = pool.minWithOrNull(
            compareBy<Candidate>(
                { if (src != null && src in it.presets) 0 else 1 },
                { if (fmt != null && fmt.sampleRate == it.sampleRate && fmt.channelCount == it.channelCount) 0 else 1 }
            )
        ) ?: return null
        pool.remove(best)
        return best
    }

    private fun advance() {
        handler.removeCallbacks(evaluateRunnable)
        val next = pickNext()
        if (next == null) {
            DiagLog.log("=== ALL CANDIDATES EXHAUSTED. No route into $targetPackage found. ===")
            stop()
            return
        }
        attemptNo++
        current = next
        retriesLeft = MAX_DEPLOY_RETRIES
        awaitingRecording = false
        DiagLog.log("=== ATTEMPT #$attemptNo ${next.label} remaining=${pool.size} ===")
        DiagLog.log("ACTION: ปิดแล้วเปิด voice chat ของ $targetPackage ใหม่ 1 รอบ")
        deployCurrent()
    }

    private fun deployCurrent() {
        if (!running) return
        val candidate = current ?: return
        if (deploy(candidate)) {
            awaitingRecording = true
            DiagLog.log("ATTEMPT #$attemptNo deployed, waiting for a $targetPackage recording event")
            return
        }
        if (retriesLeft > 0) {
            retriesLeft--
            DiagLog.log("ATTEMPT #$attemptNo deploy failed, retry in ${RETRY_MS}ms left=$retriesLeft")
            handler.postDelayed({ deployCurrent() }, RETRY_MS)
        } else {
            DiagLog.log("ATTEMPT #$attemptNo deploy failed after all retries -> next candidate")
            advance()
        }
    }

    private fun deploy(c: Candidate): Boolean {
        closeCurrent()
        val format = AudioFormat.Builder()
            .setSampleRate(c.sampleRate)
            .setChannelMask(if (c.channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        return try {
            val h = VMicEngine(context).deployMic(AudioMission(format = format, presets = c.presets))
            val t = h.createManualTrack()
            if (t == null) {
                DiagLog.log("ATTEMPT #$attemptNo createManualTrack returned null")
                h.close()
                false
            } else {
                handle = h
                track = t
                t.play()
                startSilenceWriter(t)
                DiagLog.log("ATTEMPT #$attemptNo injection track playing format=$format")
                true
            }
        } catch (e: Exception) {
            DiagLog.log("ATTEMPT #$attemptNo deploy EXCEPTION ${e.message}", e)
            closeCurrent()
            false
        }
    }

    /** Keeps the injection track fed with silence so the loopback mix stays live. */
    private fun startSilenceWriter(t: AudioTrack) {
        val token = Any()
        writerToken = token
        val silence = ByteArray(2048)
        thread(name = "RouteProbe-silence") {
            while (writerToken === token) {
                if (t.write(silence, 0, silence.size) < 0) break
            }
        }
    }

    private fun closeCurrent() {
        writerToken = null
        track?.let { t ->
            try {
                t.stop()
            } catch (_: Exception) {
            }
            try {
                t.release()
            } catch (_: Exception) {
            }
        }
        track = null
        handle?.let { h ->
            try {
                h.close()
            } catch (e: Exception) {
                DiagLog.log("handle close EXCEPTION ${e.message}", e)
            }
        }
        handle = null
    }

    private fun onConfigChanged(configs: List<AudioRecordingConfiguration>) {
        if (!running || matched != null) return
        val dumps = configs.map { AudioInputProbe.dump(context, it) }
        val mine = selectTarget(dumps)
        if (mine.isEmpty()) return
        mine.forEach { learn(it) }
        if (!awaitingRecording) return
        awaitingRecording = false
        // Judge the routing from this event right away. A recording can end before a delayed check.
        if (isRouted(dumps)) {
            declareMatch()
            return
        }
        DiagLog.log("EVENT $targetPackage recording seen during attempt #$attemptNo, not routed yet, re-check in ${SETTLE_MS}ms")
        handler.postDelayed(evaluateRunnable, SETTLE_MS)
    }

    private fun evaluate() {
        if (!running || matched != null) return
        val configs = try {
            audioManager.activeRecordingConfigurations
        } catch (e: Exception) {
            DiagLog.log("evaluate: getActiveRecordingConfigurations EXCEPTION ${e.message}", e)
            emptyList()
        }
        val dumps = configs.map { AudioInputProbe.dump(context, it) }
        if (isRouted(dumps)) {
            declareMatch()
            return
        }
        DiagLog.log("ATTEMPT #$attemptNo result: NOT routed (target device != TYPE_REMOTE_SUBMIX)")
        advance()
    }

    /** Stops the probe here. Its silence injection would otherwise take the voice from the real service. */
    private fun declareMatch() {
        matched = current
        handler.removeCallbacks(evaluateRunnable)
        DiagLog.log("=== MATCH attempt #$attemptNo: ${current?.label} ===")
        DiagLog.log("RESULT presets=${current?.presets?.joinToString("+") { audioSourceName(it) }} sr=${current?.sampleRate} ch=${current?.channelCount}")
        DiagLog.log("probe injection released so the real service can use this setup")
        stop()
    }

    private fun isRouted(dumps: List<RecordingDump>): Boolean {
        if (dumps.any { identifiable(it) }) {
            return dumps.any { isTarget(it) && it.deviceType == AudioDeviceInfo.TYPE_REMOTE_SUBMIX }
        }
        val weak = dumps.any { it.deviceType == AudioDeviceInfo.TYPE_REMOTE_SUBMIX }
        if (weak) DiagLog.log("WEAK: uid and package unreadable, matched by device type only")
        return weak
    }

    private fun identifiable(d: RecordingDump): Boolean = d.uid != null || d.packageName != null

    /** Dumps that belong to the target. If nothing is identifiable, every dump is kept. */
    private fun selectTarget(dumps: List<RecordingDump>): List<RecordingDump> =
        if (dumps.any { identifiable(it) }) dumps.filter { isTarget(it) } else dumps

    private fun isTarget(d: RecordingDump): Boolean {
        val uid = targetUid ?: return false
        d.uid?.let { return it == uid }
        val pkg = d.packageName ?: return false
        return targetPackage in pkg.split(",")
    }

    private fun learn(d: RecordingDump) {
        d.source?.let { observedSource = it }
        // Client rate 0 means "not set", so it must not overwrite a real rate.
        d.clientFormat?.takeIf { it.sampleRate > 0 }?.let { observedFormat = it }
    }
}
