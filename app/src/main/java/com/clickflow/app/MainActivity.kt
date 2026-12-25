package com.clickflow.app

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 主页：只保留运行状态 + 入口（无障碍服务 / 开始 / 存档管理 / 新手指南），测试与引导都在 GuideActivity */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnAccessibility: Button
    private lateinit var btnStart: Button
    private val store by lazy { FlowStore(this) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val stateListener: () -> Unit = { refreshStatus() }
    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            uiHandler.postDelayed(this, 400)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        tvStatus = findViewById(R.id.tvStatus)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnStart = findViewById(R.id.btnStart)
        btnStart.setOnClickListener {
            // 未开启无障碍时按钮是灰的且不可点；这里只处理已开启态
            val svc = ClickFlowService.instance ?: return@setOnClickListener
            svc.startFreshSession()
            refreshStatus()
        }
        btnAccessibility.setOnClickListener { openAccessibilitySettings() }
        findViewById<Button>(R.id.btnArchives).setOnClickListener {
            startActivity(Intent(this, ArchiveActivity::class.java))
        }
        findViewById<Button>(R.id.btnGuide).setOnClickListener {
            startActivity(Intent(this, GuideActivity::class.java))
        }
        refreshStatus()
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (t: Throwable) {
            Toast.makeText(this, "打开无障碍设置失败: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        val svc = ClickFlowService.instance
        svc?.onOwnUi(this, true)
        svc?.addStateListener(stateListener)
        refreshStatus()
        uiHandler.removeCallbacks(ticker)
        uiHandler.postDelayed(ticker, 400)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(ticker)
        ClickFlowService.instance?.removeStateListener(stateListener)
        ClickFlowService.instance?.onOwnUi(this, false)
        super.onPause()
    }

    private fun refreshStatus() {
        val svc = ClickFlowService.instance
        svc?.onOwnUi(this, true) // 幂等：服务晚于页面连上时补登记
        val info = try { store.activeInfo() } catch (_: Throwable) { null }
        val enabled = svc != null
        // 无障碍按钮两态：未开启=黄底深字「开启无障碍服务」；已开启=浅绿底深绿字「已开启无障碍服务」
        btnAccessibility.text = if (enabled) "已开启无障碍服务" else "开启无障碍服务"
        btnAccessibility.backgroundTintList = ColorStateList.valueOf(
            Color.parseColor(if (enabled) "#A6E3B4" else "#F5C542")
        )
        btnAccessibility.setTextColor(
            Color.parseColor(if (enabled) "#14532D" else "#1F2430")
        )
        // 开始：无障碍未开=灰底灰字不可点；已开=蓝底白字可点
        btnStart.isEnabled = enabled
        btnStart.backgroundTintList = ColorStateList.valueOf(
            Color.parseColor(if (enabled) "#2F6BFF" else "#C7CCD6")
        )
        btnStart.setTextColor(Color.parseColor(if (enabled) "#FFFFFF" else "#8A94A6"))

        val sb = StringBuilder()
        sb.append("无障碍服务：")
            .append(if (enabled) "已开启" else "未开启")
            .append("\n")
        sb.append("悬浮条：").append(
            when {
                svc == null -> "不可用"
                svc.isBarVisible -> "显示中"
                else -> "已隐藏"
            }
        ).append("\n")
        sb.append("运行：").append(if (svc?.isRunning == true) "运行中" else "未运行").append("\n")
        sb.append("按钮布局：").append(
            if (svc?.isLayoutPreviewOn == true) "已开启" else "关闭"
        ).append("\n")
        sb.append("当前存档：").append(
            if (info != null) "「${info.name}」· ${info.components} 素材 · ${info.cards} 积木"
            else "未绑定"
        ).append("\n")
        sb.append("截图：").append(
            if (svc != null) svc.captureModeText() else "不可用"
        )
        tvStatus.text = sb.toString()
    }
}
