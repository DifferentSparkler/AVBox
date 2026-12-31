package com.github.avbox.osc.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** ArtPlayer 备选播放核心开关（独立 SharedPreferences，避免侵入现有设置模型）。 */
object ArtPlayerPrefs {
    private const val NAME = "artplayer"
    private const val KEY_ENABLED = "enabled"
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
    }
    fun isSupported(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mp4")
    }
}

/**
 * 独立 ArtPlayer 播放页（旁路，不进入 PlaybackService/PlaybackEngine）。
 * 入参：已解析 URL、请求头(JSON 字符串或 key:value 行)、标题、续播位置(毫秒)。
 * 结果：RESULT_OK + position_ms/duration_ms，供调用方写历史记录。
 */
class ArtPlayerActivity : Activity() {
    private lateinit var webView: WebView
    private var proxy: LocalMediaProxy? = null
    private var lastPositionMs: Long = 0
    private var lastDurationMs: Long = 0
    private var finishedWithError = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isEmpty() || !ArtPlayerPrefs.isSupported(url)) {
            Toast.makeText(this, "ArtPlayer 仅支持 m3u8/mp4，已回退", Toast.LENGTH_SHORT).show()
            setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR, "unsupported"))
            finish(); return
        }
        val headers = parseHeaders(intent.getStringExtra(EXTRA_HEADERS).orEmpty())
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val startMs = intent.getLongExtra(EXTRA_START_MS, 0)
        val localProxy = LocalMediaProxy(headers).also { proxy = it; it.start() }
        val proxied = localProxy.proxyUrl(url)
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setBackgroundColor(0xFF000000.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false
            }
            addJavascriptInterface(Bridge(), "AndroidArt")
        }
        setContentView(FrameLayout(this).apply { addView(webView) })
        hideSystemUi()
        val page = "file:///android_asset/artplayer/player.html" +
            "?url=" + Uri.encode(proxied) +
            "&title=" + Uri.encode(title) +
            "&start=" + (startMs / 1000.0)
        webView.loadUrl(page)
    }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    inner class Bridge {
        @JavascriptInterface fun onProgress(positionSec: Double, durationSec: Double) {
            lastPositionMs = (positionSec * 1000).toLong()
            lastDurationMs = (durationSec * 1000).toLong()
            getSharedPreferences("artplayer", MODE_PRIVATE).edit()
                .putLong("last_position_ms", lastPositionMs)
                .putLong("last_duration_ms", lastDurationMs).apply()
        }
        @JavascriptInterface fun onEnded() { runOnUiThread { finishWithResult() } }
        @JavascriptInterface fun onError(message: String) {
            runOnUiThread {
                finishedWithError = true
                Toast.makeText(this@ArtPlayerActivity, "ArtPlayer 播放失败：$message", Toast.LENGTH_LONG).show()
                finishWithResult(message)
            }
        }
        @JavascriptInterface fun onBack() { runOnUiThread { finishWithResult() } }
    }

    private fun finishWithResult(error: String? = null) {
        val data = Intent()
            .putExtra(EXTRA_POSITION_MS, lastPositionMs)
            .putExtra(EXTRA_DURATION_MS, lastDurationMs)
        if (error != null) data.putExtra(EXTRA_ERROR, error)
        setResult(if (error == null) RESULT_OK else RESULT_CANCELED, data)
        finish()
    }

    /** 原生拦截遥控器按键，转给 JS 播放器。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val js = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> "toggle"
                KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
                KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "forward"
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> "backward"
                KeyEvent.KEYCODE_DPAD_UP -> "volumeUp"
                KeyEvent.KEYCODE_DPAD_DOWN -> "volumeDown"
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { finishWithResult(); return true }
                else -> null
            }
            if (js != null && ::webView.isInitialized) {
                webView.evaluateJavascript("window.artControl && window.artControl('$js')", null)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() { super.onPause(); if (::webView.isInitialized) webView.onPause() }
    override fun onResume() { super.onResume(); if (::webView.isInitialized) webView.onResume(); hideSystemUi() }
    override fun onDestroy() {
        proxy?.stop()
        if (::webView.isInitialized) { webView.stopLoading(); webView.destroy() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_HEADERS = "headers"
        const val EXTRA_TITLE = "title"
        const val EXTRA_START_MS = "start_ms"
        const val EXTRA_POSITION_MS = "position_ms"
        const val EXTRA_DURATION_MS = "duration_ms"
        const val EXTRA_ERROR = "error"
        fun createIntent(context: Context, url: String, headers: String, title: String, startMs: Long): Intent =
            Intent(context, ArtPlayerActivity::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_HEADERS, headers)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_START_MS, startMs)
        fun parseHeaders(raw: String): Map<String, String> {
            val text = raw.trim(); if (text.isEmpty()) return emptyMap()
            val result = linkedMapOf<String, String>()
            if (text.startsWith("{")) {
                val regex = Regex("\"([^\"]+)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
                regex.findAll(text).forEach { m ->
                    result[m.groupValues[1]] = m.groupValues[2].replace("\\\\\"", "\"").replace("\\\\/", "/")
                }
            } else {
                text.lines().forEach { line ->
                    val i = line.indexOf(':')
                    if (i > 0) result[line.substring(0, i).trim()] = line.substring(i + 1).trim()
                }
            }
            return result
        }
    }
}

/** 本地 HTTP 代理：注入 UA/Referer/Cookie、处理重定向、改写 m3u8、加 CORS、透传 Range。 */
class LocalMediaProxy(private val headers: Map<String, String>) {
    private var server: ServerSocket? = null
    @Volatile private var running = false
    private val pool = Executors.newCachedThreadPool()
    val port: Int get() = server?.localPort ?: 0
    fun start() {
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = socket; running = true
        thread(name = "artplayer-proxy", isDaemon = true) {
            while (running) {
                try { val client = socket.accept(); pool.execute { handle(client) } }
                catch (_: Exception) { if (!running) break }
            }
        }
    }
    fun stop() { running = false; runCatching { server?.close() }; pool.shutdownNow() }
    fun proxyUrl(url: String): String =
        "http://127.0.0.1:$port/proxy?u=" + URLEncoder.encode(url, "UTF-8")

    private fun handle(client: Socket) {
        client.use { socket ->
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), "ISO-8859-1"))
            val requestLine = reader.readLine() ?: return
            val requestHeaders = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) requestHeaders[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val path = requestLine.split(' ').getOrNull(1).orEmpty()
            val out = socket.getOutputStream()
            if (requestLine.startsWith("OPTIONS")) { writeHead(out, 204, "No Content", emptyMap()); return }
            val target = URLDecoder.decode(path.substringAfter("u=", "").substringBefore('&'), "UTF-8")
            if (target.isEmpty()) { writeHead(out, 400, "Bad Request", emptyMap()); return }
            fetch(target, requestHeaders, out, 0)
        }
    }

    private fun fetch(target: String, requestHeaders: Map<String, String>, out: OutputStream, depth: Int) {
        if (depth > 5) { writeHead(out, 502, "Bad Gateway", emptyMap()); return }
        val conn = (URL(target).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000; readTimeout = 30000
            setRequestProperty("User-Agent", headers["User-Agent"] ?: headers["user-agent"] ?: "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            headers.forEach { (k, v) -> if (!k.equals("User-Agent", true)) setRequestProperty(k, v) }
            requestHeaders["range"]?.let { setRequestProperty("Range", it) }
        }
        try {
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                if (!location.isNullOrEmpty()) {
                    fetch(URL(URL(target), location).toString(), requestHeaders, out, depth + 1); return
                }
            }
            val contentType = conn.contentType ?: "application/octet-stream"
            val isM3u8 = target.substringBefore('?').lowercase().endsWith(".m3u8") ||
                contentType.contains("mpegurl", true)
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            if (stream == null) { writeHead(out, code, conn.responseMessage ?: "", emptyMap()); return }
            if (isM3u8 && code in 200..299) {
                val text = stream.bufferedReader(Charsets.UTF_8).readText()
                val rewritten = rewriteM3u8(text, target)
                val bytes = rewritten.toByteArray(Charsets.UTF_8)
                writeHead(out, 200, "OK", mapOf(
                    "Content-Type" to "application/vnd.apple.mpegurl",
                    "Content-Length" to bytes.size.toString()))
                out.write(bytes); out.flush(); return
            }
            val respHeaders = mutableMapOf("Content-Type" to contentType)
            conn.getHeaderField("Content-Length")?.let { respHeaders["Content-Length"] = it }
            conn.getHeaderField("Content-Range")?.let { respHeaders["Content-Range"] = it }
            respHeaders["Accept-Ranges"] = "bytes"
            writeHead(out, code, conn.responseMessage ?: "OK", respHeaders)
            stream.use { input -> input.copyTo(out, 64 * 1024) }
            out.flush()
        } catch (e: Exception) {
            runCatching { writeHead(out, 502, "Bad Gateway", emptyMap()) }
        } finally { conn.disconnect() }
    }

    private fun rewriteM3u8(text: String, base: String): String {
        val baseUrl = URL(base)
        return text.lines().joinToString("\n") { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> raw
                line.startsWith("#") -> raw.replace(Regex("URI=\"([^\"]+)\"")) { m ->
                    "URI=\"" + proxyUrl(URL(baseUrl, m.groupValues[1]).toString()) + "\""
                }
                else -> proxyUrl(URL(baseUrl, line).toString())
            }
        }
    }

    private fun writeHead(out: OutputStream, code: Int, message: String, headers: Map<String, String>) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(message).append("\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: *\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1)); out.flush()
    }
}
