package com.github.avbox.osc.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import tv.danmaku.ijk.media.player.IjkMediaPlayer

/** IJK 第三播放核心开关（独立 SharedPreferences，与 ArtPlayer 开关互斥使用时 IJK 优先）。 */
object IjkPlayerPrefs {
    private const val NAME = "ijkplayer"
    private const val KEY_ENABLED = "enabled"
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
    }
}

/** IJK 独立播放页：IjkMediaPlayer + SurfaceView，支持请求头、续播位置、遥控器控制。 */
class IjkPlayerActivity : Activity(), SurfaceHolder.Callback {
    private var player: IjkMediaPlayer? = null
    private lateinit var surfaceView: SurfaceView
    private var prepared = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isEmpty()) { finish(); return }
        val headers = ArtPlayerActivity.parseHeaders(intent.getStringExtra(EXTRA_HEADERS).orEmpty())
        val startMs = intent.getLongExtra(EXTRA_START_MS, 0)
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(surfaceView, FrameLayout.LayoutParams(-1, -1))
        })
        hideSystemUi()
        try {
            IjkMediaPlayer.loadLibrariesOnce(null)
            IjkMediaPlayer.native_profileBegin("libijkplayer.so")
            player = IjkMediaPlayer().apply {
                setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 1)
                setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1)
                setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1)
                setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "http-detect-range-support", 0)
                setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1)
                setOption(IjkMediaPlayer.OPT_CATEGORY_CODEC, "skip_loop_filter", 48)
                headers["User-Agent"]?.let { setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "user_agent", it) }
                val headerText = headers.entries.joinToString("\r\n") { it.key + ": " + it.value }
                if (headerText.isNotEmpty()) setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "headers", headerText + "\r\n")
                setOnPreparedListener {
                    prepared = true
                    if (startMs > 3000) seekTo(startMs)
                    start()
                }
                setOnErrorListener { _, what, extra ->
                    Toast.makeText(this@IjkPlayerActivity, "IJK 播放失败：$what/$extra", Toast.LENGTH_LONG).show()
                    finishWithResult("ijk error $what/$extra")
                    true
                }
                setOnCompletionListener { finishWithResult(null) }
                setDataSource(url)
                prepareAsync()
            }
        } catch (e: Throwable) {
            Toast.makeText(this, "IJK 初始化失败：${e.message}", Toast.LENGTH_LONG).show()
            finishWithResult(e.message)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) { player?.setSurface(holder.surface) }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { player?.setSurface(null) }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val p = player
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                    if (p != null && prepared) { if (p.isPlaying) p.pause() else p.start() }; return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { p?.start(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { p?.pause(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (p != null && prepared) p.seekTo(p.currentPosition + 15000); return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (p != null && prepared) p.seekTo(maxOf(0, p.currentPosition - 15000)); return true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { finishWithResult(null); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun finishWithResult(error: String?) {
        val p = player
        val data = Intent()
            .putExtra(EXTRA_POSITION_MS, p?.currentPosition ?: 0)
            .putExtra(EXTRA_DURATION_MS, p?.duration ?: 0)
        if (error != null) data.putExtra(EXTRA_ERROR, error)
        getSharedPreferences("ijkplayer", MODE_PRIVATE).edit()
            .putLong("last_position_ms", p?.currentPosition ?: 0)
            .putLong("last_duration_ms", p?.duration ?: 0).apply()
        setResult(if (error == null) RESULT_OK else RESULT_CANCELED, data)
        finish()
    }

    override fun onPause() { super.onPause(); runCatching { player?.pause() } }
    override fun onDestroy() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { IjkMediaPlayer.native_profileEnd() }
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
            Intent(context, IjkPlayerActivity::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_HEADERS, headers)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_START_MS, startMs)
    }
}
