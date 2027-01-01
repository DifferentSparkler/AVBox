package com.github.avbox.osc.diag

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 极简启动诊断页：只用 android.* 控件，不走 Compose/COUI/AppTheme。
 * 默认全关 = 空白页 + 开关；打开某个阶段后点“保存并重启”，下次启动按顺序只跑已开阶段。
 * Chaquopy/迅雷/WebView/模糊在 Activity 阶段反射执行，避免空白页类加载就牵连它们。
 */
class DiagActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private val boxes = mutableMapOf<String, CheckBox>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.log("DiagActivity.onCreate armed=${Diag.armedThisLaunch}")
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 36, 48, 36)
            setBackgroundColor(Color.WHITE)
        }
        root.addView(TextView(this).apply {
            text = "AVBox 启动诊断（默认全关）"
            textSize = 24f
            setTextColor(Color.BLACK)
        })
        status = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.DKGRAY)
            text = "能看到本页 = 空白基线可启动。\n" +
                "逐个打开一个阶段 -> 保存并重启 -> 看是否闪退。\n" +
                "日志: ${Diag.logFile?.absolutePath}\n" +
                "本次 armed=${Diag.armedThisLaunch}（崩溃后下次自动回本页）"
        }
        root.addView(status)
        Diag.STAGES.forEach { (key, label) ->
            val box = CheckBox(this).apply {
                text = "$key  $label"
                textSize = 17f
                setTextColor(Color.BLACK)
                isChecked = Diag.enabled(key)
                isFocusable = true
            }
            boxes[key] = box
            root.addView(box)
        }
        root.addView(Button(this).apply { text = "进入 Compose 空界面 (硬件加速开)"; setOnClickListener { Diag.log("START compose_hw button"); startActivity(Intent(this@DiagActivity, DiagComposeHwActivity::class.java)) } }); root.addView(Button(this).apply { text = "进入 Compose 空界面 (硬件加速关)"; setOnClickListener { Diag.log("START compose_nohw button"); startActivity(Intent(this@DiagActivity, DiagComposeNoHwActivity::class.java)) } }); root.addView(Button(this).apply {
            text = "保存开关并重启（下次启动运行已开阶段）"
            setOnClickListener { saveAndRestart() }
        })
        root.addView(Button(this).apply {
            text = "全部关闭"
            setOnClickListener {
                boxes.values.forEach { it.isChecked = false }
                Diag.save(this@DiagActivity, boxes.mapValues { false }, arm = false)
                status.text = "已全部关闭。日志: ${Diag.logFile?.absolutePath}"
            }
        })
        root.addView(Button(this).apply {
            text = "清空 diag.log"
            setOnClickListener {
                Diag.clearLog()
                status.text = "diag.log 已清空: ${Diag.logFile?.absolutePath}"
            }
        })
        setContentView(ScrollView(this).apply { addView(root) })
        Diag.log("DiagActivity blank page shown")
        if (Diag.armedThisLaunch) {
            root.postDelayed({ runActivityStages() }, 600)
        }
    }

    private fun saveAndRestart() {
        val values = boxes.mapValues { it.value.isChecked }
        Diag.save(this, values, arm = true)
        Diag.log("restart requested, killing process")
        val intent = Intent(this, DiagActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.set(AlarmManager.RTC, System.currentTimeMillis() + 700, pending)
        finish()
        Process.killProcess(Process.myPid())
    }

    private fun runActivityStages() {
        Diag.log("activity stages begin")
        Diag.stage("chaquopy") { runChaquopy() }
        Diag.stage("thunder") { runThunder() }
        Diag.stage("webview") { runWebView() }
        Diag.stage("coui_blur") { runBlur() }; Diag.stage("tv") { runTv() }
        Diag.log("activity stages done - all enabled stages survived")
        status.text = "本次已开阶段全部跑完未崩。日志: ${Diag.logFile?.absolutePath}"
    }

    private fun runChaquopy() {
        val python = Class.forName("com.chaquo.python.Python")
        val started = python.getMethod("isStarted").invoke(null) as Boolean
        Diag.log("chaquopy isStarted=$started")
        if (!started) {
            val platformClass = Class.forName("com.chaquo.python.android.AndroidPlatform")
            val platform = platformClass.getConstructor(Context::class.java).newInstance(this)
            val platformType = Class.forName("com.chaquo.python.Python\$Platform")
            python.getMethod("start", platformType).invoke(null, platform)
        }
        val instance = python.getMethod("getInstance").invoke(null)
        val sys = instance.javaClass.getMethod("getModule", String::class.java)
            .invoke(instance, "sys")
        val version = sys.javaClass.getMethod("get", String::class.java)
            .invoke(sys, "version")
        Diag.log("chaquopy python version=$version")
    }

    private fun runThunder() {
        // 只碰迅雷 native 核心；Thunder.kt 的完整 init 还依赖 KV 配置。
        val helper = Class.forName("com.xunlei.downloadlib.XLTaskHelper")
        helper.getMethod("init", Context::class.java).invoke(null, applicationContext)
        Diag.log("thunder XLTaskHelper.init done")
    }

    private fun runWebView() {
        if (Build.VERSION.SDK_INT >= 26) {
            Diag.log("webview package=${WebView.getCurrentWebViewPackage()}")
        }
        val web = WebView(this)
        web.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 240
        )
        root.addView(web)
        web.loadData("<html><body>diag webview ok</body></html>", "text/html", "utf-8")
        Diag.log("webview created and loadData called")
    }

    private fun runTv() { val uiMode = (getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType; Diag.log("tv uiModeType=$uiMode leanback=${packageManager.hasSystemFeature("android.software.leanback")} configUiMode=${resources.configuration.uiMode}"); requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; Diag.log("tv landscape requested") }; private fun runBlur() {
        Diag.log("blur sdk=${Build.VERSION.SDK_INT}")
        if (Build.VERSION.SDK_INT < 31) {
            Diag.log("blur skipped: RenderEffect needs API 31+, this device is below")
            return
        }
        val view = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(240, 120)
            setBackgroundColor(Color.LTGRAY)
        }
        val effectClass = Class.forName("android.graphics.RenderEffect")
        val tileMode = Class.forName("android.graphics.Shader\$TileMode")
            .getField("CLAMP").get(null)
        val effect = effectClass.getMethod(
            "createBlurEffect",
            Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            Class.forName("android.graphics.Shader\$TileMode")
        ).invoke(null, 16f, 16f, tileMode)
        view.javaClass.getMethod(
            "setRenderEffect", Class.forName("android.graphics.RenderEffect")
        ).invoke(view, effect)
        root.addView(view)
        Diag.log("blur RenderEffect applied")
    }
}
