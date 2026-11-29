package com.munim.freeform

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Shows the setup status and a list of apps. Tapping an app opens it in a floating window. */
class MainActivity : Activity() {

    private class AppItem(val label: String, val component: String, val icon: Drawable)

    private lateinit var statusText: TextView
    private lateinit var shizukuButton: Button
    private lateinit var overlayButton: Button
    private lateinit var searchBox: EditText
    private val appAdapter = AppAdapter()
    private var allApps: List<AppItem> = emptyList()

    private val binderReceived = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }
    private val binderDead = Shizuku.OnBinderDeadListener { runOnUiThread { refresh() } }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = dp(16)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, dp(8))
        }
        header.addView(TextView(this).apply {
            text = "Freeform"
            textSize = 24f
        })
        statusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(8), 0, dp(8))
        }
        header.addView(statusText)
        shizukuButton = Button(this).apply {
            text = "Give Shizuku permission"
            setOnClickListener { requestShizukuPermission() }
        }
        header.addView(shizukuButton)
        overlayButton = Button(this).apply {
            text = "Give overlay permission"
            setOnClickListener { openOverlaySettings() }
        }
        header.addView(overlayButton)
        searchBox = EditText(this).apply {
            hint = "Search apps"
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = applyFilter()
            })
        }
        header.addView(searchBox)

        val list = ListView(this)
        list.adapter = appAdapter
        list.setOnItemClickListener { _, _, position, _ -> openInWindow(appAdapter.getItem(position)) }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // Android 15 draws apps edge to edge; keep the content out from under the system bars.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)

        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }

        loadApps()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        super.onDestroy()
    }

    private fun shizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Exception) {
        false
    }

    private fun shizukuGranted(): Boolean = try {
        shizukuRunning() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    private fun refresh() {
        val running = shizukuRunning()
        val granted = shizukuGranted()
        val overlay = Settings.canDrawOverlays(this)

        val lines = mutableListOf<String>()
        lines += when {
            !running -> "Shizuku: not running. Open the Shizuku app and press Start."
            !granted -> "Shizuku: permission needed."
            else -> "Shizuku: OK"
        }
        lines += if (overlay) "Overlay: OK" else "Overlay: permission needed."
        if (granted && overlay) lines += "Ready. Tap an app to open it in a floating window."
        statusText.text = lines.joinToString("\n")

        shizukuButton.visibility = if (running && !granted) View.VISIBLE else View.GONE
        overlayButton.visibility = if (overlay) View.GONE else View.VISIBLE
    }

    private fun requestShizukuPermission() {
        try {
            if (Shizuku.isPreV11()) {
                toast("Shizuku is too old, please update it")
            } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                toast("Permission was denied. Allow Freeform inside the Shizuku app.")
            } else {
                Shizuku.requestPermission(1)
            }
        } catch (e: Exception) {
            toast("Shizuku error: ${e.message}")
        }
    }

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun openInWindow(app: AppItem) {
        if (!shizukuGranted()) {
            toast("Start Shizuku and give permission first")
            refresh()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Give overlay permission first")
            refresh()
            return
        }
        val intent = Intent(this, OverlayService::class.java)
            .putExtra(OverlayService.EXTRA_COMPONENT, app.component)
            .putExtra(OverlayService.EXTRA_LABEL, app.label)
        try {
            startForegroundService(intent)
            moveTaskToBack(true)
        } catch (e: Exception) {
            toast("Could not start: ${e.message}")
        }
    }

    private fun loadApps() {
        thread {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val items = pm.queryIntentActivities(launcher, 0)
                .filter { it.activityInfo.packageName != packageName }
                .map {
                    AppItem(
                        label = it.loadLabel(pm).toString(),
                        component = ComponentName(it.activityInfo.packageName, it.activityInfo.name).flattenToString(),
                        icon = it.loadIcon(pm)
                    )
                }
                .sortedBy { it.label.lowercase() }
            runOnUiThread {
                allApps = items
                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val query = searchBox.text.toString().trim().lowercase()
        appAdapter.items = if (query.isEmpty()) allApps else allApps.filter { it.label.lowercase().contains(query) }
        appAdapter.notifyDataSetChanged()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private inner class AppAdapter : BaseAdapter() {
        var items: List<AppItem> = emptyList()

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): AppItem = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(40), dp(40)))
                addView(TextView(this@MainActivity).apply {
                    textSize = 16f
                    setPadding(dp(16), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            val item = items[position]
            (row.getChildAt(0) as ImageView).setImageDrawable(item.icon)
            (row.getChildAt(1) as TextView).text = item.label
            return row
        }
    }
}
