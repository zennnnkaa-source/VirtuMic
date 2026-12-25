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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Draws two floating bubbles over other apps (e.g. Roblox): the VirtuMic menu and the record button.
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
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    private var menuWindow: OverlayWindow? = null
    private var recordWindow: OverlayWindow? = null
    private var voiceWindow: OverlayWindow? = null
    private var shown = false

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
        if (!shown) {
            if (!Settings.canDrawOverlays(this)) {
                stopSelf()
                return START_NOT_STICKY
            }
            showWindows()
        }
        return START_STICKY
    }

    private fun showWindows() {
        val x = dpToPx(BUBBLE_START_DP_X)
        val menu = OverlayWindow(x, dpToPx(MENU_START_DP_Y)) { window ->
            FloatingMenuPanel(
                onDrag = window::moveBy,
                onExpandedChange = window::setFocusable,
                onSearchFocus = window::setSearchFocused,
                onClose = { stopSelf() }
            )
        }
        val record = OverlayWindow(x, dpToPx(RECORD_START_DP_Y)) { window ->
            FloatingRecordButton(onDrag = window::moveBy)
        }
        val voice = OverlayWindow(x, dpToPx(VOICE_START_DP_Y)) { window ->
            FloatingVoiceButton(onDrag = window::moveBy)
        }
        menuWindow = menu
        recordWindow = record
        voiceWindow = voice
        menu.attach()
        record.attach()
        voice.attach()

        shown = true
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        runningState.value = true
    }

    /**
     * One draggable overlay window hosting a ComposeView.
     * The window is NOT_FOCUSABLE by default so Roblox keeps key focus; it becomes focusable while the menu is open.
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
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
            windowManager.addView(view, params)
        }

        fun detach() {
            runCatching { windowManager.removeView(view) }
        }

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

        fun setFocusable(focusable: Boolean) {
            params.flags = if (focusable) {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            } else {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            if (!focusable) {
                params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            }
            runCatching { windowManager.updateViewLayout(view, params) }
        }

        /**
         * Search box focus: keep the keyboard visible for this window and request it explicitly,
         * because the IME is only shown once the window actually holds focus.
         */
        fun setSearchFocused(focused: Boolean) {
            params.softInputMode = if (focused) {
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            }
            runCatching { windowManager.updateViewLayout(view, params) }
            if (focused) {
                view.postDelayed({ showKeyboard() }, KEYBOARD_DELAY_MS)
            }
        }

        private fun showKeyboard() {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onDestroy() {
        if (shown) {
            menuWindow?.detach()
            recordWindow?.detach()
            voiceWindow?.detach()
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        menuWindow = null
        recordWindow = null
        voiceWindow = null
        shown = false
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        runningState.value = false
        super.onDestroy()
    }
}
