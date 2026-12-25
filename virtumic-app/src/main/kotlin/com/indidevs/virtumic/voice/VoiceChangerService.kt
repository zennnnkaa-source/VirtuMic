package com.indidevs.virtumic.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.content.pm.ServiceInfo
import com.indidevs.virtumic.service.integration.VMicEngineProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceState(val running: Boolean = false, val error: String? = null)

/**
 * Foreground service (type microphone) that keeps the voice changer alive while another app is in front.
 * Settings are read from [VoiceSettingsStore] on start and pushed live through [applySettings].
 */
class VoiceChangerService : Service() {

    companion object {
        private const val CHANNEL_ID = "virtumic_voice"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_START = "com.indidevs.virtumic.action.VOICE_START"
        private const val ACTION_STOP = "com.indidevs.virtumic.action.VOICE_STOP"

        private val stateFlow = MutableStateFlow(VoiceState())
        val state: StateFlow<VoiceState> = stateFlow.asStateFlow()

        @Volatile private var instance: VoiceChangerService? = null

        fun start(context: Context) {
            context.startForegroundService(
                Intent(context, VoiceChangerService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, VoiceChangerService::class.java).setAction(ACTION_STOP))
        }

        /** Saves the knobs and pushes them to the running engine, if any. */
        fun applySettings(context: Context, settings: VoiceSettings) {
            VoiceSettingsStore(context).save(settings)
            instance?.engine?.updateSettings(settings)
        }
    }

    private var engine: VoiceChangerEngine? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Voice changer", NotificationManager.IMPORTANCE_LOW)
        )
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startVoice()
            ACTION_STOP -> engine?.stop() ?: finish()
        }
        return START_NOT_STICKY
    }

    private fun startVoice() {
        try {
            startForegroundCompat()
        } catch (e: SecurityException) {
            // Android 14+ refuses a microphone foreground service without the RECORD_AUDIO grant.
            fail("ต้องให้สิทธิ์ไมค์ก่อน")
            return
        }
        if (engine?.isRunning == true) return

        val vmic = (application as? VMicEngineProvider)?.engine
        if (vmic == null) {
            fail("virtual mic ยังไม่พร้อม (ยังไม่ได้เปิดสิทธิ์ VirtuMic)")
            return
        }

        val created = VoiceChangerEngine(
            context = this,
            vmic = vmic,
            initialSettings = VoiceSettingsStore(this).load(),
            onStopped = { error ->
                stateFlow.value = VoiceState(running = false, error = error)
                mainHandler.post { finish() }
            }
        )
        engine = created
        val error = created.start()
        if (error != null) {
            fail(error)
        } else {
            stateFlow.value = VoiceState(running = true)
        }
    }

    private fun fail(message: String) {
        stateFlow.value = VoiceState(running = false, error = message)
        finish()
    }

    private fun finish() {
        engine = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, VoiceChangerService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VirtuMic voice changer")
            .setContentText("Your voice is being changed for other apps")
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

    override fun onDestroy() {
        engine?.stop()
        instance = null
        stateFlow.value = VoiceState(running = false, error = stateFlow.value.error)
        super.onDestroy()
    }
}
