package com.indidevs.virtumic.record

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.indidevs.virtumic.MicApplication
import com.indidevs.virtumic.data.repository.DefaultSettingsRepository
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class RecordingState(val isRecording: Boolean = false, val startedAtMillis: Long = 0L)

/**
 * Records the audio that the target app plays (AudioPlaybackCapture by UID).
 * The microphone is never opened for capture of the output, so the user's own voice is not in the file.
 * Needs a MediaProjection consent result from [RecordConsentActivity].
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_START = "com.indidevs.virtumic.action.RECORD_START"
        const val ACTION_STOP = "com.indidevs.virtumic.action.RECORD_STOP"
        const val EXTRA_RESULT_CODE = "record_result_code"
        const val EXTRA_DATA = "record_data"

        private const val TAG = "RecordingService"
        private const val CHANNEL_ID = "virtumic_recording"
        private const val NOTIFICATION_ID = 4101
        private const val SAMPLE_RATE = 48_000
        private const val CHANNEL_COUNT = 2
        private const val BITS_PER_SAMPLE = 16
        private const val WAV_HEADER_BYTES = 44
        private const val CHUNK_BYTES = 9_600 // 50 ms of 48 kHz stereo PCM16
        private const val FALLBACK_TARGET = "com.roblox.client"

        private val stateFlow = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = stateFlow.asStateFlow()

        fun requestStop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_STOP))
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var active = false
    @Volatile private var stopRequested = false
    private var projection: MediaProjection? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_STOP -> if (active) stopRequested = true else stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        // Must be foreground before getMediaProjection() on Android 14+.
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (active) return

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = readDataExtra(intent)
        if (resultCode != Activity.RESULT_OK || data == null) return abort("Recording consent missing")

        val target = DefaultSettingsRepository(this).getSelectedAppInfo()?.packageName ?: FALLBACK_TARGET
        val uid = uidOf(target) ?: return abort("Target app not installed: $target")

        val proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(resultCode, data)
            ?: return abort("Cannot start screen capture")
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopRequested = true
            }
        }, mainHandler)

        active = true
        stopRequested = false
        val file = File(cacheDir, "rec-${System.currentTimeMillis()}.wav")
        scope.launch { runRecording(proj, uid, file) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runRecording(proj: MediaProjection, uid: Int, file: File) {
        var recorder: AudioRecord? = null
        var dataBytes = 0L
        var startedAt = 0L
        try {
            val rec = createRecorder(proj, uid)
            recorder = rec
            RandomAccessFile(file, "rw").use { raf ->
                writeWavHeader(raf, 0L)
                val chunk = ByteArray(CHUNK_BYTES)
                rec.startRecording()
                startedAt = System.currentTimeMillis()
                stateFlow.value = RecordingState(isRecording = true, startedAtMillis = startedAt)
                while (!stopRequested) {
                    val n = rec.read(chunk, 0, chunk.size)
                    if (n < 0) break
                    if (n > 0) {
                        raf.write(chunk, 0, n)
                        dataBytes += n
                    }
                }
                writeWavHeader(raf, dataBytes)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Recording failed", e)
            toast("Recording failed: ${e.message}")
        } finally {
            runCatching { recorder?.stop() }
            recorder?.release()
            runCatching { proj.stop() }
            projection = null
            active = false
            stopRequested = false
            stateFlow.value = RecordingState()
        }

        if (dataBytes > 0) {
            val name = "Rec " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(startedAt))
            val track = (application as MicApplication).uploadRepository.importRecording(file, name)
            toast(if (track != null) "Saved: ${track.displayName}" else "Recording not saved")
        } else {
            file.delete()
            toast("No audio captured. The app may block playback capture.")
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createRecorder(proj: MediaProjection, uid: Int): AudioRecord {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val capture = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUid(uid)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val recorder = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, CHUNK_BYTES * 4))
            .setAudioPlaybackCaptureConfig(capture)
            .build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("AudioRecord not initialized")
        }
        return recorder
    }

    private fun writeWavHeader(raf: RandomAccessFile, dataBytes: Long) {
        val byteRate = SAMPLE_RATE * CHANNEL_COUNT * BITS_PER_SAMPLE / 8
        val blockAlign = CHANNEL_COUNT * BITS_PER_SAMPLE / 8
        val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray())
            .putInt((WAV_HEADER_BYTES - 8 + dataBytes).toInt())
            .put("WAVE".toByteArray())
            .put("fmt ".toByteArray())
            .putInt(16)
            .putShort(1)
            .putShort(CHANNEL_COUNT.toShort())
            .putInt(SAMPLE_RATE)
            .putInt(byteRate)
            .putShort(blockAlign.toShort())
            .putShort(BITS_PER_SAMPLE.toShort())
            .put("data".toByteArray())
            .putInt(dataBytes.toInt())
        raf.seek(0)
        raf.write(header.array())
    }

    private fun uidOf(pkg: String): Int? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageUid(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageUid(pkg, 0)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun readDataExtra(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA)
        }

    private fun abort(message: String) {
        toast(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, RecordingService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VirtuMic recording")
            .setContentText("Recording in-game audio")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "Stop",
                    stopPending
                ).build()
            )
            .build()
    }
}
