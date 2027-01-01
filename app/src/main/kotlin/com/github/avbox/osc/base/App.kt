package com.github.avbox.osc.base

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.StrictMode
import android.os.SystemClock

import com.github.catvod.crawler.JsLoader
import com.github.catvod.crawler.js.AppJsHost
import com.github.catvod.crawler.js.JsHosts
import com.github.catvod.net.OkDns
import com.github.catvod.net.OkHttp
import com.github.avbox.osc.BuildConfig
import com.github.avbox.osc.data.AppDataManager
import com.github.avbox.osc.data.settings.PlaybackSettingsStore
import com.github.avbox.osc.io.FileUtils
import com.github.avbox.osc.io.LocalSourceTree
import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.net.StreamProxy
import com.github.avbox.osc.net.SuperParse
import com.github.avbox.osc.platform.AndroidPlatformEnv
import com.github.avbox.osc.platform.AndroidPlatformUi
import com.github.avbox.osc.api.ApiConfig
import com.github.avbox.osc.ui.platform.DohOptions
import com.github.avbox.osc.ui.platform.ParseListSource
import com.github.avbox.osc.ui.theme.AvboxCouiStyle
import com.github.avbox.osc.server.ControlManager
import com.github.avbox.osc.server.LocalFileOpener
import com.github.avbox.osc.sourcedata.AppSourceRegistry
import com.github.avbox.osc.sourcedata.SourceQueries
import com.github.avbox.osc.sourcedata.SourceViewModel
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.ActivityStack
import com.github.avbox.osc.util.EpgUtil
import com.github.avbox.osc.util.KVKeys
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.LanguageManager
import com.github.avbox.osc.util.AppLocale
import com.github.avbox.osc.util.Probe
import com.github.avbox.osc.util.SSL.SSLSocketFactoryCompat
import com.github.avbox.osc.util.VodImages
import com.github.avbox.shared.core.PlatformEnv
import com.itos.coui.theme.Coui
import com.whl.quickjs.android.QuickJSLoader

import me.jessyan.autosize.AutoSizeConfig
import me.jessyan.autosize.unit.Subunits

class App : Application() {

    override fun attachBaseContext(base: Context) {
        if (BuildConfig.DIAG) { val diag = com.github.avbox.osc.diag.Diag; diag.init(base); diag.stage("kv") { diagKv(base) }; super.attachBaseContext(base); diag.log("attachBaseContext diag done"); return }; Probe.step("kvInit") {
            AndroidPlatformEnv.install(base)
            KV.install(PlatformEnv.current().store)
            LanguageManager.applyProcessLocale()
            AppLocale.install { LanguageManager.resolve() }
        }
        super.attachBaseContext(LanguageManager.wrap(base))
    }

    private var bootLastMs = 0L

    private fun bootMark(step: String) {
        if (!BuildConfig.DEBUG) return
        val now = SystemClock.elapsedRealtime()
        AppLog.i("echo-boot $step dt=" + (now - bootLastMs) + "ms")
        bootLastMs = now
    }

    override fun onCreate() { if (BuildConfig.DIAG) { super.onCreate(); diagOnCreate(this); return }
        super.onCreate()
        bootLastMs = SystemClock.elapsedRealtime()
        installStrictMode()
        bootMark("installStrictMode")
        AppContextHolder.install(this)
        AndroidPlatformUi.install(this)
        Probe.trace("boot:coui") { Coui.initialize(defaultStyle = AvboxCouiStyle()) }
        bootMark("coui")
        initParams()
        bootMark("initParams")
        installNet()
        AppSourceRegistry.install()
        SourceQueries.install { SourceViewModel() }
        Probe.trace("boot:httpClients") { HttpClients.init() }
        bootMark("httpClients")
        Probe.trace("boot:epgUtil") { EpgUtil.init() }
        bootMark("epgUtil")
        Probe.trace("boot:controlManager") {
            ControlManager.init()
            LocalFileOpener.provider = { path -> LocalSourceTree.open(this, path) }
        }
        bootMark("controlManager")
        Probe.trace("boot:appDataManager") { AppDataManager.init(getDatabasePath("tvbox").parentFile ?: filesDir) }
        bootMark("appDataManager")
        Probe.trace("boot:autoSize") {
            AutoSizeConfig.getInstance().setCustomFragment(true).unitsManager
                .setSupportDP(false)
                .setSupportSP(false)
                .setSupportSubunits(Subunits.MM)
        }
        bootMark("autoSize")
        Probe.trace("boot:quickJSLoader") { loadQuickJs() }
        bootMark("quickJSLoader")
        Probe.trace("boot:vodImages") { VodImages.init() }
        bootMark("vodImages")
        Thread({
            FileUtils.ensureNoMediaMarker()
            Probe.trace("boot:cleanPlayerCache") { FileUtils.cleanPlayerCache() }
            Probe.trace("boot:purgeLegacyImageCache") { VodImages.purgeLegacyDiskCaches() }
            FileUtils.migrateLegacySpiderCache()
        }, "exo-cache-boot").start()
        bootMark("onCreateDone")
    }

    internal fun loadQuickJs() {
        val previous = StrictMode.allowThreadDiskReads()
        try {
            try { QuickJSLoader.init() } catch (t: Throwable) { CrashLog.write(this, "quickJSLoader", t) }
        } finally {
            StrictMode.setThreadPolicy(previous)
        }
    }

    internal fun installNet() {
        HttpClients.sslSocketFactoryProvider = { SSLSocketFactoryCompat(it) }
        HttpClients.clientsInvalidator = { OkHttp.reset() }
        OkHttp.baseClientProvider = { HttpClients.defaultClient }
        OkHttp.noRedirectClientProvider = { HttpClients.noRedirectClient }
        OkHttp.proxySelectorProvider = { HttpClients.proxySelector() }
        OkHttp.proxyAuthenticatorProvider = { HttpClients.proxyAuthenticator() }
        OkDns.dnsOverHttpsProvider = { HttpClients.dnsOverHttps }
        VodImages.dnsProvider = { HttpClients.defaultClient?.dns }
        StreamProxy.superParseLoader = { flag, url -> SuperParse.loadHtml(flag, url) }
        DohOptions.provider = { HttpClients.dnsHttpsList }
        ParseListSource.provider = { ApiConfig.get().parseBeanList.toList() }
        JsHosts.install(AppJsHost)
    }

    internal fun initParams() {
        KV.put(KVKeys.PLAYER_IS_LIVE, false)
        PlaybackSettingsStore.normalizePlayType()
    }

    private fun installStrictMode() {
        if (!BuildConfig.DEBUG) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedSqlLiteObjects()
                .detectLeakedClosableObjects()
                .detectActivityLeaks()
                .detectFileUriExposure()
                .penaltyLog()
                .build()
        )
    }

    override fun onTerminate() {
        super.onTerminate()
        JsLoader.destroy()
    }
}


object CrashLog {
    @Volatile private var installed = false
    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext ?: context
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            write(appContext, "uncaught:" + thread.name, error)
            if (previous != null) previous.uncaughtException(thread, error) else { android.os.Process.killProcess(android.os.Process.myPid()); System.exit(10) }
        }
        write(appContext, "install", null)
    }
    fun write(context: Context, step: String, error: Throwable?) {
        try {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = java.io.File(dir, "crash.log")
            val text = StringBuilder()
            text.append("time=").append(java.util.Date()).append(" step=").append(step)
            text.append(" sdk=").append(Build.VERSION.SDK_INT).append(" abi=").append(Build.SUPPORTED_ABIS.joinToString(",")).append("\n")
            if (error != null) text.append(android.util.Log.getStackTraceString(error)).append("\n")
            file.appendText(text.toString())
        } catch (_: Throwable) {}
    }
}

/** 诊断构建专用：按正常 onCreate 顺序逐阶段执行，开关默认全关。正常构建不调用。 */
internal fun diagOnCreate(app: App) {
    val diag = com.github.avbox.osc.diag.Diag
    diag.log("App.onCreate diag begin armed=${diag.armedThisLaunch}")
    diag.stage("coui") {
        AppContextHolder.install(app)
        AndroidPlatformUi.install(app)
        Coui.initialize(defaultStyle = AvboxCouiStyle())
    }
    diag.stage("params") { app.initParams() }
    diag.stage("net") {
        app.installNet()
        AppSourceRegistry.install()
        SourceQueries.install { SourceViewModel() }
        HttpClients.init()
        EpgUtil.init()
        ControlManager.init()
        LocalFileOpener.provider = { path -> LocalSourceTree.open(app, path) }
    }
    diag.stage("appdata") {
        AppDataManager.init(app.getDatabasePath("tvbox").parentFile ?: app.filesDir)
    }
    diag.stage("autosize") {
        AutoSizeConfig.getInstance().setCustomFragment(true).unitsManager
            .setSupportDP(false)
            .setSupportSP(false)
            .setSupportSubunits(Subunits.MM)
    }
    diag.stage("quickjs") { app.loadQuickJs() }
    diag.stage("vodimages") {
        VodImages.init()
        Thread({
            FileUtils.ensureNoMediaMarker()
            FileUtils.cleanPlayerCache()
            VodImages.purgeLegacyDiskCaches()
            FileUtils.migrateLegacySpiderCache()
        }, "exo-cache-boot").start()
    }
    diag.log("App.onCreate diag done")
}

internal fun diagKv(base: Context) {
    AndroidPlatformEnv.install(base)
    KV.install(PlatformEnv.current().store)
    LanguageManager.applyProcessLocale()
    AppLocale.install { LanguageManager.resolve() }
}






