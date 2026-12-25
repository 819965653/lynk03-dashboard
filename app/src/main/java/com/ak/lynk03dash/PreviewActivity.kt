package com.ak.lynk03dash

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager

/** 手机模拟预览页：全屏横屏仪表 + 模拟数据，点按任意处返回。 */
class PreviewActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val view = DashboardView(this)
        view.simulate = true
        view.setOnClickListener { finish() }
        setContentView(view)
    }
}
