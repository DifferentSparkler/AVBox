package com.github.avbox.osc.diag

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * RK3566 等设备启动闪退的二分定位开关与日志。
 *
 * 仅诊断构建（-PavboxDiag=true，BuildConfig.DIAG=true）会走这里，正常构建不调用。
 * 默认所有阶段全关：只显示空白诊断页。用户在诊断页打开某个阶段并点“保存并重启”后，
 * armed 只对下一次启动生效（运行前先清除），这样某个阶段把进程弄崩后，
 * 下一次打开仍能回到诊断页关掉它，不会陷入闪退死循环。
 * 每一步都 append 到 getExternalFilesDir(null)/diag.log 并 flush + sync，
 * native 崩溃时日志最后一行 START 就是出事阶段。
 */
object Diag {
    const val PREFS = "avbox_diag"
    private const val KEY_ARMED = "armed_once"

    /** 阶段 key -> 显示名，顺序即启动时执行顺序。 */
    val STAGES: List<Pair<String, String>> = listOf(
        "compose_hw" to "Compose 空界面 (硬件加速开, 点按钮进入)", "compose_nohw" to "Compose 空界面 (硬件加速关, 点按钮进入)", "kv" to "KV/MMKV + 语言 (attachBaseContext)",
        "coui" to "COUI initialize",
        "params" to "initParams (ApiConfig/播放设置)",
        "net" to "网络栈 (HttpClients/Epg/ControlManager)",
        "appdata" to "AppDataManager (数据库目录)",
        "autosize" to "AutoSize",
        "quickjs" to "QuickJS",
        "vodimages" to "VodImages + 缓存清理线程",
        "chaquopy" to "Chaquopy Python",
        "thunder" to "迅雷 XLTaskHelper",
        "webview" to "WebView 预热",
        "coui_blur" to "COUI/RenderEffect 模糊", "tv" to "TV 模式分支 (UiMode/leanback/横屏)",
    )

    @Volatile var armedThisLaunch: Boolean = false
        private set

    @Volatile var logFile: File? = null; @Volatile var internalLogFile: File? = null
        private set

    private var prefs: SharedPreferences? = null
    private var handlerInstalled = false

    fun init(context: Context) {
        val app = context.applicationContext ?: context
        val dir = try { app.getExternalFilesDir(null) } catch (t: Throwable) { null }
            ?: app.filesDir
        try { dir.mkdirs() } catch (t: Throwable) { }
        logFile = File(dir, "diag.log"); internalLogFile = File(app.filesDir, "diag.log")
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val armed = prefs?.getBoolean(KEY_ARMED, false) == true
        armedThisLaunch = armed

fun diagWrite(f: File, message: String) {
    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
    try {
        FileOutputStream(f, true).use { out ->
            out.write(("$ts $message\n").toByteArray(Charsets.UTF_8))
            out.flush()
            try { out.fd.sync() } catch (t: Throwable) { }
        }
    } catch (t: Throwable) { }
}

/** API30+ ApplicationExitInfo：上次进程为何退出（native crash/ANR/低内存等），反射避免旧系统问题。 */
fun diagExitInfo(context: Context) {
    if (Build.VERSION.SDK_INT < 30) { Diag.log("exitInfo skipped sdk=${Build.VERSION.SDK_INT}"); return }
    try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE)
        val list = am.javaClass.getMethod(
            "getHistoricalProcessExitReasons", String::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ).invoke(am, context.packageName, 0, 5) as List<*>
        val names = mapOf(0 to "UNKNOWN", 1 to "EXIT_SELF", 2 to "SIGNALED", 3 to "LOW_MEMORY", 4 to "CRASH", 5 to "CRASH_NATIVE", 6 to "ANR", 7 to "INITIALIZATION_FAILURE", 8 to "PERMISSION_CHANGE", 9 to "EXCESSIVE_RESOURCE_USAGE", 10 to "USER_REQUESTED", 11 to "USER_STOPPED", 12 to "DEPENDENCY_DIED", 13 to "OTHER")
        Diag.log("exitInfo count=${list.size}")
        list.forEach { info ->
            if (info == null) return@forEach
            fun g(name: String): Any? = try { info.javaClass.getMethod(name).invoke(info) } catch (t: Throwable) { "?" }
            val reason = (g("getReason") as? Int) ?: -1
            Diag.log("exitInfo reason=$reason(${names[reason]}) status=${g("getStatus")} importance=${g("getImportance")} pss=${g("getPss")} rss=${g("getRss")} ts=${g("getTimestamp")} process=${g("getProcessName")} desc=${g("getDescription")}")
        }
    } catch (t: Throwable) {
        Diag.log("exitInfo failed: $t")
    }
}
        if (armed) {
            // 先清除再运行：崩了下次也能进诊断页。
            prefs?.edit()?.putBoolean(KEY_ARMED, false)?.commit()
        }
        installCrashHandler()
        log("==== diag session start pid=${Process.myPid()} armed=$armed")
        log(
            "device=${Build.MANUFACTURER} ${Build.MODEL} board=${Build.BOARD} " +
                "hardware=${Build.HARDWARE} android=${Build.VERSION.RELEASE} " +
                "sdk=${Build.VERSION.SDK_INT} abis=${Build.SUPPORTED_ABIS.joinToString()}"
        )
        log("package=${app.packageName} log=${logFile?.absolutePath}")
        log("switches=" + STAGES.joinToString { it.first + "=" + enabled(it.first) }); diagExitInfo(app)
    }

    fun enabled(key: String): Boolean = prefs?.getBoolean("stage_$key", false) == true

    fun save(context: Context, values: Map<String, Boolean>, arm: Boolean) {
        val p = prefs ?: context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { prefs = it }
        val e = p.edit()
        values.forEach { (k, v) -> e.putBoolean("stage_$k", v) }
        e.putBoolean(KEY_ARMED, arm)
        e.commit()
        log("switches saved arm=$arm " + values.entries.joinToString { it.key + "=" + it.value })
    }

    /** 已武装且该阶段打开时才执行；START 先落盘，崩溃后最后一行即定位。 */
    fun stage(key: String, block: () -> Unit) {
        if (!armedThisLaunch) {
            log("SKIP $key (not armed, default blank page)")
            return
        }
        if (!enabled(key)) {
            log("SKIP $key (switch off)")
            return
        }
        log("START $key")
        val t0 = System.currentTimeMillis()
        try {
            block()
            log("OK $key dt=${System.currentTimeMillis() - t0}ms")
        } catch (t: Throwable) {
            log("FAIL $key dt=${System.currentTimeMillis() - t0}ms\n" + stack(t))
        }
    }

    fun clearLog() {
        try { logFile?.writeText(""); internalLogFile?.writeText("") } catch (t: Throwable) { }
        log("diag.log cleared")
    }

    @Synchronized
    fun log(message: String) {
        for (f in listOfNotNull(logFile, internalLogFile).distinct()) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        try {
            FileOutputStream(f, true).use { out ->
                out.write(("$ts $message\n").toByteArray(Charsets.UTF_8))
                out.flush()
                try { out.fd.sync() } catch (t: Throwable) { }
            }
        } catch (t: Throwable) {
            } // 日志本身失败不能再把诊断页弄崩。
        }
    }

    private fun installCrashHandler() {
        if (handlerInstalled) return
        handlerInstalled = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            log("UNCAUGHT thread=${thread.name}\n" + stack(t))
            if (prev != null) prev.uncaughtException(thread, t)
            else Process.killProcess(Process.myPid())
        }
    }

    private fun stack(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }
}
