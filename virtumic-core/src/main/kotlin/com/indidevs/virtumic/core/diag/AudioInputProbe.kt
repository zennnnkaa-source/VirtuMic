package com.indidevs.virtumic.core.diag

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder

/**
 * Everything read from one active recording. A null field means every fallback for it failed.
 */
data class RecordingDump(
    val uid: Int?,
    val packageName: String?,
    val source: Int?,
    val clientFormat: AudioFormat?,
    val device: AudioDeviceInfo?,
    val sessionId: Int?,
    val silenced: Boolean?,
    val raw: String
) {
    val deviceType: Int? get() = device?.type
}

fun audioSourceName(source: Int?): String = when (source) {
    null -> "null"
    MediaRecorder.AudioSource.DEFAULT -> "DEFAULT"
    MediaRecorder.AudioSource.MIC -> "MIC"
    MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
    MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
    MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
    MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
    MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
    else -> "UNKNOWN($source)"
}

/** Reads the active recordings and logs every field, including the ones that came back null. */
object AudioInputProbe {

    fun dumpAll(context: Context): List<RecordingDump> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val configs = try {
            audioManager.activeRecordingConfigurations
        } catch (e: Exception) {
            DiagLog.log("getActiveRecordingConfigurations EXCEPTION ${e.message}", e)
            return emptyList()
        }
        DiagLog.log("ACTIVE recordings count=${configs.size}")
        return configs.map { dump(context, it) }
    }

    fun dump(context: Context, cfg: AudioRecordingConfiguration): RecordingDump {
        val raw = cfg.toString()
        DiagLog.log("RAW $raw")

        val uid = cascade<Int>(
            "uid",
            "getClientUid" to { reflectCall(cfg, "getClientUid") as? Int },
            "getClientPackageName->uid" to {
                packageUid(context, reflectCall(cfg, "getClientPackageName") as? String)
            },
            "raw 'uid=' guess" to { Regex("uid=(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull() }
        )

        val packageName = cascade<String>(
            "package",
            "getClientPackageName" to { reflectCall(cfg, "getClientPackageName") as? String },
            "pm.getPackagesForUid" to {
                uid?.let { context.packageManager.getPackagesForUid(it)?.joinToString(",") }
            }
        )

        val source = cascade<Int>(
            "source",
            "getClientAudioSource" to { reflectCall(cfg, "getClientAudioSource") as? Int },
            "getAudioSource" to { reflectCall(cfg, "getAudioSource") as? Int },
            "raw 'source' guess" to {
                Regex("(?i)source[=:]\\s*(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            }
        )

        val clientFormat = cascade<AudioFormat>(
            "clientFormat",
            "getClientFormat" to { reflectCall(cfg, "getClientFormat") as? AudioFormat },
            "getFormat" to { reflectCall(cfg, "getFormat") as? AudioFormat }
        )

        val device = cascade<AudioDeviceInfo>(
            "device",
            "getAudioDevice" to { reflectCall(cfg, "getAudioDevice") as? AudioDeviceInfo }
        )

        val sessionId = cascade<Int>(
            "sessionId",
            "getClientAudioSessionId" to { reflectCall(cfg, "getClientAudioSessionId") as? Int }
        )

        val silenced = cascade<Boolean>(
            "silenced",
            "isClientSilenced" to { reflectCall(cfg, "isClientSilenced") as? Boolean }
        )

        DiagLog.log(
            "PARSED uid=$uid pkg=$packageName source=$source(${audioSourceName(source)}) " +
                "clientFormat=${describeFormat(clientFormat)} device=${describeDevice(device)} " +
                "sid=$sessionId silenced=$silenced"
        )

        return RecordingDump(uid, packageName, source, clientFormat, device, sessionId, silenced, raw)
    }

    private fun describeFormat(f: AudioFormat?): String =
        f?.let { "sr=${it.sampleRate},ch=${it.channelCount},mask=${it.channelMask},enc=${it.encoding}" } ?: "null"

    private fun describeDevice(d: AudioDeviceInfo?): String =
        d?.let { "type=${it.type},name=${it.productName},id=${it.id},isSource=${it.isSource}" } ?: "null"

    private fun packageUid(context: Context, pkg: String?): Int? {
        if (pkg == null) return null
        return try {
            context.packageManager.getApplicationInfo(pkg, 0).uid
        } catch (_: Exception) {
            null
        }
    }
}
