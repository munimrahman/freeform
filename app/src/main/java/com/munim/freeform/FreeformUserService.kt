package com.munim.freeform

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/**
 * Runs in a separate process started by Shizuku with shell (adb) privileges.
 * It does the things a normal app is not allowed to do:
 * create a trusted virtual display, start apps on it and inject touches into it.
 *
 * The approach (flags, fake shell context, input injection) follows scrcpy's "--new-display".
 */
class FreeformUserService : IFreeformService.Stub {

    private val appContext: Context?

    // Shizuku 13+ calls this constructor.
    constructor(context: Context) : super() {
        appContext = context
        allowHiddenApis()
    }

    // Older Shizuku versions call this one.
    constructor() : super() {
        appContext = null
        allowHiddenApis()
    }

    private val displays = ConcurrentHashMap<Int, VirtualDisplay>()

    private val shellContext: Context by lazy { ShellContext(appContext ?: systemContext()) }

    private val displayManager: DisplayManager by lazy {
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        ctor.newInstance(shellContext)
    }

    private val inputManager: Any by lazy {
        val global = try {
            Class.forName("android.hardware.input.InputManagerGlobal")
        } catch (e: ClassNotFoundException) {
            null
        }
        if (global != null) {
            global.getDeclaredMethod("getInstance").invoke(null)!!
        } else {
            Class.forName("android.hardware.input.InputManager")
                .getDeclaredMethod("getInstance").invoke(null)!!
        }
    }

    private val injectMethod: Method by lazy {
        inputManager.javaClass.getDeclaredMethod(
            "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
    }

    private val setDisplayIdMethod: Method by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }

    override fun exit() {
        destroy()
    }

    override fun createDisplay(name: String?, width: Int, height: Int, dpi: Int, surface: Surface?): Int =
        guard {
            requireNotNull(surface) { "surface is null" }
            val vd = displayManager.createVirtualDisplay(
                name ?: "Freeform", width, height, dpi, surface, displayFlags()
            ) ?: throw IllegalStateException("createVirtualDisplay returned null")
            val id = vd.display.displayId
            displays[id] = vd
            id
        }

    override fun resizeDisplay(displayId: Int, width: Int, height: Int, dpi: Int) {
        guard { displays[displayId]?.resize(width, height, dpi) }
    }

    override fun releaseDisplay(displayId: Int) {
        guard { displays.remove(displayId)?.release() }
    }

    override fun startApp(component: String?, displayId: Int): String = guard {
        requireNotNull(component) { "component is null" }
        val process = ProcessBuilder(
            "/system/bin/am", "start",
            "--display", displayId.toString(),
            "-n", component
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        output.trim()
    }

    override fun injectMotion(event: MotionEvent?, displayId: Int) {
        if (event == null) return
        try {
            setDisplayIdMethod.invoke(event, displayId)
            injectMethod.invoke(inputManager, event, INJECT_MODE_ASYNC)
        } catch (t: Throwable) {
            // Ignore: a dropped touch is better than a crashed service.
        } finally {
            event.recycle()
        }
    }

    override fun injectKey(keyCode: Int, displayId: Int) {
        try {
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val event = KeyEvent(
                    now, now, action, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
                )
                setDisplayIdMethod.invoke(event, displayId)
                injectMethod.invoke(inputManager, event, INJECT_MODE_ASYNC)
            }
        } catch (t: Throwable) {
            // Ignore.
        }
    }

    private fun releaseAll() {
        for (vd in displays.values) {
            try {
                vd.release()
            } catch (t: Throwable) {
                // Ignore.
            }
        }
        displays.clear()
    }

    /** Turns any failure into an exception type that can travel back over Binder with its message. */
    private inline fun <T> guard(block: () -> T): T {
        try {
            return block()
        } catch (t: Throwable) {
            val cause = if (t is InvocationTargetException) t.targetException ?: t else t
            throw IllegalStateException("${cause.javaClass.simpleName}: ${cause.message}")
        }
    }

    private fun displayFlags(): Int {
        var flags = FLAG_PUBLIC or
            FLAG_PRESENTATION or
            FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL or
            FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS
        if (Build.VERSION.SDK_INT >= 33) {
            flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or
                FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 34) {
            flags = flags or FLAG_OWN_FOCUS or FLAG_DEVICE_DISPLAY_GROUP
        }
        return flags
    }

    private fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getDeclaredMethod("currentActivityThread").invoke(null)
            ?: activityThread.getDeclaredMethod("systemMain").invoke(null)
        return activityThread.getDeclaredMethod("getSystemContext").invoke(thread) as Context
    }

    private fun allowHiddenApis() {
        // Processes started by app_process normally have no hidden API checks,
        // but exempt everything anyway in case this one does.
        try {
            val vmRuntime = Class.forName("dalvik.system.VMRuntime")
            val runtime = vmRuntime.getDeclaredMethod("getRuntime").invoke(null)
            vmRuntime.getDeclaredMethod("setHiddenApiExemptions", Array<String>::class.java)
                .invoke(runtime, arrayOf("L") as Any)
        } catch (t: Throwable) {
            // Ignore.
        }
    }

    /** A context that says it is the shell package, which matches this process's uid. */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PACKAGE
        override fun getOpPackageName(): String = SHELL_PACKAGE
        override fun getApplicationContext(): Context = this

        @SuppressLint("NewApi")
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(android.os.Process.myUid())
                .setPackageName(SHELL_PACKAGE)
                .build()
    }

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        const val INJECT_MODE_ASYNC = 0

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* values (several are hidden in the SDK).
        const val FLAG_PUBLIC = 1 shl 0
        const val FLAG_PRESENTATION = 1 shl 1
        const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        const val FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9
        const val FLAG_TRUSTED = 1 shl 10
        const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        const val FLAG_OWN_FOCUS = 1 shl 14
        const val FLAG_DEVICE_DISPLAY_GROUP = 1 shl 15
    }
}
