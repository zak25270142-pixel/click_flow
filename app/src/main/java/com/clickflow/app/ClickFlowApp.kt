package com.clickflow.app

import android.app.Application

/** 应用入口：在首个页面创建前应用已保存的深浅色主题，避免启动闪烁 */
class ClickFlowApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppPrefs.applyTheme(this)
    }
}
