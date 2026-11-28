package app.gecko.kiosk

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

object Device {
    private fun battery(ctx: Context): Intent? =
        ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    fun batteryLevel(ctx: Context): Int {
        val i = battery(ctx) ?: return -1
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        return if (level < 0) -1 else level * 100 / scale
    }

    fun plugType(ctx: Context): Int = battery(ctx)?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

    fun isPlugged(ctx: Context) = plugType(ctx) != 0

    fun ipv4(): String = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress ?: ""
    } catch (_: Exception) {
        ""
    }

    fun deviceName(ctx: Context): String =
        Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: Build.MODEL

    fun deviceId(ctx: Context): String =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""

    fun systemBrightness(ctx: Context): Int =
        Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)

    fun canWriteSettings(ctx: Context) = Settings.System.canWrite(ctx)

    /** Moves the real backlight setting too, so it sticks even when other windows are on top. */
    fun setSystemBrightness(ctx: Context, value: Int) {
        if (!canWriteSettings(ctx)) return
        try {
            val cr = ctx.contentResolver
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, value.coerceIn(0, 255))
        } catch (_: Exception) {
        }
    }

    fun ignoringBatteryOptimisations(ctx: Context) =
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    fun canDrawOverlays(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun isDefaultLauncher(ctx: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return ctx.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName == ctx.packageName
    }

    /** Another installed launcher, so "Exit" doesn't bounce straight back to us when we are the default. */
    fun otherLauncher(ctx: Context): Intent? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = ctx.packageManager.queryIntentActivities(home, 0)
            .map { it.activityInfo }
            .firstOrNull { it.packageName != ctx.packageName && it.packageName != "com.android.settings" }
            ?: return null
        return Intent(home).setClassName(info.packageName, info.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
