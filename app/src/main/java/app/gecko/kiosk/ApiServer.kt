package app.gecko.kiosk

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Minimal token-protected HTTP/1.1 GET API for Home Assistant (rest_command).
 * Deliberately tiny: fixed routes, no file access, no shell, bounded request size.
 */
class ApiServer(private val ctx: Context) {
    @Volatile private var running = false
    @Volatile private var server: ServerSocket? = null
    private val prefs = Prefs(ctx)
    private val pool: ExecutorService =
        ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, LinkedBlockingQueue(32)).apply { allowCoreThreadTimeOut(true) }

    fun start() {
        running = true
        thread(name = "kiosk-api", isDaemon = true) {
            while (running) {
                try {
                    ServerSocket().use { ss ->
                        ss.reuseAddress = true
                        ss.bind(InetSocketAddress(PORT))
                        server = ss
                        while (running) {
                            val client = ss.accept()
                            try {
                                pool.execute { handle(client) }
                            } catch (_: RejectedExecutionException) {
                                client.close()
                            }
                        }
                    }
                } catch (_: Exception) {
                    if (running) Thread.sleep(5_000) // port busy or socket dropped: rebind
                }
            }
        }
    }

    fun stop() {
        running = false
        try {
            server?.close()
        } catch (_: Exception) {
        }
        pool.shutdownNow()
    }

    private fun handle(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 5_000
                val input = s.getInputStream().buffered()
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                var total = requestLine.length
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    total += line.length
                    if (total > MAX_HEAD || headers.size > 64) {
                        respond(s, 431, err("request too large")); return
                    }
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                val (code, body) = when {
                    parts.size < 2 -> 400 to err("bad request")
                    parts[0] != "GET" -> 405 to err("GET only")
                    else -> route(parts[1], headers)
                }
                respond(s, code, body)
            }
        } catch (_: Exception) {
        }
    }

    private fun route(target: String, headers: Map<String, String>): Pair<Int, JSONObject> {
        val q = target.indexOf('?')
        val path = (if (q >= 0) target.substring(0, q) else target).trimEnd('/').ifEmpty { "/" }
        val params = parseQuery(if (q >= 0) target.substring(q + 1) else "")

        if (!tokenOk(params["token"] ?: headers["x-token"])) return 401 to err("unauthorized")

        return when (path) {
            "/status" -> 200 to status()
            "/screen/on" -> act { it.turnScreenOn() }
            "/screen/off" -> act { it.turnScreenOff() }
            "/screensaver/start" -> act { it.startScreensaver() }
            "/screensaver/stop" -> act { it.stopScreensaver() }
            "/reload" -> act { it.reload() }
            "/brightness" -> {
                val v = params["value"]?.trim()?.toIntOrNull()
                if (v == null || v !in 0..255) 400 to err("value must be 0-255") else act { it.setBrightness(v) }
            }
            "/load" -> {
                val url = params["url"].orEmpty()
                if (!url.startsWith("http://") && !url.startsWith("https://")) 400 to err("url must be http(s)")
                else act { it.loadUrl(url) }
            }
            "/settings/set" -> {
                val key = params["key"].orEmpty()
                val value = params["value"]
                if (key !in Prefs.API_WRITABLE || value == null) {
                    400 to err("key must be one of ${Prefs.API_WRITABLE.joinToString()}")
                } else {
                    if (key == Prefs.BRIGHTNESS) {
                        val v = value.trim().toIntOrNull()?.coerceIn(0, 255) ?: return 400 to err("value must be 0-255")
                        act { it.setBrightness(v) }
                    } else {
                        prefs.set(key, value)
                        Kiosk.activity?.let { a -> a.runOnUiThread { a.applySettings() } }
                        200 to ok()
                    }
                }
            }
            "/toast" -> {
                Kiosk.toast(ctx, params["text"].orEmpty())
                200 to ok()
            }
            else -> 404 to err("not found")
        }
    }

    private fun act(block: (KioskActivity) -> Unit): Pair<Int, JSONObject> {
        Kiosk.control(ctx, block)
        return 200 to ok()
    }

    private fun status() = JSONObject().apply {
        put("battery", Device.batteryLevel(ctx))
        put("plugged", Device.isPlugged(ctx))
        put("brightness", prefs.brightness.takeIf { it >= 0 } ?: Device.systemBrightness(ctx))
        put("screenOn", Kiosk.screenOn)
        put("screensaver", Kiosk.screensaver)
        put("currentUrl", Kiosk.currentUrl)
        put("startUrl", prefs.startUrl)
        put("screensaverUrl", prefs.screensaverUrl)
        put("timeToScreensaver", prefs.screensaverTimeout)
        put("appVersion", BuildConfig.VERSION_NAME)
        put("ip", Device.ipv4())
        put("deviceName", Device.deviceName(ctx))
        put("kioskRunning", Kiosk.activity != null)
    }

    private fun tokenOk(given: String?): Boolean {
        if (given.isNullOrEmpty()) return false
        return MessageDigest.isEqual(given.toByteArray(), prefs.token.toByteArray())
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)

    private fun parseQuery(q: String): Map<String, String> = q.split('&')
        .filter { it.isNotEmpty() }
        .associate {
            val i = it.indexOf('=')
            val k = if (i >= 0) it.substring(0, i) else it
            val v = if (i >= 0) it.substring(i + 1) else ""
            decode(k) to decode(v)
        }

    private fun decode(s: String) = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }

    /** Reads one CRLF/LF line, refusing to buffer more than MAX_LINE bytes. */
    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > MAX_LINE) throw IllegalStateException("line too long")
        }
        return buf.toString("ISO-8859-1")
    }

    private fun respond(s: Socket, code: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 431 -> "Request Header Fields Too Large"; else -> "Error"
        }
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val out = s.getOutputStream()
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    companion object {
        const val PORT = 2323
        private const val MAX_LINE = 8 * 1024
        private const val MAX_HEAD = 16 * 1024
    }
}
