package app.gecko.kiosk

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView

class KioskActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var reconnectView: View
    private lateinit var blackView: View
    private var web: WebView? = null
    private var saverWeb: WebView? = null
    private var saverView: View? = null

    private val main = Handler(Looper.getMainLooper())
    private val binds = HashMap<String, MutableList<String>>()
    private val cornerTaps = ArrayDeque<Long>()
    private var swallowGesture = false
    private var mainFrameError = false
    private var failedUrl: String? = null
    private var pendingPermission: PermissionRequest? = null
    private var isResumedNow = false
    private var lastBattery = -1
    private var lastPlug = -1
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var wake: WakeWord? = null
    private val wakeTimeout = Runnable { wakeDone() }

    val screensaverActive get() = saverView != null
    var screenOff = false
        private set

    private val idleRunnable = Runnable { startScreensaver() }
    private val retryRunnable = Runnable { web?.loadUrl(failedUrl ?: Kiosk.currentUrl.ifBlank { prefs.startUrl }) }
    private val loadWatchdog = Runnable {
        web?.let { it.stopLoading(); it.loadUrl(Kiosk.currentUrl.ifBlank { prefs.startUrl }) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Kiosk.exiting = false
        prefs = Prefs(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        reconnectView = TextView(this).apply {
            text = "Reconnecting…"
            textSize = 18f
            setTextColor(0x99FFFFFF.toInt())
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B0B0F.toInt())
            visibility = View.GONE
        }
        blackView = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        root.addView(reconnectView, MATCH)
        root.addView(blackView, MATCH)
        setContentView(root)

        CookieManager.getInstance().setAcceptCookie(true)
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        Kiosk.currentUrl = prefs.startUrl
        createMainWebView().loadUrl(prefs.startUrl)

        startKioskService()
        registerBattery()
        registerNetwork()
        applyBrightness()
        Kiosk.screenOn = true
        Kiosk.screensaver = false
        Kiosk.attach(this)
        applyWakeWord()

        if (!prefs.firstRunDone) firstRun()
    }

    // ---------------------------------------------------------------- WebViews

    private fun createMainWebView(): WebView {
        val w = newWebView(isMain = true)
        root.addView(w, 0, MATCH)
        web = w
        return w
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(isMain: Boolean): WebView {
        val w = WebView(this)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = 100
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            userAgentString = "$userAgentString Gecko/${BuildConfig.VERSION_NAME}"
        }
        w.setBackgroundColor(Color.BLACK)
        w.overScrollMode = View.OVER_SCROLL_NEVER
        w.isVerticalScrollBarEnabled = false
        w.isHorizontalScrollBarEnabled = false
        w.isHapticFeedbackEnabled = false
        // No native text-selection handles / context menus on a wall panel; JS hold actions still work.
        w.setOnLongClickListener { true }
        w.addJavascriptInterface(FullyBridge(this), "fully")
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = if (isMain) MainClient() else SaverClient()
        w.webChromeClient = chrome
        return w
    }

    private fun destroyWebView(w: WebView) {
        try {
            w.stopLoading()
            (w.parent as? ViewGroup)?.removeView(w)
            w.destroy()
        } catch (_: Exception) {
        }
    }

    private fun isWebUrl(uri: Uri) = uri.scheme == "http" || uri.scheme == "https"

    private inner class MainClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !isWebUrl(request.url)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (view !== web) return
            mainFrameError = false
            Kiosk.currentUrl = url
            binds.clear()
            main.removeCallbacks(loadWatchdog)
            main.postDelayed(loadWatchdog, 60_000)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== web) return
            main.removeCallbacks(loadWatchdog)
            if (!mainFrameError) hideReconnect()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view === web && !mainFrameError) Kiosk.currentUrl = url
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === web && request.isForMainFrame) mainFrameFailed(request.url.toString())
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (view === web && request.isForMainFrame && response.statusCode >= 400) mainFrameFailed(request.url.toString())
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = renderGone(view)
    }

    private inner class SaverClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !isWebUrl(request.url)
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = renderGone(view)
    }

    /** The renderer is shared, so a crash usually takes out both WebViews; each gets its own callback. */
    private fun renderGone(view: WebView): Boolean {
        when {
            view === saverWeb -> {
                saverWeb = null
                saverView = null
                Kiosk.screensaver = false
                destroyWebView(view)
                applyBrightness()
                resetIdle()
            }
            view === web -> {
                val url = Kiosk.currentUrl.ifBlank { prefs.startUrl }
                web = null
                destroyWebView(view)
                createMainWebView().loadUrl(url)
            }
            else -> destroyWebView(view)
        }
        return true
    }

    private val chrome = object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            runOnUiThread { handlePermission(request) }
        }

        // No browser dialogs on the wall.
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm(); return true
        }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel(); return true
        }

        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
            result.cancel(); return true
        }

        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm(); return true
        }

        // Hides the grey play-button placeholder WebView paints on <video> before the first frame.
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    // ------------------------------------------------------------ page errors

    private fun mainFrameFailed(url: String) {
        mainFrameError = true
        failedUrl = url
        main.removeCallbacks(loadWatchdog)
        reconnectView.visibility = View.VISIBLE
        main.removeCallbacks(retryRunnable)
        main.postDelayed(retryRunnable, 10_000)
    }

    private fun hideReconnect() {
        main.removeCallbacks(retryRunnable)
        failedUrl = null
        reconnectView.visibility = View.GONE
    }

    // ---------------------------------------------------- permissions (camera/mic)

    private fun handlePermission(request: PermissionRequest) {
        val host = request.origin?.host
        val allowedHost = Uri.parse(prefs.startUrl).host
        if (host == null || !host.equals(allowedHost, ignoreCase = true)) {
            request.deny(); return
        }
        val missing = runtimePermissionsFor(request.resources).filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            request.grant(request.resources)
        } else {
            pendingPermission?.deny()
            pendingPermission = request
            requestPermissions(missing.toTypedArray(), REQ_MEDIA)
        }
    }

    private fun runtimePermissionsFor(resources: Array<String>) = resources.mapNotNull {
        when (it) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
            else -> null
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_MEDIA -> {
                val req = pendingPermission ?: return
                pendingPermission = null
                val ok = req.resources.filter { res ->
                    runtimePermissionsFor(arrayOf(res)).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
                }
                if (ok.isEmpty()) req.deny() else req.grant(ok.toTypedArray())
            }
            REQ_NOTIFICATIONS -> askBatteryExemption()
        }
    }

    // ------------------------------------------------ screen / screensaver

    fun startScreensaver() {
        if (screensaverActive || screenOff || isFinishing) return
        main.removeCallbacks(idleRunnable)
        val url = prefs.screensaverUrl
        val v: View = if (url.isBlank()) {
            View(this).apply { setBackgroundColor(Color.BLACK) }
        } else {
            newWebView(isMain = false).also { saverWeb = it; it.loadUrl(url) }
        }
        root.addView(v, root.indexOfChild(blackView), MATCH)
        saverView = v
        Kiosk.screensaver = true
        applyBrightness()
        fire("onScreensaverStart")
    }

    fun stopScreensaver() {
        val v = saverView ?: return
        saverView = null
        Kiosk.screensaver = false
        root.removeView(v)
        saverWeb?.let { destroyWebView(it) }
        saverWeb = null
        applyBrightness()
        resetIdle()
        fire("onScreensaverStop")
    }

    fun turnScreenOff() {
        if (screenOff) return
        stopScreensaver()
        screenOff = true
        Kiosk.screenOn = false
        main.removeCallbacks(idleRunnable)
        blackView.visibility = View.VISIBLE
        applyBrightness()
        fire("screenOff")
    }

    fun turnScreenOn() {
        wakeDevice()
        stopScreensaver()
        if (!screenOff) return
        screenOff = false
        Kiosk.screenOn = true
        blackView.visibility = View.GONE
        applyBrightness()
        resetIdle()
        fire("screenOn")
    }

    fun setBrightness(value: Int) {
        val v = value.coerceIn(0, 255)
        prefs.brightness = v
        Device.setSystemBrightness(this, v)
        applyBrightness()
    }

    private fun applyBrightness() {
        val level = when {
            screenOff -> 0
            screensaverActive -> prefs.screensaverBrightness
            else -> prefs.brightness
        }
        window.attributes = window.attributes.apply {
            screenBrightness = if (level < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else level / 255f
        }
    }

    /** Wakes a panel whose display was really turned off (power button / timeout). */
    @Suppress("DEPRECATION")
    private fun wakeDevice() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isInteractive) return
        try {
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "Gecko:wake"
            ).acquire(3_000)
        } catch (_: Exception) {
        }
    }

    private fun resetIdle() {
        main.removeCallbacks(idleRunnable)
        val t = prefs.screensaverTimeout
        if (t > 0 && isResumedNow && !screenOff && !screensaverActive) main.postDelayed(idleRunnable, t * 1000L)
    }

    /** Re-read settings after they changed (settings screen, fully.set*Setting, HTTP API). */
    fun applySettings() {
        applyBrightness()
        resetIdle()
        applyWakeWord()
    }

    // ------------------------------------------------------------ wake word

    /** "Hey Home" etc. on-device; the page (assist-fab.js) owns the conversation once woken. wakeWord=off mutes it. */
    private fun applyWakeWord() {
        val on = prefs.get(Prefs.WAKE_WORD) != "off" && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (on && wake == null) {
            wake = WakeWord(this,
                onWake = { name -> main.post { wakeHit(name) } },
                onAudio = { pcm -> main.post { web?.evaluateJavascript("window.__assistPcm&&__assistPcm('$pcm')", null) } },
            ).also { it.start() }
        } else if (!on && wake != null) {
            wake?.stop(); wake = null
        }
    }

    private fun wakeHit(name: String) {
        turnScreenOn()
        resetIdle()
        main.removeCallbacks(wakeTimeout)
        main.postDelayed(wakeTimeout, 20_000)   // the page normally calls fully.wakeDone() well before this
        val w = web ?: return wakeDone()
        w.evaluateJavascript("window.__assistWake?__assistWake('$name'):false") { if (it != "true") wakeDone() }
    }

    /** The sheet wants the mic again ("Talk again", or re-woken while open). */
    fun wakeListen() {
        val w = wake ?: return
        w.streaming = true
        main.removeCallbacks(wakeTimeout)
        main.postDelayed(wakeTimeout, 20_000)
    }

    fun wakeDone() {
        main.removeCallbacks(wakeTimeout)
        wake?.streaming = false
    }

    fun loadStartUrl() = loadUrl(prefs.startUrl)

    fun loadUrl(url: String) {
        web?.loadUrl(url) ?: createMainWebView().loadUrl(url)
    }

    fun reload() {
        if (mainFrameError) retryRunnable.run() else web?.reload()
    }

    // ---------------------------------------------------- Fully-style events

    fun bind(event: String, js: String) {
        val list = binds.getOrPut(event) { mutableListOf() }
        if (js !in list && list.size < 20) list += js
    }

    private fun fire(event: String) {
        val w = web ?: return
        binds[event]?.forEach { w.evaluateJavascript(it, null) }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / scale
            val plug = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            if (lastBattery >= 0 && level != lastBattery) fire("onBatteryLevelChanged")
            if (lastPlug >= 0 && plug != lastPlug) {
                fire(
                    when (plug) {
                        0 -> "unplugged"
                        BatteryManager.BATTERY_PLUGGED_USB -> "pluggedUSB"
                        else -> "pluggedAC"
                    }
                )
            }
            lastBattery = level
            lastPlug = plug
        }
    }

    private fun registerBattery() {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(batteryReceiver, filter)
        }
    }

    private fun registerNetwork() {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    fire("networkReconnect")
                    if (mainFrameError) {
                        main.removeCallbacks(retryRunnable)
                        main.postDelayed(retryRunnable, 1_500)
                    }
                }
            }
        }
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------- input handling

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            checkCornerTap(ev)
            if (screenOff || screensaverActive) {
                // The waking touch must not also click whatever is under it on the dashboard.
                swallowGesture = true
                if (screenOff) turnScreenOn() else stopScreensaver()
                return true
            }
            swallowGesture = false
        }
        if (swallowGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowGesture = false
            return true
        }
        resetIdle()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        resetIdle()
        return super.dispatchKeyEvent(event)
    }

    private fun checkCornerTap(ev: MotionEvent) {
        val size = 80 * resources.displayMetrics.density
        if (ev.rawX > size || ev.rawY > size) return
        val now = SystemClock.uptimeMillis()
        cornerTaps.addLast(now)
        while (cornerTaps.isNotEmpty() && now - cornerTaps.first() > 3_000) cornerTaps.removeFirst()
        if (cornerTaps.size >= 7) {
            cornerTaps.clear()
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    @Deprecated("Kiosk: Back only walks WebView history, never leaves the app")
    override fun onBackPressed() {
        web?.takeIf { it.canGoBack() }?.goBack()
    }

    // ------------------------------------------------------------ lifecycle

    override fun onResume() {
        super.onResume()
        isResumedNow = true
        hideSystemUi()
        applyBrightness()
        resetIdle()
    }

    override fun onPause() {
        isResumedNow = false
        main.removeCallbacks(idleRunnable)
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onDestroy() {
        Kiosk.detach(this)
        main.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        netCallback?.let {
            try {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        pendingPermission?.deny()
        wake?.stop()
        saverWeb?.let { destroyWebView(it) }
        web?.let { destroyWebView(it) }
        saverWeb = null
        web = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    private fun startKioskService() {
        try {
            startForegroundService(Intent(this, KioskService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun firstRun() {
        prefs.firstRunDone = true
        prefs.token // generate now so it is ready for the settings screen
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        } else {
            askBatteryExemption()
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        if (Device.ignoringBatteryOptimisations(this)) return
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
        }
    }

    companion object {
        private val MATCH: FrameLayout.LayoutParams
            get() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        private const val REQ_MEDIA = 1
        private const val REQ_NOTIFICATIONS = 2
    }
}
