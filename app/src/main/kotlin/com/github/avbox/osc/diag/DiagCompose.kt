package com.github.avbox.osc.diag

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Compose 空界面二分：硬件加速开/关各一个 Activity（清单 android:hardwareAccelerated）。 */
open class DiagComposeBase : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.log("${javaClass.simpleName}.onCreate hw=${window.decorView.isHardwareAccelerated}")
        setContent {
            Box(Modifier.fillMaxSize().background(Color.White)) {
                Text("Compose empty OK: ${javaClass.simpleName}")
            }
        }
        Diag.log("${javaClass.simpleName} setContent done")
    }

    override fun onResume() {
        super.onResume()
        Diag.log("${javaClass.simpleName}.onResume hw=${window.decorView.isHardwareAccelerated}")
    }
}

class DiagComposeHwActivity : DiagComposeBase()

class DiagComposeNoHwActivity : DiagComposeBase()
