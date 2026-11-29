package com.munim.freeform

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One floating window. It shows a virtual display (owned by the Shizuku service)
 * in a TextureView, and forwards touches on it to that display.
 * The app inside sees the window as its whole screen, so "fullscreen" video
 * fills only the window.
 */
@SuppressLint("ClickableViewAccessibility")
class FloatWindow(
    private val ctx: Context,
    private val wm: WindowManager,
    private val label: String,
    private val component: String,
    private val host: Host,
    index: Int,
) : TextureView.SurfaceTextureListener {

    interface Host {
        val userService: IFreeformService?
        fun onWindowClosed(window: FloatWindow)
        fun toast(message: String)
        fun runInBackground(block: () -> Unit)
    }

    private val metrics = ctx.resources.displayMetrics
    private val screenW = metrics.widthPixels
    private val screenH = metrics.heightPixels
    private val portraitW = min(screenW, screenH)
    private val titleH = dp(36)

    private val root = LinearLayout(ctx)
    private val texture = TextureView(ctx)
    private val params: WindowManager.LayoutParams = createParams(index)

    // Shows what step the window is at, so problems can be reported. Tap the window to hide it.
    private val status = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        textSize = 12f
        setBackgroundColor(Color.argb(170, 0, 0, 0))
        setPadding(dp(8), dp(6), dp(8), dp(6))
        text = "Connecting to Shizuku service..."
    }

    private var surface: Surface? = null
    private var displayId = -1
    private var displayW = 0
    private var displayH = 0
    private var appStarted = false
    private var resizing = false
    private var closed = false

    init {
        // ---- Title bar: drag to move, back button, close button ----
        val titleBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(48, 49, 52))
        }
        val title = TextView(ctx).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
        }
        titleBar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        titleBar.addView(barButton("◀") { pressBack() }, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT))
        titleBar.addView(barButton("✕") { close() }, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT))

        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        titleBar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = e.rawX
                    startRawY = e.rawY
                    startX = params.x
                    startY = params.y
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (startX + (e.rawX - startRawX).toInt())
                        .coerceIn(-params.width + dp(80), screenW - dp(80))
                    params.y = (startY + (e.rawY - startRawY).toInt())
                        .coerceIn(0, screenH - titleH)
                    updateLayout()
                }
            }
            true
        }

        // ---- Content: the virtual display + a resize handle in the corner ----
        val content = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK) }
        texture.surfaceTextureListener = this
        texture.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) status.visibility = View.GONE
            forwardTouch(v, e)
            true
        }
        texture.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!resizing) applyDisplaySize()
        }
        content.addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val handle = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.argb(170, 255, 255, 255))
                cornerRadius = dp(6).toFloat()
            }
        }
        var startW = 0
        var startH = 0
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizing = true
                    startRawX = e.rawX
                    startRawY = e.rawY
                    startW = params.width
                    startH = params.height
                }
                MotionEvent.ACTION_MOVE -> {
                    params.width = (startW + (e.rawX - startRawX).toInt()).coerceIn(dp(160), screenW)
                    params.height = (startH + (e.rawY - startRawY).toInt()).coerceIn(titleH + dp(90), screenH)
                    updateLayout()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resizing = false
                    texture.post { applyDisplaySize() }
                }
            }
            true
        }
        content.addView(handle, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(2), dp(2))
        })

        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(48, 49, 52))
        root.addView(titleBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, titleH))
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** Start as a 16:9 window, 85% of the phone's width. Each new window is shifted a little. */
    private fun createParams(index: Int): WindowManager.LayoutParams {
        val w = (portraitW * 0.85f).roundToInt()
        val h = w * 9 / 16 + titleH
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenW - w) / 2 + index * dp(24)).coerceIn(0, screenW - dp(80))
            y = (dp(80) + index * dp(40)).coerceIn(0, screenH - titleH)
        }
    }

    fun show() {
        wm.addView(root, params)
    }

    /** Called when the Shizuku service connects (it may connect after the window appeared). */
    fun onServiceReady() {
        if (displayId < 0) createDisplay()
    }

    /** Safe to call from any thread. */
    fun setStatus(text: String) {
        root.post {
            status.text = text
            status.visibility = View.VISIBLE
        }
    }

    fun close() {
        if (closed) return
        closed = true
        releaseDisplay()
        try {
            wm.removeView(root)
        } catch (e: Exception) {
            // Already removed.
        }
        surface?.release()
        surface = null
        host.onWindowClosed(this)
    }

    // ---- TextureView.SurfaceTextureListener ----

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(st)
        createDisplay()
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        // Handled by the layout listener, so the app is not resized on every drag step.
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        releaseDisplay()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    // ---- Internals ----

    private fun createDisplay() {
        if (closed || displayId >= 0) return
        val service = host.userService
        if (service == null) {
            setStatus("Waiting for Shizuku service...")
            return
        }
        val s = surface ?: return
        val w = texture.width
        val h = texture.height
        if (w <= 0 || h <= 0) return
        try {
            displayId = service.createDisplay("Freeform $label", w, h, dpiFor(w), s)
            displayW = w
            displayH = h
        } catch (e: Exception) {
            setStatus("Display error: ${e.message}")
            return
        }
        setStatus("Display #$displayId ${w}x$h ready. Starting $label...")
        if (!appStarted) {
            appStarted = true
            val id = displayId
            host.runInBackground {
                try {
                    val out = service.startApp(component, id)
                    setStatus("Display #$id. am start:\n$out")
                } catch (e: Exception) {
                    setStatus("Could not start app: ${e.message}")
                }
            }
        }
    }

    private fun applyDisplaySize() {
        if (closed || displayId < 0) return
        val w = texture.width
        val h = texture.height
        if (w <= 0 || h <= 0 || (w == displayW && h == displayH)) return
        try {
            host.userService?.resizeDisplay(displayId, w, h, dpiFor(w))
            displayW = w
            displayH = h
        } catch (e: Exception) {
            host.toast("Resize error: ${e.message}")
        }
    }

    private fun releaseDisplay() {
        val id = displayId
        displayId = -1
        if (id < 0) return
        try {
            host.userService?.releaseDisplay(id)
        } catch (e: Exception) {
            // Service already gone.
        }
    }

    private fun forwardTouch(v: View, e: MotionEvent) {
        val service = host.userService ?: return
        if (displayId < 0 || v.width <= 0 || v.height <= 0) return
        val event = MotionEvent.obtain(e)
        // While a resize is in progress the picture is stretched; map back to display pixels.
        if (displayW != v.width || displayH != v.height) {
            val m = Matrix()
            m.setScale(displayW.toFloat() / v.width, displayH.toFloat() / v.height)
            event.transform(m)
        }
        try {
            service.injectMotion(event, displayId)
        } catch (ex: Exception) {
            // Service gone; ignore.
        }
        event.recycle()
    }

    private fun pressBack() {
        if (displayId < 0) return
        try {
            host.userService?.injectKey(KeyEvent.KEYCODE_BACK, displayId)
        } catch (e: Exception) {
            // Ignore.
        }
    }

    /** Lower density for smaller windows, so apps lay out like on a small phone instead of being cut off. */
    private fun dpiFor(width: Int): Int {
        val scale = (width.toFloat() / portraitW).coerceIn(0.5f, 1f)
        return (metrics.densityDpi * scale).roundToInt().coerceAtLeast(120)
    }

    private fun updateLayout() {
        if (closed) return
        try {
            wm.updateViewLayout(root, params)
        } catch (e: Exception) {
            // View not attached.
        }
    }

    private fun barButton(text: String, onClick: () -> Unit) = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 16f
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()
}
