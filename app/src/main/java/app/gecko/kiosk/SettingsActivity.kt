package app.gecko.kiosk

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Hidden maintenance screen (7 taps top-left). Built in code to keep the APK free of layout/AndroidX deps. */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var startUrl: EditText
    private lateinit var saverUrl: EditText
    private lateinit var saverAfter: EditText
    private lateinit var saverBrightness: EditText
    private lateinit var tokenView: TextView
    private lateinit var addressView: TextView
    private val refreshers = mutableListOf<() -> Unit>()

    private fun Int.dp() = (this * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val wide = resources.configuration.screenWidthDp >= 600
        val columns = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val left = column()
        val right = column()
        columns.addView(left, LinearLayout.LayoutParams(if (wide) 0 else MATCH, WRAP, 1f).apply {
            if (wide) marginEnd = 8.dp()
        })
        columns.addView(right, LinearLayout.LayoutParams(if (wide) 0 else MATCH, WRAP, 1f).apply {
            if (wide) marginStart = 8.dp()
        })

        left.addView(card {
            startUrl = field(it, "Start URL", prefs.startUrl, InputType.TYPE_TEXT_VARIATION_URI)
            saverUrl = field(it, "Screensaver URL", prefs.screensaverUrl, InputType.TYPE_TEXT_VARIATION_URI)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val a = column(); val b = column()
            saverAfter = field(a, "Screensaver after (s, 0 = off)", prefs.screensaverTimeout.toString(), InputType.TYPE_CLASS_NUMBER)
            saverBrightness = field(b, "Screensaver brightness (0-255)", prefs.screensaverBrightness.toString(), InputType.TYPE_CLASS_NUMBER)
            row.addView(a, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = 6.dp() })
            row.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = 6.dp() })
            it.addView(row)
        })

        left.addView(card {
            addressView = value(it, "Device IP / API", "")
            tokenView = value(it, "API token", prefs.token).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            }
            it.addView(button("Regenerate token", accent = false) {
                tokenView.text = prefs.regenerateToken()
                refreshAddress()
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = 4.dp() })
        })

        right.addView(card {
            toggle(it, "Modify system settings", { Device.canWriteSettings(this) }) {
                open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, packageUri()))
            }
            toggle(it, "Ignore battery optimisation", { Device.ignoringBatteryOptimisations(this) }) {
                requestBatteryExemption()
            }
            toggle(it, "Display over other apps", { Device.canDrawOverlays(this) }) {
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri()))
            }
            toggle(it, "Camera & microphone", { mediaGranted() }) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
            }
            toggle(it, "Default launcher", { Device.isDefaultLauncher(this) }) {
                open(Intent(Settings.ACTION_HOME_SETTINGS))
            }
        })

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Save & reload", accent = true) { save() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = 6.dp() })
        actions.addView(button("Exit app", accent = false) {
            Kiosk.exit(this)
            finish()
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = 6.dp() })
        right.addView(actions, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = 4.dp() })
        // the way out for good (e.g. factory reset before selling): stop the kiosk and open Android's own Settings
        right.addView(button("Hand back tablet (Android settings)", accent = false) {
            Kiosk.exit(this)
            try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            finish()
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = 8.dp() })

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
            addView(columns)
            addView(TextView(this@SettingsActivity).apply {
                text = "Home ${BuildConfig.VERSION_NAME}"
                setTextColor(SECONDARY)
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, 8.dp(), 0, 0)
            })
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            fitsSystemWindows = true
            isFillViewport = true
            addView(content)
        })
    }

    override fun onResume() {
        super.onResume()
        refreshAddress()
        refreshers.forEach { it() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshers.forEach { it() }
    }

    private fun refreshAddress() {
        val ip = Device.ipv4().ifBlank { "no network" }
        addressView.text = "http://$ip:${ApiServer.PORT}/status?token=…"
    }

    private fun save() {
        val start = startUrl.text.toString().trim()
        val saver = saverUrl.text.toString().trim()
        val after = saverAfter.text.toString().trim().toIntOrNull()
        val bright = saverBrightness.text.toString().trim().toIntOrNull()
        when {
            !start.isHttp() -> return toast("Start URL must start with http:// or https://")
            saver.isNotEmpty() && !saver.isHttp() -> return toast("Screensaver URL must start with http:// or https://")
            after == null || after < 0 -> return toast("Screensaver after must be 0 or more seconds")
            bright == null || bright !in 0..255 -> return toast("Screensaver brightness must be 0-255")
        }
        prefs.startUrl = start
        prefs.screensaverUrl = saver
        prefs.screensaverTimeout = after!!
        prefs.screensaverBrightness = bright!!
        Kiosk.control(this) {
            it.applySettings()
            it.loadStartUrl()
        }
        finish()
    }

    private fun String.isHttp() = startsWith("http://") || startsWith("https://")

    private fun mediaGranted() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun packageUri() = Uri.parse("package:$packageName")

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        if (Device.ignoringBatteryOptimisations(this)) {
            open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } else {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()))
        }
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()))
            } catch (_: Exception) {
                toast("This setting isn't available on this device")
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // ------------------------------------------------------------------ views

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp.dp().toFloat()
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = column().apply {
            background = rounded(CARD, 16)
            setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp())
        }
        build(c)
        c.layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = 12.dp() }
        return c
    }

    private fun label(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            setTextColor(SECONDARY)
            textSize = 12f
            setPadding(2.dp(), 6.dp(), 0, 4.dp())
        })
    }

    private fun field(parent: LinearLayout, title: String, value: String, type: Int): EditText {
        label(parent, title)
        val e = EditText(this).apply {
            setText(value)
            inputType = if (type == InputType.TYPE_CLASS_NUMBER) type else InputType.TYPE_CLASS_TEXT or type
            isSingleLine = true
            textSize = 15f
            setTextColor(TEXT)
            setHintTextColor(SECONDARY)
            background = rounded(FIELD, 10)
            setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
        }
        parent.addView(e, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = 4.dp() })
        return e
    }

    private fun value(parent: LinearLayout, title: String, text: String): TextView {
        label(parent, title)
        val t = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(TEXT)
            setPadding(2.dp(), 0, 0, 6.dp())
        }
        parent.addView(t)
        return t
    }

    private fun toggle(parent: LinearLayout, title: String, state: () -> Boolean, onTap: () -> Unit) {
        val name = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(TEXT)
        }
        val status = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.END
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(2.dp(), 11.dp(), 2.dp(), 11.dp())
            isClickable = true
            setOnClickListener { onTap() }
            addView(name, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(status, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        refreshers += {
            val on = state()
            status.text = if (on) "On" else "Off"
            status.setTextColor(if (on) ACCENT else SECONDARY)
        }
        parent.addView(row)
    }

    private fun button(text: String, accent: Boolean, onTap: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(if (accent) 0xFFFFFFFF.toInt() else TEXT)
        background = rounded(if (accent) ACCENT else FIELD, 12)
        setPadding(16.dp(), 12.dp(), 16.dp(), 12.dp())
        isClickable = true
        setOnClickListener { onTap() }
    }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val BG = 0xFF000000.toInt()
        private const val CARD = 0xFF1C1C1E.toInt()
        private const val FIELD = 0xFF2C2C2E.toInt()
        private const val TEXT = 0xFFFFFFFF.toInt()
        private const val SECONDARY = 0xFF8E8E93.toInt()
        private const val ACCENT = 0xFF0A84FF.toInt()
    }
}
