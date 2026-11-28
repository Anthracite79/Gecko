package app.gecko.kiosk

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.lang.ref.WeakReference

/** Process-wide glue between the service (HTTP API) and the kiosk activity. */
object Kiosk {
    private val main = Handler(Looper.getMainLooper())
    private var ref: WeakReference<KioskActivity>? = null
    private val pending = ArrayList<(KioskActivity) -> Unit>()

    @Volatile var exiting = false
    @Volatile var screenOn = true
    @Volatile var screensaver = false
    @Volatile var currentUrl = ""

    val activity: KioskActivity?
        get() = ref?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    fun attach(a: KioskActivity) {
        ref = WeakReference(a)
        val queued = pending.toList()
        pending.clear()
        queued.forEach { it(a) }
    }

    fun detach(a: KioskActivity) {
        if (ref?.get() === a) ref = null
    }

    /** Runs on the main thread against the live activity, relaunching it first if it is gone. */
    fun control(ctx: Context, action: (KioskActivity) -> Unit) {
        main.post {
            val a = activity
            if (a != null) {
                action(a)
            } else {
                if (pending.size >= 10) pending.removeAt(0)
                pending += action
                launch(ctx)
            }
        }
    }

    fun launch(ctx: Context) {
        try {
            ctx.startActivity(Intent(ctx, KioskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    fun toast(ctx: Context, text: String) {
        val app = ctx.applicationContext
        main.post { Toast.makeText(app, text.take(500), Toast.LENGTH_LONG).show() }
    }

    fun exit(ctx: Context) {
        exiting = true
        ctx.stopService(Intent(ctx, KioskService::class.java))
        activity?.finishAndRemoveTask()
        Device.otherLauncher(ctx)?.let {
            try {
                ctx.startActivity(it)
            } catch (_: Exception) {
            }
        }
    }
}
