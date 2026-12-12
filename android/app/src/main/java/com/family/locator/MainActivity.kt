package com.family.locator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 48, 48, 48) }
        setContentView(root)
        // A link like https://.../?join=ABCD-EFGH-JKLM opened with this app pre-fills the code
        intent?.data?.getQueryParameter("join")?.let { pendingCode = it }
    }

    private var pendingCode: String? = null

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        root.removeAllViews()
        if (Prefs.deviceId(this) == null) renderJoin() else renderSharing()
    }

    private fun title(t: String) = TextView(this).apply { text = t; textSize = 24f; setTextColor(Color.BLACK); setPadding(0, 0, 0, 24) }
    private fun para(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, 12, 0, 12) }
    private fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }

    private fun renderJoin() {
        root.addView(title("📍 Share this phone's location"))
        val code = EditText(this).apply { hint = "Family code  XXXX-XXXX-XXXX"; inputType = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; setText(pendingCode ?: "") }
        val name = EditText(this).apply { hint = "Name shown on the map" }
        val err = TextView(this).apply { setTextColor(Color.RED) }
        root.addView(code); root.addView(name)
        root.addView(para("This phone's location will be visible to whoever has the family code. A notification is always shown while sharing is on, and you can stop it from this app at any time."))
        root.addView(button("I agree. Start sharing") {
            val c = code.text.toString().trim().uppercase(); val n = name.text.toString().trim()
            if (c.isEmpty() || n.isEmpty()) { err.text = "Enter the family code and a name."; return@button }
            err.text = "Joining…"
            io.execute {
                try {
                    val (id, tok) = Api.join(c, n)
                    Prefs.save(this, id, tok, n)
                    ui.post { askPermissions() }
                } catch (e: Exception) { ui.post { err.text = e.message } }
            }
        })
        root.addView(err)
    }

    private fun renderSharing() {
        val banner = TextView(this).apply {
            text = "● Your location is being shared with your family"
            setBackgroundColor(Color.parseColor("#16a34a")); setTextColor(Color.WHITE); textSize = 16f
            gravity = Gravity.CENTER; setPadding(24, 32, 24, 32)
        }
        root.addView(banner)
        root.addView(title("\n📱 " + Prefs.name(this)))
        val status = para("")
        root.addView(status)
        fun upd() { status.text = "Status: " + (if (LocationService.running) LocationService.lastStatus else "Not running"); }
        upd(); ui.postDelayed(object : Runnable { override fun run() { if (!isFinishing) { upd(); ui.postDelayed(this, 2000) } } }, 2000)

        if (!hasFine()) root.addView(button("Allow location") { askPermissions() })
        else if (Build.VERSION.SDK_INT >= 29 && !hasBackground())
            root.addView(button("Allow location “all the time” (keeps working after reboot)") { askBackground() })
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName))
            root.addView(button("Don't let battery saver stop sharing") {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            })
        if (hasFine() && !LocationService.running) LocationService.start(this)

        root.addView(button("Stop sharing and leave the family") {
            AlertDialog.Builder(this).setMessage("Stop sharing and remove this phone from the family?")
                .setPositiveButton("Stop") { _, _ ->
                    val id = Prefs.deviceId(this); val tok = Prefs.token(this)
                    LocationService.stop(this); Prefs.clear(this)
                    if (id != null && tok != null) io.execute { try { Api.leave(id, tok) } catch (_: Exception) {} }
                    render()
                }.setNegativeButton("Cancel", null).show()
        })
    }

    private fun hasFine() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun hasBackground() = Build.VERSION.SDK_INT < 29 ||
        checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(perms.toTypedArray(), 1)
    }

    private fun askBackground() {
        if (Build.VERSION.SDK_INT >= 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (hasFine()) LocationService.start(this)
        render()
    }
}
