package com.indidevs.virtumic.floating

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.indidevs.virtumic.record.RecordingService
import com.indidevs.virtumic.voice.VoiceChangerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Draws up to three floating bubbles over other apps: the VirtuMic menu, the record button and the voice button.
 * Each bubble can be turned on or off on its own (see [FloatingBubblePrefs]). The service stops when none is on.
 * Needs the "Display over other apps" permission.
 */
class FloatingMenuService : Service(), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    companion object {
        private val runningState = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = runningState.asStateFlow()

        private const val KEYBOARD_DELAY_MS = 150L

        // Start positions in dp so the three bubbles stack without overlapping on any density.
        private const val VOICE_START_DP_Y = 110f
        private const val RECORD_START_DP_Y = 170f
        private const val MENU_START_DP_Y = 240f
        private const val BUBBLE_START_DP_X = 24f

        /**
         * Turns one bubble on or off and applies it right away.
         * Turning a bubble off also stops what it controls, so nothing keeps running without a button.
         */
        fun setBubbleEnabled(context: Context, bubble: Bubble, enabled: Boolean) {
            FloatingBubblePrefs.setEnabled(context, bubble, enabled)
            if (!enabled) {
                when (bubble) {
                    Bubble.RECORD -> if (RecordingService.state.value.isRecording) RecordingService.requestStop(context)
                    Bubble.VOICE -> if (VoiceChangerService.state.value.running) VoiceChangerService.stop(context)
                    Bubble.MENU -> Unit
                }
            }
            if (enabled || isRunning.value) {
                context.startService(Intent(context, FloatingMenuService::class.java))
            }
        }
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    private val windows = mutableMapOf<Bubble, OverlayWindow>()
    private val lastPositions = mutableMapOf<Bubble, Pair<Float, Float>>()
    private var lifecycleStarted = false

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        syncBubbles()
        return START_STICKY
    }

    /** Makes the shown windows match the saved on/off prefs. Safe to call again and again. */
    private fun syncBubbles() {
        val wanted = Bubble.entries.filter { FloatingBubblePrefs.isEnabled(this, it) }.toSet()
        if (wanted.isEmpty()) {
            stopSelf()
            return
        }

        for (bubble in Bubble.entries) {
            val existing = windows[bubble]
            if (bubble in wanted) {
                if (existing == null) {
                    val start = lastPositions[bubble] ?: defaultPosition(bubble)
                    val window = createWindow(bubble, start.first, start.second)
                    windows[bubble] = window
                    window.attach()
                }
            } else if (existing != null) {
                lastPositions[bubble] = existing.position()
                existing.detach()
                windows.remove(bubble)
            }
        }

        if (!lifecycleStarted) {
            lifecycleStarted = true
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        runningState.value = true
    }

    private fun defaultPosition(bubble: Bubble): Pair<Float, Float> {
        val y = when (bubble) {
            Bubble.VOICE -> VOICE_START_DP_Y
            Bubble.RECORD -> RECORD_START_DP_Y
            Bubble.MENU -> MENU_START_DP_Y
        }
        return dpToPx(BUBBLE_START_DP_X) to dpToPx(y)
    }

    private fun createWindow(bubble: Bubble, x: Float, y: Float): OverlayWindow = when (bubble) {
        Bubble.MENU -> OverlayWindow(x, y) { window ->
            FloatingMenuPanel(
                onDrag = window::moveBy,
                onSearchTouch = window::onSearchTouched,
                onSearchFocus = window::onSearchFocus,
                onClose = { stopSelf() }
            )
        }
        Bubble.RECORD -> OverlayWindow(x, y) { window ->
            FloatingRecordButton(onDrag = window::moveBy)
        }
        Bubble.VOICE -> OverlayWindow(x, y) { window ->
            FloatingVoiceButton(onDrag = window::moveBy)
        }
    }

    /**
     * One draggable overlay window hosting a ComposeView.
     *
     * Stays NOT_FOCUSABLE so the game keeps key focus. Only the search box in the menu makes it focusable,
     * and only while it is being typed in. NOT_TOUCH_MODAL is always set, so touches outside the bubble
     * still reach the app underneath even while the window is focusable. That is what keeps dragging working.
     */
    private inner class OverlayWindow(
        startX: Float,
        startY: Float,
        body: @Composable (window: OverlayWindow) -> Unit
    ) {
        private val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private var posX = startX
        private var posY = startY

        private val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX.roundToInt()
            y = posY.roundToInt()
        }

        private val view = ComposeView(this@FloatingMenuService).apply {
            setViewTreeLifecycleOwner(this@FloatingMenuService)
            setViewTreeSavedStateRegistryOwner(this@FloatingMenuService)
            setViewTreeViewModelStoreOwner(this@FloatingMenuService)
            setContent { body(this@OverlayWindow) }
        }

        fun attach() {
            runCatching { windowManager.addView(view, params) }
        }

        fun detach() {
            runCatching { windowManager.removeView(view) }
        }

        fun position(): Pair<Float, Float> = posX to posY

        fun moveBy(dx: Float, dy: Float) {
            val metrics = this@FloatingMenuService.resources.displayMetrics
            val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0).toFloat()
            val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0).toFloat()
            posX = (posX + dx).coerceIn(0f, maxX)
            posY = (posY + dy).coerceIn(0f, maxY)
            params.x = posX.roundToInt()
            params.y = posY.roundToInt()
            runCatching { windowManager.updateViewLayout(view, params) }
        }

        private fun setFocusable(focusable: Boolean) {
            params.flags = if (focusable) {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            } else {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            runCatching { windowManager.updateViewLayout(view, params) }
        }

        /** Pointer went down on the search box. Make the window focusable before the field asks for focus. */
        fun onSearchTouched() {
            setFocusable(true)
        }

        /** Search box focus changed. Focus shows the keyboard, losing focus hides it and returns the window to NOT_FOCUSABLE. */
        fun onSearchFocus(focused: Boolean) {
            if (focused) {
                view.postDelayed({ showKeyboard() }, KEYBOARD_DELAY_MS)
            } else {
                hideKeyboard()
                setFocusable(false)
            }
        }

        private fun showKeyboard() {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }

        private fun hideKeyboard() {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }

    override fun onDestroy() {
        windows.values.forEach { it.detach() }
        windows.clear()
        if (lifecycleStarted) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        lifecycleStarted = false
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        runningState.value = false
        super.onDestroy()
    }
}
