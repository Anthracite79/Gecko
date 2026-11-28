package app.gecko.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> {
                try {
                    context.startForegroundService(Intent(context, KioskService::class.java))
                } catch (_: Exception) {
                }
                // Only succeeds with "display over other apps"; as default launcher the system opens us anyway.
                Kiosk.launch(context)
            }
        }
    }
}
