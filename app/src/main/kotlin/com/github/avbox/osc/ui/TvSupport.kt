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
import androidx.compose.runtime.getValue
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

/** 安卓 TV / 大屏适配辅助：设备检测、overscan 安全边距、字号放大、D-pad 焦点高亮。 */
object TvSupport {
    fun isTvDevice(context: Context): Boolean {
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            context.packageManager.hasSystemFeature("android.software.leanback")
    }
}

@Composable
fun rememberIsTv(): Boolean {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration.uiMode) { TvSupport.isTvDevice(context) }
}

/**
 * TV 根容器：overscan 安全边距（水平 48dp / 垂直 27dp，约 5%）+ 字号放大 1.15 倍。
 * 非 TV 设备原样透传，不影响手机/平板布局。横屏大屏沿用现有 1280x720 设计稿自适应。
 */
@Composable
fun TvOverscanBox(content: @Composable () -> Unit) {
    if (!rememberIsTv()) {
        content()
        return
    }
    val density = LocalDensity.current
    val tvDensity = remember(density) { Density(density.density, density.fontScale * 1.15f) }
    CompositionLocalProvider(LocalDensity provides tvDensity) {
        Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp)) {
            content()
        }
    }
}

/** D-pad 焦点高亮：可聚焦 + 获得焦点时显示橙色描边，供 TV 遥控器导航使用。 */
@Composable
fun Modifier.tvFocusableHighlight(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this
        .onFocusChanged { focused = it.isFocused }
        .then(
            if (focused) Modifier.border(3.dp, Color(0xFFFFAD00), RoundedCornerShape(8.dp))
            else Modifier
        )
        .focusable()
}
