package com.github.avbox.osc.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

enum class UiModePref(val label: String) { AUTO("自动"), TV("TV 大屏"), PHONE("手机") }

/** 自适应界面：同一 APK 自动检测 TV/手机/平板，设置可手动覆盖（自动/TV/手机）。 */
object TvSupport {
    var modeVersion by mutableIntStateOf(0)
        private set
    private fun prefs(c: Context) = c.getSharedPreferences("adaptive_ui", Context.MODE_PRIVATE)
    fun modePref(c: Context): UiModePref =
        runCatching { UiModePref.valueOf(prefs(c).getString("mode", "AUTO") ?: "AUTO") }.getOrDefault(UiModePref.AUTO)
    fun setModePref(c: Context, m: UiModePref) { prefs(c).edit().putString("mode", m.name).apply(); modeVersion++ }
    fun cycleModePref(c: Context): UiModePref {
        val next = UiModePref.entries[(modePref(c).ordinal + 1) % UiModePref.entries.size]
        setModePref(c, next); return next
    }
    /** 自动检测：UiMode 电视 / Leanback feature / 无触屏且大屏（电视盒子）。 */
    fun isTvDevice(context: Context): Boolean {
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) || pm.hasSystemFeature("android.software.leanback")) return true
        val cfg = context.resources.configuration
        val noTouch = !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        return noTouch && cfg.screenWidthDp >= 960 && cfg.screenHeightDp >= 540
    }
    fun isTvMode(context: Context): Boolean = when (modePref(context)) {
        UiModePref.TV -> true
        UiModePref.PHONE -> false
        UiModePref.AUTO -> isTvDevice(context)
    }
}

val LocalIsTv = compositionLocalOf { false }

@Composable
fun rememberIsTv(): Boolean {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val version = TvSupport.modeVersion
    return remember(context, configuration.uiMode, configuration.screenWidthDp, version) { TvSupport.isTvMode(context) }
}

/** TV：overscan 边距+字号1.15+D-pad 焦点；手机/平板：原样触屏布局。模式切换即时生效。 */
@Composable
fun TvOverscanBox(content: @Composable () -> Unit) {
    val isTv = rememberIsTv(); val actContext = LocalContext.current; androidx.compose.runtime.LaunchedEffect(isTv) { (actContext as? android.app.Activity)?.requestedOrientation = if (isTv) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    CompositionLocalProvider(LocalIsTv provides isTv) {
        if (!isTv) { content(); return@CompositionLocalProvider }
        val density = LocalDensity.current
        val tvDensity = remember(density) { Density(density.density, density.fontScale * 1.15f) }
        CompositionLocalProvider(LocalDensity provides tvDensity) {
            Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp)) { content() }
        }
    }
}

/** D-pad 焦点高亮，仅 TV 模式启用，手机模式原样返回。 */
@Composable
fun Modifier.tvFocusableHighlight(): Modifier {
    if (!LocalIsTv.current) return this
    var focused by remember { mutableStateOf(false) }
    return this.onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(3.dp, Color(0xFFFF8A00), RoundedCornerShape(8.dp)) else Modifier)
        .focusable()
}
