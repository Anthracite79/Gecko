package app.gecko.kiosk

import android.content.Context
import java.security.SecureRandom

/**
 * All settings are stored as strings under their Fully Kiosk key names, so
 * fully.setStringSetting("timeToScreensaver", "120") and the settings screen share one store.
 * Keys starting with "_" are private (never readable or writable from the page or the API).
 */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("kiosk", Context.MODE_PRIVATE)

    fun get(key: String): String {
        if (key.startsWith("_")) return ""
        return sp.getString(key, null) ?: DEFAULTS[key] ?: ""
    }

    fun set(key: String, value: String) {
        if (key.isBlank() || key.startsWith("_")) return
        sp.edit().putString(key, value).apply()
    }

    private fun int(key: String, def: Int) = get(key).trim().toIntOrNull() ?: def

    var startUrl: String
        get() = get(START_URL).ifBlank { DEFAULT_START_URL }
        set(v) = set(START_URL, v)

    var screensaverUrl: String
        get() = get(SAVER_URL)
        set(v) = set(SAVER_URL, v)

    var screensaverTimeout: Int
        get() = int(SAVER_TIMEOUT, 60).coerceAtLeast(0)
        set(v) = set(SAVER_TIMEOUT, v.toString())

    var screensaverBrightness: Int
        get() = int(SAVER_BRIGHTNESS, 30).coerceIn(0, 255)
        set(v) = set(SAVER_BRIGHTNESS, v.toString())

    /** -1 = never set: leave brightness to the system. */
    var brightness: Int
        get() = int(BRIGHTNESS, -1).coerceIn(-1, 255)
        set(v) = set(BRIGHTNESS, v.toString())

    var firstRunDone: Boolean
        get() = sp.getBoolean("_firstRunDone", false)
        set(v) = sp.edit().putBoolean("_firstRunDone", v).apply()

    val token: String
        get() = sp.getString("_apiToken", null) ?: regenerateToken()

    fun regenerateToken(): String {
        val rnd = SecureRandom()
        val t = String(CharArray(24) { TOKEN_CHARS[rnd.nextInt(TOKEN_CHARS.length)] })
        sp.edit().putString("_apiToken", t).commit()
        return t
    }

    companion object {
        const val START_URL = "startURL"
        const val SAVER_URL = "screensaverWallpaperURL"
        const val SAVER_TIMEOUT = "timeToScreensaver"
        const val SAVER_BRIGHTNESS = "screensaverBrightness"
        const val BRIGHTNESS = "screenBrightness"
        const val WAKE_WORD = "wakeWord"   // "off" mutes the on-device wake word

        const val DEFAULT_START_URL = "http://homeassistant.local:8123/lovelace/0?kiosk"
        const val DEFAULT_SAVER_URL = "http://homeassistant.local:8123/local/screensaver.html"

        private const val TOKEN_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

        private val DEFAULTS = mapOf(
            START_URL to DEFAULT_START_URL,
            SAVER_URL to DEFAULT_SAVER_URL,
            SAVER_TIMEOUT to "60",
            SAVER_BRIGHTNESS to "30",
        )

        /** Keys the HTTP API may change. */
        val API_WRITABLE = setOf(START_URL, SAVER_URL, SAVER_TIMEOUT, SAVER_BRIGHTNESS, BRIGHTNESS, WAKE_WORD)
    }
}
