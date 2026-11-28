package app.gecko.kiosk

import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.webkit.JavascriptInterface
import android.webkit.WebView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * window.fully — the subset of the Fully Kiosk Browser JS API that Home Assistant
 * (browser_mod and hand-written scripts) actually uses. Called on a WebView binder thread,
 * so anything touching views is posted to the UI thread.
 */
class FullyBridge(private val a: KioskActivity) {
    private val prefs = Prefs(a)

    private fun ui(block: KioskActivity.() -> Unit) {
        a.runOnUiThread { if (!a.isDestroyed) a.block() }
    }

    // --- screen

    @JavascriptInterface
    fun setScreenBrightness(level: Float) = ui { setBrightness(level.roundToInt()) }

    @JavascriptInterface
    fun getScreenBrightness(): Int = prefs.brightness.takeIf { it >= 0 } ?: Device.systemBrightness(a)

    @JavascriptInterface
    fun turnScreenOn() = ui { turnScreenOn() }

    @JavascriptInterface
    fun turnScreenOff() = ui { turnScreenOff() }

    @JavascriptInterface
    fun turnScreenOff(@Suppress("UNUSED_PARAMETER") keepAlive: Boolean) = turnScreenOff()

    @JavascriptInterface
    fun getScreenOn(): Boolean = Kiosk.screenOn

    @JavascriptInterface
    fun startScreensaver() = ui { startScreensaver() }

    @JavascriptInterface
    fun stopScreensaver() = ui { stopScreensaver() }

    @JavascriptInterface
    fun bringToForeground() = Kiosk.launch(a)

    // --- wake word (Gecko only): the voice sheet is finished with the native mic
    @JavascriptInterface
    fun wakeDone() = ui { wakeDone() }

    @JavascriptInterface
    fun wakeListen() = ui { wakeListen() }

    // --- settings

    @JavascriptInterface
    fun setStringSetting(key: String, value: String) {
        prefs.set(key, value)
        ui { applySettings() }
    }

    @JavascriptInterface
    fun getStringSetting(key: String): String = prefs.get(key)

    @JavascriptInterface
    fun setBooleanSetting(key: String, value: Boolean) = setStringSetting(key, value.toString())

    @JavascriptInterface
    fun getBooleanSetting(key: String): Boolean = prefs.get(key).trim().equals("true", ignoreCase = true)

    // --- navigation

    @JavascriptInterface
    fun loadStartUrl() = ui { loadStartUrl() }

    @JavascriptInterface
    fun loadUrl(url: String) {
        if (url.startsWith("http://") || url.startsWith("https://")) ui { loadUrl(url) }
    }

    @JavascriptInterface
    fun reload() = ui { reload() }

    @JavascriptInterface
    fun showToast(text: String) = Kiosk.toast(a, text)

    // --- events: fully.bind("screenOn", "js code")

    @JavascriptInterface
    fun bind(event: String, js: String) = ui { bind(event, js) }

    // --- device info

    @JavascriptInterface
    fun getBatteryLevel(): Int = Device.batteryLevel(a)

    @JavascriptInterface
    fun isPlugged(): Boolean = Device.isPlugged(a)

    @JavascriptInterface
    fun getDeviceName(): String = Device.deviceName(a)

    @JavascriptInterface
    fun getDeviceId(): String = Device.deviceId(a)

    @JavascriptInterface
    fun getIp4Address(): String = Device.ipv4()

    @JavascriptInterface
    fun getIp6Address(): String = ""

    @JavascriptInterface
    fun getHostname(): String = Device.ipv4()

    @JavascriptInterface
    fun getMacAddress(): String = ""

    @JavascriptInterface
    fun getSerialNumber(): String = ""

    @JavascriptInterface
    fun getWifiSsid(): String = ""

    @JavascriptInterface
    fun getAndroidVersion(): String = Build.VERSION.RELEASE

    @JavascriptInterface
    fun getAndroidSdk(): Int = Build.VERSION.SDK_INT

    @JavascriptInterface
    fun getFullyVersion(): String = "Gecko ${BuildConfig.VERSION_NAME}"

    @JavascriptInterface
    fun getWebviewVersion(): String = WebView.getCurrentWebViewPackage()?.versionName ?: ""

    @JavascriptInterface
    fun getCurrentLocale(): String = Locale.getDefault().toLanguageTag()

    @JavascriptInterface
    fun getScreenOrientation(): Int = a.resources.configuration.orientation

    @JavascriptInterface
    fun isInLandscape(): Boolean = a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    @JavascriptInterface
    fun getDisplayWidth(): Int = a.resources.displayMetrics.widthPixels

    @JavascriptInterface
    fun getDisplayHeight(): Int = a.resources.displayMetrics.heightPixels

    // --- the rest of what browser_mod's "Fully data" sensor reads. Every one must exist: a single missing
    // method throws in browser_mod's startup and the tablet never connects.

    @JavascriptInterface fun getDeviceModel(): String = Build.MODEL
    @JavascriptInterface fun getAndroidId(): String = Device.deviceId(a)
    @JavascriptInterface fun getFullyVersionCode(): Int = BuildConfig.VERSION_CODE
    @JavascriptInterface fun getHostname6(): String = ""
    @JavascriptInterface fun getImei(): String = ""
    @JavascriptInterface fun getSimSerialNumber(): String = ""
    @JavascriptInterface fun getWifiBssid(): String = ""
    @JavascriptInterface fun getWifiSignalLevel(): Int = 0
    @JavascriptInterface fun getSensorInfo(): String = "[]"
    @JavascriptInterface fun getCamshotJpgBase64(): String = ""
    @JavascriptInterface fun getAllRxBytesMobile(): Long = 0
    @JavascriptInterface fun getAllTxBytesMobile(): Long = 0
    @JavascriptInterface fun getAllRxBytesWifi(): Long = 0
    @JavascriptInterface fun getAllTxBytesWifi(): Long = 0
    @JavascriptInterface fun getInternalStorageFreeSpace(): Long = a.filesDir.freeSpace
    @JavascriptInterface fun getInternalStorageTotalSpace(): Long = a.filesDir.totalSpace
    @JavascriptInterface fun getExternalStorageFreeSpace(): Long = 0
    @JavascriptInterface fun getExternalStorageTotalSpace(): Long = 0
    @JavascriptInterface fun isNetworkConnected(): Boolean = Device.ipv4().isNotEmpty()
    @JavascriptInterface fun isWifiConnected(): Boolean = Device.ipv4().isNotEmpty()
    @JavascriptInterface fun isWifiEnabled(): Boolean = true
    @JavascriptInterface fun isBluetoothEnabled(): Boolean = false
    @JavascriptInterface fun isKeyboardVisible(): Boolean = false
    @JavascriptInterface fun isScreenRotationLocked(): Boolean = true

    // --- audio

    @JavascriptInterface
    fun getAudioVolume(stream: Int): Int = try {
        a.getSystemService(AudioManager::class.java).getStreamVolume(stream)
    } catch (_: Exception) {
        -1
    }

    @JavascriptInterface
    fun setAudioVolume(level: Int, stream: Int) {
        try {
            val am = a.getSystemService(AudioManager::class.java)
            am.setStreamVolume(stream, level.coerceIn(0, am.getStreamMaxVolume(stream)), 0)
        } catch (_: Exception) {
        }
    }
}
