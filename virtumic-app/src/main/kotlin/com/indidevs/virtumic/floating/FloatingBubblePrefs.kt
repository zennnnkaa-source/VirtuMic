package com.indidevs.virtumic.floating

import android.content.Context
import androidx.core.content.edit

/** The three floating bubbles. Each can be turned on or off separately. */
enum class Bubble(val key: String) {
    MENU("menu"),
    RECORD("record"),
    VOICE("voice")
}

/** Per-bubble on/off. All bubbles default to on, so existing users see no change. */
object FloatingBubblePrefs {
    private const val PREFS = "floating_bubbles"

    fun isEnabled(context: Context, bubble: Bubble): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(bubble.key, true)

    fun setEnabled(context: Context, bubble: Bubble, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(bubble.key, enabled)
        }
    }
}
