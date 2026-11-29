package com.munim.freeform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * Keeps the floating windows alive (as a foreground service) and holds the
 * connection to the Shizuku user service that does the privileged work.
 */
class OverlayService : Service(), FloatWindow.Host {

    companion object {
        const val EXTRA_COMPONENT = "component"
        const val EXTRA_LABEL = "label"
        const val ACTION_STOP = "com.munim.freeform.STOP"
        private const val CHANNEL_ID = "floating"
        private const val NOTIFICATION_ID = 1
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private val windows = mutableListOf<FloatWindow>()

    private lateinit var windowContext: Context
    private lateinit var windowManager: WindowManager

    @Volatile
    private var service: IFreeformService? = null
    private var bound = false

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, FreeformUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("display")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) {
                showStatus("Shizuku service returned no connection")
                return
            }
            service = IFreeformService.Stub.asInterface(binder)
            mainHandler.post { windows.toList().forEach { it.onServiceReady() } }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            showStatus("Shizuku service stopped. Close this window and try again.")
        }
    }

    private fun showStatus(text: String) {
        mainHandler.post { windows.toList().forEach { it.setStatus(text) } }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { mainHandler.post { bindUserService() } }

    override val userService: IFreeformService?
        get() = service

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()

        windowContext = try {
            val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } catch (e: Exception) {
            this
        }
        windowManager = windowContext.getSystemService(WindowManager::class.java)

        Shizuku.addBinderReceivedListenerSticky(binderReceived)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            windows.toList().forEach { it.close() }
            stopSelf()
            return START_NOT_STICKY
        }

        val component = intent?.getStringExtra(EXTRA_COMPONENT)
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "App"
        if (component != null) {
            if (!Settings.canDrawOverlays(this)) {
                toast("Overlay permission is missing")
            } else {
                openWindow(component, label)
            }
        }
        if (windows.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        windows.toList().forEach { it.close() }
        Shizuku.removeBinderReceivedListener(binderReceived)
        if (bound) {
            try {
                // remove = true also stops the service process.
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            } catch (e: Exception) {
                // Shizuku gone.
            }
            bound = false
        }
        service = null
        background.shutdownNow()
        super.onDestroy()
    }

    private fun openWindow(component: String, label: String) {
        try {
            val window = FloatWindow(windowContext, windowManager, label, component, this, windows.size)
            windows.add(window)
            window.show()
        } catch (e: Exception) {
            toast("Could not open window: ${e.message}")
        }
        bindUserService()
    }

    private fun bindUserService() {
        if (bound) return
        try {
            if (!Shizuku.pingBinder()) {
                showStatus("Shizuku is not running. Open Shizuku and press Start.")
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                showStatus("Shizuku permission is missing")
                return
            }
            Shizuku.bindUserService(userServiceArgs, connection)
            bound = true
            mainHandler.postDelayed({
                if (bound && service == null) {
                    showStatus("Shizuku service did not connect in 10 seconds. Stop and start Shizuku, then try again.")
                }
            }, 10_000)
        } catch (e: Exception) {
            showStatus("Shizuku error: ${e.message}")
        }
    }

    // ---- FloatWindow.Host ----

    override fun onWindowClosed(window: FloatWindow) {
        windows.remove(window)
        if (windows.isEmpty()) stopSelf()
    }

    override fun toast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    override fun runInBackground(block: () -> Unit) {
        try {
            background.execute(block)
        } catch (e: Exception) {
            // Executor shut down.
        }
    }

    // ---- Notification ----

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Floating windows", NotificationManager.IMPORTANCE_LOW)
        )
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Freeform is running")
            .setContentText("Tap to open another app in a window")
            .setContentIntent(openApp)
            .addAction(Notification.Action.Builder(null as Icon?, "Close all", stop).build())
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            toast("Could not start foreground service: ${e.message}")
        }
    }
}
