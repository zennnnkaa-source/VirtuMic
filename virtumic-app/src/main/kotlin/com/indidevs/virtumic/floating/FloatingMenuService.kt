package com.indidevs.virtumic.floating

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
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
 * Draws the VirtuMic floating menu over other apps (e.g. Roblox) so playback can be
 * controlled without switching back to the app. Needs the "Display over other apps" permission.
 */
class FloatingMenuService : Service(), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    companion object {
        private val runningState = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = runningState.asStateFlow()

        private const val START_X = 24f
        private const val START_Y = 240f
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    // Float positions keep sub-pixel drag deltas; rounding only when applied to the window.
    private var posX = START_X
    private var posY = START_Y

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
        if (overlayView == null) {
            if (!Settings.canDrawOverlays(this)) {
                stopSelf()
                return START_NOT_STICKY
            }
            showOverlay()
        }
        return START_STICKY
    }

    private fun showOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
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

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingMenuService)
            setViewTreeSavedStateRegistryOwner(this@FloatingMenuService)
            setViewTreeViewModelStoreOwner(this@FloatingMenuService)
            setContent {
                FloatingMenuPanel(
                    onDrag = { dx, dy -> moveBy(dx, dy) },
                    onExpandedChange = { expanded -> setFocusable(expanded) },
                    onClose = { stopSelf() }
                )
            }
        }

        wm.addView(view, params)
        windowManager = wm
        overlayView = view
        overlayParams = params
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        runningState.value = true
    }

    private fun moveBy(dx: Float, dy: Float) {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0).toFloat()
        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0).toFloat()
        posX = (posX + dx).coerceIn(0f, maxX)
        posY = (posY + dy).coerceIn(0f, maxY)
        params.x = posX.roundToInt()
        params.y = posY.roundToInt()
        windowManager?.updateViewLayout(view, params)
    }

    // The search box needs the keyboard, which only works while the window can take focus.
    private fun setFocusable(focusable: Boolean) {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        params.flags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        windowManager?.updateViewLayout(view, params)
    }

    override fun onDestroy() {
        val view = overlayView
        if (view != null) {
            runCatching { windowManager?.removeView(view) }
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        overlayView = null
        overlayParams = null
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        runningState.value = false
        super.onDestroy()
    }
}
