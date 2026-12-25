package com.clickflow.app

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** 新手指南：上手步骤 + 授权 + 自检（截图测试 / 文字探针）+ 悬浮条显示 + 运行日志 */
class GuideActivity : AppCompatActivity() {

    private lateinit var tvLog: TextView
    private lateinit var tvRunLog: TextView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val runLogTicker = object : Runnable {
        override fun run() {
            if (ClickFlowService.instance?.isRunning == true) refreshRunLog()
            uiHandler.postDelayed(this, 1200)
        }
    }

    /** MediaProjection 授权结果：回传给无障碍服务，截图走投影（Android 10 及以下必需） */
    private val screenPerm = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val svc = ClickFlowService.instance
        if (svc == null) {
            toast("无障碍服务未开启，授权无法生效")
        } else if (res.resultCode == RESULT_OK && res.data != null) {
            svc.setProjection(res.resultCode, res.data)
        } else {
            toast("已取消截图授权")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)
        tvLog = findViewById(R.id.tvLog)
        tvRunLog = findViewById(R.id.tvRunLog)

        findViewById<TextView>(R.id.tvBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnScreenPerm).setOnClickListener { requestScreenPermission() }
        findViewById<Button>(R.id.btnShotTest).setOnClickListener { runShotTest() }
        findViewById<Button>(R.id.btnNodeProbe).setOnClickListener { runNodeProbe() }
        findViewById<Button>(R.id.btnShowBar).setOnClickListener { toggleBar(true) }
        findViewById<Button>(R.id.btnHideBar).setOnClickListener { toggleBar(false) }
        findViewById<Button>(R.id.btnLogRefresh).setOnClickListener { refreshRunLog() }
    }

    override fun onResume() {
        super.onResume()
        ClickFlowService.instance?.onOwnUi(this, true)
        refreshRunLog()
        uiHandler.removeCallbacks(runLogTicker)
        uiHandler.postDelayed(runLogTicker, 1200)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(runLogTicker)
        ClickFlowService.instance?.onOwnUi(this, false)
        super.onPause()
    }

    private fun requestScreenPermission() {
        if (ClickFlowService.instance == null) {
            toast("请先点「开启无障碍服务」开启 ClickFlow")
            return
        }
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenPerm.launch(mpm.createScreenCaptureIntent())
        } catch (t: Throwable) {
            toast("无法发起截图授权: ${t.message}")
        }
    }

    private fun runNodeProbe() {
        val svc = ClickFlowService.instance
        if (svc == null) {
            toast("请先在「授权」里开启 ClickFlow 服务")
            return
        }
        toast("4 秒后抓取页面节点，请现在切到目标页面")
        tvLog.text = "节点探针：4 秒后读取当前窗口的无障碍节点…（切到目标页面等着）"
        lifecycleScope.launch {
            kotlinx.coroutines.delay(4000)
            tvLog.text = svc.dumpNodes()
        }
    }

    private fun runShotTest() {
        val svc = ClickFlowService.instance
        if (svc == null) {
            toast("请先在「授权」里开启 ClickFlow 服务")
            return
        }
        tvLog.text = "截图测试中…"
        lifecycleScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val bmp = svc.capture()
            val cost = SystemClock.elapsedRealtime() - t0
            tvLog.text = if (bmp == null) {
                "截图失败（${svc.captureFailReason()}）"
            } else {
                "截图成功：${bmp.width} x ${bmp.height}，耗时 ${cost} ms"
            }
            bmp?.recycle()
        }
    }

    private fun toggleBar(show: Boolean) {
        val svc = ClickFlowService.instance
        if (svc == null) {
            toast("请先在「授权」里开启 ClickFlow 服务")
            return
        }
        if (show) svc.showBar() else svc.hideBar()
        toast(if (show) "已显示悬浮条" else "已隐藏悬浮条")
    }

    private fun refreshRunLog() {
        val lines = ClickFlowService.instance?.recentLogs() ?: emptyList()
        tvRunLog.text = if (lines.isEmpty()) "运行日志：（空）" else lines.takeLast(60).joinToString("\n")
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
