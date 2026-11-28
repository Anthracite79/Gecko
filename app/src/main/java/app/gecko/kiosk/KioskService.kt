package app.gecko.kiosk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Keeps the process alive (foreground + sticky), hosts the HTTP control API and
 * brings the kiosk activity back if something killed it.
 */
class KioskService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var api: ApiServer? = null
    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val watchdog = object : Runnable {
        override fun run() {
            if (!Kiosk.exiting && Kiosk.activity == null) Kiosk.launch(this@KioskService)
            main.postDelayed(this, 20_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        goForeground()
        api = ApiServer(applicationContext).also { it.start() }
        acquireLocks()
        main.postDelayed(watchdog, 3_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Kiosk.exiting) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        main.removeCallbacks(watchdog)
        api?.stop()
        api = null
        try {
            cpuLock?.takeIf { it.isHeld }?.release()
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Kiosk", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, KioskActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Gecko is running")
            .setContentText("Control API on port ${ApiServer.PORT}")
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    /** So Home Assistant can still reach the API (and wake the panel) after the display was switched off. */
    @Suppress("DEPRECATION", "WakelockTimeout")
    private fun acquireLocks() {
        try {
            cpuLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Gecko:api")
                .apply { setReferenceCounted(false); acquire() }
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Gecko:api")
                .apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val CHANNEL = "kiosk"
        private const val NOTIFICATION_ID = 1
    }
}
