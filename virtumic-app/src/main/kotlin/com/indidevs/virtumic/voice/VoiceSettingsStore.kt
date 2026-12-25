package com.indidevs.virtumic.voice

import android.content.Context
import android.util.Log
import org.json.JSONObject

/** Saves the voice-changer knobs. The on/off state is not saved, so the voice changer is always off after launch. */
class VoiceSettingsStore(context: Context) {

    companion object {
        private const val TAG = "VoiceSettingsStore"
        private const val PREFS = "voice_changer"
        private const val KEY = "settings_json"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): VoiceSettings {
        val raw = prefs.getString(KEY, null) ?: return defaultVoiceSettings()
        return try {
            val obj = JSONObject(raw)
            val defaults = defaultVoiceSettings().toMutableMap()
            for (effect in VoiceEffect.values()) {
                val item = obj.optJSONObject(effect.name) ?: continue
                defaults[effect] = EffectSetting(
                    enabled = item.optBoolean("on", false),
                    p1 = item.optDouble("p1", 0.5).toFloat().coerceIn(0f, 1f),
                    p2 = item.optDouble("p2", 0.5).toFloat().coerceIn(0f, 1f)
                )
            }
            defaults
        } catch (e: Exception) {
            Log.e(TAG, "Bad voice settings, using defaults", e)
            defaultVoiceSettings()
        }
    }

    fun save(settings: VoiceSettings) {
        val obj = JSONObject()
        for ((effect, s) in settings) {
            obj.put(
                effect.name,
                JSONObject()
                    .put("on", s.enabled)
                    .put("p1", s.p1.toDouble())
                    .put("p2", s.p2.toDouble())
            )
        }
        prefs.edit().putString(KEY, obj.toString()).apply()
    }
}
