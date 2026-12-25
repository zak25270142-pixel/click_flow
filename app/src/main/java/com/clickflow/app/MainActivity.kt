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
import com.google.android.material.button.MaterialButton

/** 主页：运行状态 + 入口（无障碍服务 / 开始 / 存档管理 / 新手指南与测试 / 设置） */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var ivStatusDot: android.widget.ImageView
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
        ivStatusDot = findViewById(R.id.ivStatusDot)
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
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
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
        val fnInfo = try { store.editingFuncInfo() } catch (_: Throwable) { null }
        val info = if (fnInfo == null) try { store.activeInfo() } catch (_: Throwable) { null } else null
        val enabled = svc != null
        // 状态指示灯：已开启=翠绿；未开启=琥珀黄
        ivStatusDot.imageTintList = ColorStateList.valueOf(
            Color.parseColor(if (enabled) "#16A34A" else "#D97706")
        )
        // 无障碍按钮两态：未开启=醒目琥珀金；已开启=浅绿/深绿适应当前主题
        btnAccessibility.text = if (enabled) "已开启无障碍服务" else "开启无障碍服务"
        btnAccessibility.backgroundTintList = ColorStateList.valueOf(
            getColor(if (enabled) R.color.cf_success_bg else R.color.cf_warning_bg)
        )
        btnAccessibility.setTextColor(
            getColor(if (enabled) R.color.cf_success_fg else R.color.cf_warning_fg)
        )
        (btnAccessibility as? MaterialButton)?.strokeColor = ColorStateList.valueOf(
            getColor(if (enabled) R.color.cf_success_border else R.color.cf_warning_border)
        )
        // 开始：无障碍未开=灰底不可点；已开=主题蓝白字可点
        btnStart.isEnabled = enabled
        btnStart.backgroundTintList = ColorStateList.valueOf(
            getColor(if (enabled) R.color.cf_primary else R.color.cf_disabled_bg)
        )
        btnStart.setTextColor(
            if (enabled) Color.WHITE else getColor(R.color.cf_disabled_fg)
        )
        (btnStart as? MaterialButton)?.strokeColor = ColorStateList.valueOf(
            getColor(if (enabled) R.color.cf_primary_dark else R.color.cf_disabled_stroke)
        )

        val sb = StringBuilder()
        sb.append("无障碍服务：")
            .append(if (enabled) "已开启" else "未开启")
            .append("\n")
        sb.append("悬浮球：").append(
            when {
                svc == null -> "不可用"
                !svc.isSessionActive -> "未启动（点「开始」或读档加载）"
                svc.isBarVisible -> "随当前脚本显示中"
                else -> "编程编辑中（返回后恢复）"
            }
        ).append("\n")
        sb.append("运行：").append(if (svc?.isRunning == true) "运行中" else "未运行").append("\n")
        sb.append("按钮布局：").append(
            if (svc?.isLayoutPreviewOn == true) "已开启" else "关闭"
        ).append("\n")
        sb.append(
            when {
                fnInfo != null -> "当前 func：「${fnInfo.name}」· ${fnInfo.components} 素材 · ${fnInfo.cards} 积木"
                info != null -> "当前存档：「${info.name}」· ${info.components} 素材 · ${info.cards} 积木"
                else -> "当前存档：未绑定"
            }
        ).append("\n")
        sb.append("截图：").append(
            if (svc != null) svc.captureModeText() else "不可用"
        )
        tvStatus.text = sb.toString()
    }
}
