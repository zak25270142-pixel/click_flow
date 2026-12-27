package com.clickflow.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs

class ClickFlowService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClickFlowService? = null
            private set

        data class TimedStrokeStage(
            val points: List<Pair<Float, Float>>,
            val durationMs: Long
        )

        /**
         * 将点列与每段时长切分为可链式派发的 Stroke 阶段。
         * - 少段数（手动编辑拖动，≤ maxStages）保留每段精确时长；
         * - 高密度录轨（> maxStages）保留停顿段（≥ 120ms），并对连续滑动子段按时长比例合并，避免 IPC 回调抖动。
         */
        internal fun buildTimedStrokeStages(
            points: List<Pair<Float, Float>>,
            segDurs: List<Long>,
            maxStages: Int = 12
        ): List<TimedStrokeStage> {
            if (points.size < 2 || segDurs.size != points.size - 1) return emptyList()
            val normDurs = segDurs.map { it.coerceIn(1L, 60_000L) }
            if (normDurs.size == 1) {
                return listOf(TimedStrokeStage(points.toList(), normDurs[0]))
            }
            if (normDurs.size <= maxStages) {
                return normDurs.indices.map { i ->
                    TimedStrokeStage(listOf(points[i], points[i + 1]), normDurs[i])
                }
            }
            val runs = ArrayList<Pair<Boolean, List<Int>>>()
            var curPause = normDurs[0] >= 120L
            var curList = ArrayList<Int>()
            for (i in normDurs.indices) {
                val isPause = normDurs[i] >= 120L
                if (i > 0 && (isPause || curPause)) {
                    runs.add(curPause to curList)
                    curList = ArrayList()
                    curPause = isPause
                }
                curList.add(i)
            }
            if (curList.isNotEmpty()) runs.add(curPause to curList)

            val moveRuns = runs.filter { !it.first }
            val pauseCount = runs.count { it.first }
            val moveBudget = (maxStages - pauseCount).coerceAtLeast(moveRuns.size.coerceAtLeast(1))
            val totalMoveDur = moveRuns.sumOf { (_, idxs) -> idxs.sumOf { normDurs[it] } }.coerceAtLeast(1L)

            val stages = ArrayList<TimedStrokeStage>()
            for ((isPause, idxs) in runs) {
                if (isPause) {
                    val i = idxs[0]
                    stages.add(TimedStrokeStage(listOf(points[i], points[i + 1]), normDurs[i]))
                    continue
                }
                val runDur = idxs.sumOf { normDurs[it] }.coerceAtLeast(1L)
                val targetChunks = ((moveBudget.toDouble() * runDur.toDouble() / totalMoveDur.toDouble())
                    .let { kotlin.math.round(it).toInt() })
                    .coerceIn(1, idxs.size)
                val chunkTargetDur = (runDur.toDouble() / targetChunks.toDouble()).coerceAtLeast(1.0)
                var pos = 0
                var remainingChunks = targetChunks
                while (pos < idxs.size) {
                    val chunkPts = ArrayList<Pair<Float, Float>>()
                    val firstIdx = idxs[pos]
                    chunkPts.add(points[firstIdx])
                    var accDur = 0L
                    while (pos < idxs.size) {
                        val idx = idxs[pos]
                        val d = normDurs[idx]
                        val leftAfter = idxs.size - (pos + 1)
                        chunkPts.add(points[idx + 1])
                        accDur += d
                        pos++
                        if (remainingChunks <= 1) continue
                        if (leftAfter < remainingChunks - 1) break
                        if (accDur >= chunkTargetDur) break
                    }
                    stages.add(TimedStrokeStage(chunkPts, accDur.coerceIn(1L, 60_000L)))
                    remainingChunks--
                }
            }
            return stages
        }

        internal fun analyzeForwardedGesture(
            samples: List<TouchSample>,
            moved: Boolean,
            density: Float
        ): ForwardedPlan? {
            if (samples.isEmpty()) return null
            val first = samples.first()
            val last = samples.last()
            val totalElapsed = (last.tMs - first.tMs).coerceAtLeast(1L)
            if (!moved) {
                val tapDur = if (totalElapsed >= 350L) {
                    totalElapsed.coerceIn(350L, 1200L)
                } else {
                    totalElapsed.coerceIn(40L, 120L)
                }
                return ForwardedPlan.Tap(first.x, first.y, tapDur)
            }

            val pts = ArrayList<Pair<Float, Float>>(samples.size)
            pts.add(first.x to first.y)
            var totalLen = 0f
            var prevX = first.x
            var prevY = first.y
            for (i in 1 until samples.size) {
                val s = samples[i]
                val seg = kotlin.math.hypot((s.x - prevX).toDouble(), (s.y - prevY).toDouble()).toFloat()
                if (seg >= 1.5f || i == samples.lastIndex) {
                    totalLen += seg
                    pts.add(s.x to s.y)
                    prevX = s.x
                    prevY = s.y
                }
            }
            if (totalLen < 2f) {
                return ForwardedPlan.Tap(first.x, first.y, totalElapsed.coerceIn(40L, 120L))
            }

            val dp = density.coerceAtLeast(0.5f)
            val settleRadiusPx = 5f * dp
            var settledHold = false
            for (i in (samples.lastIndex - 1) downTo 0) {
                val s = samples[i]
                val dEnd = kotlin.math.hypot((last.x - s.x).toDouble(), (last.y - s.y).toDouble()).toFloat()
                if (dEnd > settleRadiusPx) {
                    settledHold = (last.tMs - s.tMs) >= 60L
                    break
                }
            }

            val vTail = if (settledHold) {
                0f
            } else {
                val tailStart = (last.tMs - 100L).coerceAtLeast(first.tMs)
                var tailRef = first
                for (i in samples.indices.reversed()) {
                    tailRef = samples[i]
                    if (samples[i].tMs <= tailStart) break
                }
                val tailDt = (last.tMs - tailRef.tMs).coerceAtLeast(16L)
                val tailDist = kotlin.math.hypot((last.x - tailRef.x).toDouble(), (last.y - tailRef.y).toDouble()).toFloat()
                tailDist * 1000f / tailDt
            }

            val flingThreshold = 180f * dp
            return if (vTail >= flingThreshold) {
                val dur = (totalLen / vTail * 1000f).toLong().coerceIn(90L, 380L)
                ForwardedPlan.Fling(pts, dur)
            } else {
                val bodyDur = (totalLen / (2400f * dp) * 1000f).toLong().coerceIn(130L, 320L)
                ForwardedPlan.ControlledDrag(pts, bodyDur, holdMs = 110L)
            }
        }
    }

    private var wm: WindowManager? = null
    private var barView: View? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var toggleBtn: BarUi.PlayPauseView? = null
    private var eyeBtn: ImageView? = null
    private var barExtras: List<View> = emptyList()
    /** 主条内容项（▶/编辑/存档/眼睛/关闭）：进入编辑时隐藏，退出编辑时恢复 */
    private var mainItems: List<View> = emptyList()
    /** 编辑工具条内容容器：与主条共用同一个窗口 / 胶囊 / 六点柄，只替换内容 */
    private var editContent: LinearLayout? = null
    private var barCollapsed = false
    /** 编辑态单独记收起：点六点柄把编辑按钮收成小贴条（画布仍在），再点恢复；不影响主条持久化的收起态 */
    private var editBarCollapsed = false
    private val store: FlowStore by lazy { FlowStore(this) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val stateListeners = ArrayList<() -> Unit>()

    /** 首页等前台页面订阅状态变化：服务端状态一变就推送刷新，不靠慢轮询 */
    fun addStateListener(l: () -> Unit) { if (!stateListeners.contains(l)) stateListeners.add(l) }
    fun removeStateListener(l: () -> Unit) { stateListeners.remove(l) }
    private fun notifyState() {
        val run = { stateListeners.toList().forEach { try { it() } catch (_: Throwable) {} } }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else uiHandler.post(run)
    }
    private var edit: EditOverlay? = null
    private var quickRun: QuickRunOverlay? = null
    /** 会话（= 已加载某脚本，含临时空档）：会话期持有画布窗 + 胶囊窗，关闭/卸载时一起销毁 */
    private var sessionActive = false
    private var canvasView: EditLayerView? = null
    private var canvasParams: WindowManager.LayoutParams? = null
    /** 画布窗期望的“穿透”状态（编辑层眼睛隐藏=true） */
    private var canvasPassthrough = false
    /** 空白处转发手势期间临时让画布不可触摸，注入结束恢复 */
    private var injectBlocked = false
    private var injectToken = 0
    private var barWindowShown = false
    private var runner: FlowRunner? = null
    private val logs = ArrayDeque<String>()
    private var grabber: ProjectionGrabber? = null
    @Volatile
    private var previewView: LayoutPreviewView? = null
    /** 全局眼睛状态：true=睁眼（显示标记层：主条=只读布局预览，编辑态=编辑画布可见），false=闭眼 */
    private var eyeOpen = false
    /** 当前在前台的自家页面（Activity 实例作 token）；只要非空就暂不挂预览层 */
    private val ownUiTokens = HashSet<Any>()

    @Volatile
    private var captureError: String? = null
    /** 无障碍 takeScreenshot 全局节流：系统限制约 333ms 一次，过密会直接返回失败 */
    private val shotLock = Mutex()
    private var lastShotAt = 0L

    @Volatile
    private var running = false
    val isRunning: Boolean get() = running
    val isSessionActive: Boolean get() = sessionActive
    val isBarVisible: Boolean get() = barWindowShown
    val isEditing: Boolean get() = edit?.isShowing == true
    val isLayoutPreviewOn: Boolean get() = eyeOpen

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        // 不自动弹悬浮球：由首页「开始」（空档未保存）或读档后弹出；开启后自动显示也会打扰其他页面
        toast("ClickFlow 无障碍服务已开启")
        notifyState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** 运行中按音量下键 = 急停（与 AutoJs 脚本版一致）；非运行状态不拦截，交给系统调音量。 */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (running && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                runner?.stopNow()
                notifyState()
                toast("ClickFlow: 音量下键停止")
            }
            return true
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        runner?.stopNow()
        runner = null
        running = false
        eyeOpen = false
        detachPreview()
        ownUiTokens.clear()
        closeSession()
        quickRun?.dismiss()
        quickRun = null
        edit = null
        grabber?.stop()
        notifyState()
        grabber = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        }
        if (instance === this) instance = null
    }

    // ---------------- 按钮布局预览（眼睛开关） ----------------

    /**
     * 自家 Activity 前后台通知（token 用 Activity 实例，可重复调用）：
     * 自家页面在前台时撤掉预览层（否则盖住自家界面），全部退到后台后若开关仍开着再挂回去。
     */
    fun onOwnUi(token: Any, foreground: Boolean) {
        if (foreground) {
            ownUiTokens.add(token)
            detachPreview()
        } else {
            ownUiTokens.remove(token)
            if (ownUiTokens.isEmpty() && eyeOpen && !isEditing) attachPreview()
        }
    }

    /** 全局眼睛状态切换：主条=布局预览开关，编辑态=编辑画布显示/隐藏（穿透） */
    private fun setEyeOpen(on: Boolean) {
        eyeOpen = on
        if (editContent != null) {
            edit?.applyEyeVisible(on)
        } else {
            applyPreview()
        }
        updateEyeIcon()
        notifyState()
    }

    /** 供编辑层在进入快照可视化等场景下把眼睛掰到睁眼 */
    fun setEyeVisible(visible: Boolean) {
        if (eyeOpen != visible) setEyeOpen(visible)
    }

    private fun toggleEye() { setEyeOpen(!eyeOpen) }

    private fun applyPreview() {
        if (eyeOpen && ownUiTokens.isEmpty() && !isEditing) attachPreview() else detachPreview()
    }

    fun isRunningFlow(): Boolean = running

    fun loadFuncFlow(funcId: String): Flow? =
        if (funcId.isBlank()) null else try { store.loadFunc(funcId) } catch (_: Throwable) { null }

    /** 运行时可视化：点击位置高亮 0.16s（普通蓝点 / 相对瞄准点黄点） */
    fun flashTap(x: Float, y: Float, isRel: Boolean = false) {
        val v = previewView ?: return
        v.post { v.flashTap(x, y, isRel) }
    }

    /** 运行时可视化：拖动过程中沿真实时序轨迹移动的半透明绿点 */
    fun flashDrag(points: List<Pair<Float, Float>>, segDurs: List<Long>) {
        val v = previewView ?: return
        v.post { v.flashDrag(points, segDurs) }
    }

    /** 运行时可视化：识别命中画绿色虚线框 / 未命中画红框红 X，并显示淡蓝检测范围框，均 0.16s；同帧结果一起显示 */
    fun flashLocate(found: Boolean, left: Int, top: Int, w: Int, h: Int, roi: Rect, frameSeq: Int) {
        val v = previewView ?: return
        v.post { v.flashLocate(found, left, top, w, h, roi, frameSeq) }
    }

    /** 悬浮条上的眼睛按钮：睁眼 = 显示标记层，闭眼 = 隐藏（全局统一状态，只用图标形态区分） */
    private fun updateEyeIcon() {
        val v = eyeBtn ?: return
        v.post {
            v.setImageResource(if (eyeOpen) R.drawable.ic_eye_open else R.drawable.ic_eye_closed)
        }
    }

    /** 进入编辑：把主条上这唯一一颗眼睛 View 原样挪进编辑按钮容器（不是再造一份） */
    fun moveEyeToEditContent(content: LinearLayout) {
        val eye = eyeBtn ?: return
        try { (eye.parent as? android.view.ViewGroup)?.removeView(eye) } catch (_: Throwable) {}
        eye.visibility = View.VISIBLE
        eye.setImageResource(if (eyeOpen) R.drawable.ic_eye_open else R.drawable.ic_eye_closed)
        content.addView(eye)
    }

    /** 悬浮条「存档」按钮：直接打开独立存档页（新建 / 读档 / 换档 / 删除） */
    fun openArchives() {
        try {
            startActivity(
                Intent(this, ArchiveActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (t: Throwable) {
            toast("打开存档页失败: ${t.message}")
        }
    }

    private fun attachPreview() {
        if (previewView != null) return
        val w = wm ?: return
        try {
            val v = LayoutPreviewView(this, store.load())
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.START
            w.addView(v, lp)
            previewView = v
        } catch (t: Throwable) {
            toast("布局预览添加失败: ${t.message}")
        }
    }

    private fun detachPreview() {
        val v = previewView ?: return
        try { wm?.removeView(v) } catch (_: Throwable) {}
        previewView = null
    }

    // ---------------- 悬浮条（无障碍悬浮层，无需 SYSTEM_ALERT_WINDOW） ----------------

    /** 显示悬浮球：未加载脚本时先建会话窗口（全透明画布先加在下、胶囊悬浮条后加在上） */
    fun showBar() {
        if (!sessionActive) createSession()
        showBarWindow()
    }

    /** 会话 = 已加载脚本：先加全透明画布（平时 1×1 不可触摸），后加胶囊悬浮条（永远压在画布上方） */
    private fun createSession() {
        if (sessionActive) return
        val w = wm ?: return
        if (edit == null) edit = EditOverlay(this, store)
        try {
            val cv = edit!!.createCanvas()
            val clp = WindowManager.LayoutParams(
                1, 1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            clp.gravity = Gravity.TOP or Gravity.START
            cv.visibility = View.GONE
            w.addView(cv, clp)
            canvasView = cv
            canvasParams = clp
        } catch (t: Throwable) {
            toast("画布悬浮窗添加失败: ${t.message}")
        }
        createBarWindow()
        sessionActive = barView != null
        notifyState()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBarWindow() {
        if (barView != null) return
        val w = wm ?: return
        val dm = resources.displayMetrics
        val px = { v: Int -> BarUi.barPx(this, v) }

        val prefs = getSharedPreferences("cf_ui", MODE_PRIVATE)
        barCollapsed = prefs.getBoolean("bar_collapsed", false)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = prefs.getInt("bar_x", px(8)).coerceIn(0, (dm.widthPixels - px(120)).coerceAtLeast(0))
        params.y = prefs.getInt("bar_y", px(220)).coerceIn(0, (dm.heightPixels - px(48)).coerceAtLeast(0))

        // 六点拖动柄：点一下收起 / 展开（不需要贴边也能收）
        val grip = BarUi.grip(this).apply {
            setOnClickListener {
                when {
                    editContent != null -> toggleEditBarCollapsed()
                    barCollapsed -> expandBar()
                    else -> collapseBar()
                }
            }
            contentDescription = "收起或展开悬浮条"
        }
        val toggle = BarUi.playPause(this, 34).apply {
            layoutParams = LinearLayout.LayoutParams(px(34), px(34)).apply {
                topMargin = px(2); bottomMargin = px(2)
            }
            isLongClickable = true
            setOnClickListener { toggleRun() }
            setOnLongClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                openQuickRunDialog()
                true
            }
        }
        toggleBtn = toggle
        val edit = BarUi.textItem(this, "编辑", hPadDp = 7, vPadDp = 6) { enterEdit() }
        val archive = BarUi.textItem(this, "存档", hPadDp = 7, vPadDp = 6) { openArchives() }
        // 全应用唯一的一颗「眼睛」：主条时切布局预览；进入编辑后同一颗 View 挪进编辑工具条，切换编辑层隐藏/显示
        val eye = ImageView(this).apply {
            setImageResource(R.drawable.ic_eye_closed)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(5), px(5), px(5), px(5))
            layoutParams = LinearLayout.LayoutParams(px(28), px(28)).apply { topMargin = px(1); bottomMargin = px(1) }
            setOnClickListener { toggleEye() }
        }
        val div1 = BarUi.divider(this)
        val div2 = BarUi.divider(this)
        val close = BarUi.textItem(this, "关闭", hPadDp = 7, vPadDp = 6) { closeFlow() }.apply {
            setTextColor(BarUi.DANGER_TEXT)
        }
        eyeBtn = eye
        barExtras = listOf(toggle, div1, edit, archive, eye, div2, close)
        mainItems = barExtras

        val bar = DragBar(this, params).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(3), px(3), px(3), px(4))
            background = BarUi.capsule(this@ClickFlowService, 19f)
            // 竖向 LinearLayout 的默认子布局是 MATCH_PARENT 宽度，会把 编辑/存档 挤成竖排折行，这里显式给 WRAP_CONTENT
            val wwc = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(grip, LinearLayout.LayoutParams(wwc))
            addView(toggle)
            addView(div1)
            addView(edit, LinearLayout.LayoutParams(wwc))
            addView(archive, LinearLayout.LayoutParams(wwc))
            addView(eye)
            addView(div2)
            addView(close, LinearLayout.LayoutParams(wwc))
            if (barCollapsed) barExtras.forEach { it.visibility = View.GONE }
        }
        try {
            w.addView(bar, params)
            barView = bar
            barParams = params
            barWindowShown = true
            setToggleIcon(running)
            updateEyeIcon()
            if (barCollapsed) {
                bar.post { clampBar(bar, params) }
            }
        } catch (t: Throwable) {
            toast("悬浮条添加失败: ${t.message}")
        }
    }

    private fun saveBarState() {
        val p = barParams
        getSharedPreferences("cf_ui", MODE_PRIVATE).edit()
            .putInt("bar_x", p?.x ?: 0).putInt("bar_y", p?.y ?: 0)
            .putBoolean("bar_collapsed", barCollapsed)
            .apply()
    }

    /** 把悬浮条位置夹在屏幕内并写回 WindowManager（收起/展开后宽高变化时调用） */
    private fun clampBar(bar: View, lp: WindowManager.LayoutParams) {
        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - bar.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - bar.height).coerceAtLeast(0)
        lp.x = lp.x.coerceIn(0, maxX)
        lp.y = lp.y.coerceIn(0, maxY)
        try { wm?.updateViewLayout(bar, lp) } catch (_: Throwable) {}
    }

    /** 原地收起成只剩拖动柄的小贴条（不要求贴边），保持当前坐标 */
    private fun collapseBar() {
        val bar = barView ?: return
        val lp = barParams ?: return
        if (barCollapsed) return
        barCollapsed = true
        barExtras.forEach { it.visibility = View.GONE }
        bar.requestLayout()
        bar.post {
            clampBar(bar, lp)
            saveBarState()
        }
    }

    private fun expandBar() {
        val bar = barView ?: return
        val lp = barParams ?: return
        if (!barCollapsed) return
        barCollapsed = false
        barExtras.forEach { it.visibility = View.VISIBLE }
        bar.requestLayout()
        bar.post {
            clampBar(bar, lp)
            saveBarState()
        }
    }

    /** 编辑态点六点柄：把编辑按钮收起成只剩六点柄的小贴条 / 再点展开（不写主条收起偏好，不销毁会话） */
    private fun toggleEditBarCollapsed() {
        val bar = barView ?: return
        val lp = barParams ?: return
        val content = editContent ?: return
        editBarCollapsed = !editBarCollapsed
        content.visibility = if (editBarCollapsed) View.GONE else View.VISIBLE
        bar.requestLayout()
        bar.post { clampBar(bar, lp) }
    }

    /**
     * 悬浮条容器：整条任意位置按住拖动（超过 touchSlop 才进入拖动，未超过仍按点击分发给子按钮）。
     * 贴边放下（28dp 内）自动收起成靠边小贴条；六点拖动柄点一下也能就地收起/展开；
     * 从收缩态直接往外拖会先展开再跟随手指。位置/收缩状态持久化到 SharedPreferences。
     */
    private inner class DragBar(context: Context, private val lp: WindowManager.LayoutParams) : LinearLayout(context) {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(ev.rawX - downRawX) > slop || abs(ev.rawY - downRawY) > slop)) {
                        dragging = true
                        return true
                    }
                }
            }
            return dragging
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(ev.rawX - downRawX) > slop || abs(ev.rawY - downRawY) > slop)) {
                        dragging = true
                    }
                    if (!dragging) return true
                    // 收起态拖动保持小贴条，不自动展开；只有点一下才展开
                    val w = wm ?: return false
                    val dm = resources.displayMetrics
                    val maxX = (dm.widthPixels - width).coerceAtLeast(0)
                    val maxY = (dm.heightPixels - height).coerceAtLeast(0)
                    lp.x = (startX + (ev.rawX - downRawX)).toInt().coerceIn(0, maxX)
                    lp.y = (startY + (ev.rawY - downRawY)).toInt().coerceIn(0, maxY)
                    try { w.updateViewLayout(this, lp) } catch (_: Throwable) {}
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        onDrop()
                        return true
                    }
                    if (editContent != null) {
                        if (editBarCollapsed) toggleEditBarCollapsed()
                    } else if (barCollapsed) {
                        expandBar()
                    }
                    return true
                }
            }
            return dragging
        }

        private fun onDrop() {
            val dm = resources.displayMetrics
            val th = (28 * dm.density).toInt()
            val maxX = (dm.widthPixels - width).coerceAtLeast(0)
            when {
                lp.x <= th -> dock(0)
                lp.x >= maxX - th -> dock(1)
                else -> saveBarState()
            }
        }

        private fun dock(side: Int) {
            if (editContent != null) {
                editBarCollapsed = true
                editContent?.visibility = View.GONE
            } else {
                barCollapsed = true
                barExtras.forEach { it.visibility = View.GONE }
            }
            requestLayout()
            post {
                val dm = resources.displayMetrics
                lp.x = if (side == 1) (dm.widthPixels - width).coerceAtLeast(0) else 0
                lp.y = lp.y.coerceIn(0, (dm.heightPixels - height).coerceAtLeast(0))
                try { wm?.updateViewLayout(this, lp) } catch (_: Throwable) {}
                saveBarState()
            }
        }
    }

    /** 隐藏悬浮条窗口（不销毁会话：编程页/手动隐藏用；画布和条都保留，再显示时不重建） */
    fun hideBar() {
        hideBarWindow()
    }

    private fun showBarWindow() {
        val bar = barView ?: run { createBarWindow(); barView } ?: return
        val lp = barParams ?: return
        if (barWindowShown) return
        bar.visibility = View.VISIBLE
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        barWindowShown = true
        try { wm?.updateViewLayout(bar, lp) } catch (_: Throwable) {}
        notifyState()
    }

    private fun hideBarWindow() {
        val bar = barView ?: return
        val lp = barParams ?: return
        if (!barWindowShown) return
        bar.visibility = View.INVISIBLE
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        barWindowShown = false
        try { wm?.updateViewLayout(bar, lp) } catch (_: Throwable) {}
        notifyState()
    }

    /**
     * 结束会话（关闭 = 卸载脚本）：彻底清掉本次会话的所有痕迹——
     * 停运行、关预览、销毁编辑层/画布窗/胶囊窗、清运行日志，并解除存档绑定 + 清空工作副本（不写回、不新建存档）。
     */
    private fun closeSession() {
        stopRunSilently()
        quickRun?.dismiss()
        quickRun = null
        eyeOpen = false
        detachPreview()
        edit?.onSessionClosed()
        edit = null
        canvasView?.let { try { wm?.removeView(it) } catch (_: Throwable) {} }
        canvasView = null
        canvasParams = null
        injectToken++
        injectBlocked = false
        canvasPassthrough = false
        removeBar()
        editBarCollapsed = false
        barCollapsed = false
        synchronized(logs) { logs.clear() }
        captureError = null
        try { store.newBlankWorking() } catch (_: Throwable) {}
        sessionActive = false
        notifyState()
    }

    /** 首页「开始」：切到空档（未保存、未绑定存档），并弹出悬浮球 */
    fun startFreshSession() {
        stopRunSilently()
        eyeOpen = false
        detachPreview()
        updateEyeIcon()
        try { if (edit?.isShowing == true) edit?.hide() } catch (_: Throwable) {}
        store.newBlankWorking()
        if (!sessionActive) createSession()
        showBarWindow()
        notifyState()
    }

    /** 悬浮条「关闭」：正在运行则停止，卸载脚本并关闭悬浮球（画布+条一起销毁）；不保存、不存档 */
    private fun closeFlow() {
        closeSession()
    }

    private fun stopRunSilently() {
        runner?.stopNow()
        runner = null
        running = false
        setToggleIcon(false)
        notifyState()
    }

    private fun removeBar() {
        val v = barView ?: return
        try { wm?.removeView(v) } catch (_: Throwable) {}
        barView = null
        barParams = null
        toggleBtn = null
        eyeBtn = null
        barExtras = emptyList()
        mainItems = emptyList()
        editContent = null
        barWindowShown = false
    }

    /** 设置页修改悬浮球大小后，立即按新尺寸重建悬浮条窗口（若当前正处于会话中） */
    fun rebuildBarForScale() {
        if (!sessionActive || barView == null || isEditing) return
        val wasShown = barWindowShown
        saveBarState()
        removeBar()
        createBarWindow()
        if (!wasShown) hideBarWindow()
        notifyState()
    }

    // ---------------- 编辑态：画布悬浮窗 + 条内换按钮（同窗口、同组件、只换 children） ----------------

    private fun enableCanvas() {
        val cv = canvasView ?: return
        val lp = canvasParams ?: return
        injectToken++
        injectBlocked = false
        canvasPassthrough = false
        cv.visibility = View.VISIBLE
        lp.width = WindowManager.LayoutParams.MATCH_PARENT
        lp.height = WindowManager.LayoutParams.MATCH_PARENT
        lp.x = 0
        lp.y = 0
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        try { wm?.updateViewLayout(cv, lp) } catch (_: Throwable) {}
    }

    private fun disableCanvas() {
        injectToken++
        injectBlocked = false
        canvasPassthrough = false
        val cv = canvasView ?: return
        val lp = canvasParams ?: return
        cv.visibility = View.GONE
        lp.width = 1
        lp.height = 1
        lp.x = 0
        lp.y = 0
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm?.updateViewLayout(cv, lp) } catch (_: Throwable) {}
    }

    /** 截图抓快照时临时隐藏胶囊窗口（不改 barWindowShown，不销毁窗口） */
    fun setBarOverlayVisible(b: Boolean) {
        val bar = barView ?: return
        val lp = barParams ?: return
        if (!b && !barWindowShown) return
        bar.visibility = if (b) View.VISIBLE else View.INVISIBLE
        try { wm?.updateViewLayout(bar, lp) } catch (_: Throwable) {}
    }

    /** 穿透：编辑画布窗口不拦截触摸（胶囊条窗口独立，仍可点） */
    fun setCanvasPassthrough(on: Boolean) {
        canvasPassthrough = on
        applyCanvasTouch()
    }

    /** 画布窗实际触摸开关 = 期望穿透（眼睛隐藏） 或 正在注入转发手势的临时屏蔽 */
    private fun applyCanvasTouch() {
        val cv = canvasView ?: return
        val lp = canvasParams ?: return
        val block = canvasPassthrough || injectBlocked
        lp.flags = if (block) {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        try { wm?.updateViewLayout(cv, lp) } catch (_: Throwable) {}
    }

    /**
     * 进入编辑：显示画布、悬浮条原位把内容换成编辑按钮。
     * 同一个会话的两个窗口（画布先加在下面、条后加在上面），不 remove/add、不重建；条宽度锁为主条宽度，只长高。
     */
    fun enterEditMode(content: LinearLayout): Boolean {
        if (!sessionActive) createSession()
        detachPreview()
        showBarWindow()
        val bar = barView as? LinearLayout ?: return false
        editContent?.let { old -> try { bar.removeView(old) } catch (_: Throwable) {} }
        barCollapsed = false
        editBarCollapsed = false
        mainItems.forEach { if (it !== eyeBtn) it.visibility = View.GONE }
        editContent = content
        val mainW = if (bar.width > 0) bar.width else 0
        content.minimumWidth = if (mainW > 0) (mainW - bar.paddingLeft - bar.paddingRight).coerceAtLeast(0) else 0
        bar.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        bar.requestLayout()
        enableCanvas()
        return true
    }

    /** 退出编辑：摘掉编辑按钮、把同一颗眼睛放回主条原位、恢复主条（同一窗口同宽），画布缩回 1×1 不可触摸 */
    fun exitEditMode() {
        val bar = barView as? LinearLayout
        val eye = eyeBtn
        editContent?.let { content ->
            if (eye != null) {
                try { content.removeView(eye) } catch (_: Throwable) {}
            }
            try { bar?.removeView(content) } catch (_: Throwable) {}
            content.minimumWidth = 0
            if (eye != null && bar != null) {
                // 放回「关闭」前面，保持主条原顺序：… 存档 / 眼睛 / 关闭
                val close = mainItems.lastOrNull()
                var idx = if (close != null) bar.indexOfChild(close) else -1
                if (idx < 0) idx = bar.childCount
                try {
                    bar.addView(eye, idx, eye.layoutParams ?: LinearLayout.LayoutParams(BarUi.barPx(this, 28), BarUi.barPx(this, 28)))
                } catch (_: Throwable) {}
            }
            mainItems.forEach { if (it !== eye) it.visibility = View.VISIBLE }
            if (barCollapsed) barExtras.forEach { it.visibility = View.GONE } else eye?.visibility = View.VISIBLE
            bar?.requestLayout()
        }
        editContent = null
        editBarCollapsed = false
        updateEyeIcon()
        disableCanvas()
        applyPreview()
    }

    private fun setToggleIcon(run: Boolean) {
        // FlowRunner 的回调可能来自后台协程线程，改 View 必须切回主线程
        val v = toggleBtn ?: return
        v.post { v.setRunning(run) }
    }

    /** 编辑工具条拖动后同步回主悬浮条位置（退出编辑后悬浮条出现在同一锚点） */
    fun saveBarPosition(x: Int, y: Int) {
        getSharedPreferences("cf_ui", MODE_PRIVATE).edit()
            .putInt("bar_x", x).putInt("bar_y", y).apply()
    }

    private fun toggleRun() {
        if (running) {
            runner?.stopNow()
            notifyState()
            return
        }
        val flow = store.load()
        if (flow.program.isEmpty()) {
            toast("流程还是空的：先点「编辑」摆组件，再到编程页加卡片")
            return
        }
        if (edit?.isShowing == true) {
            toast("正在编辑中，先点「完成」或「退出」")
            return
        }
        startRunWith(flow, RunOptions())
    }

    private fun openQuickRunDialog() {
        if (running) {
            toast("正在运行中，短按暂停后再设置运行条件")
            return
        }
        if (edit?.isShowing == true) {
            toast("正在编辑中，先点「完成」或「退出」")
            return
        }
        val flow = store.load()
        if (flow.program.isEmpty()) {
            toast("流程还是空的：先点「编辑」摆组件，再到编程页加卡片")
            return
        }
        val w = wm ?: return
        val flowKey = store.editingFuncId?.let { "func:$it" }
            ?: store.activeKey?.let { "save:$it" }
            ?: "unsaved:${flow.name.ifBlank { "_default" }}"
        if (quickRun == null) quickRun = QuickRunOverlay(this, w)
        quickRun!!.show(flow, flowKey) { opts ->
            startRunWith(flow, opts)
        }
    }

    private fun startRunWith(flow: Flow, runOptions: RunOptions) {
        if (running) return
        // 眼睛睁着时预览层随运行保留（标记像素由 maskedRects 从模板查找中剔除，不干扰识别）
        running = true
        setToggleIcon(true)
        previewView?.postInvalidate()
        notifyState()
        synchronized(logs) { logs.clear() }
        val suffix = if (runOptions.isDefault()) "" else "（${runOptions.describeSummary(flow)}）"
        logLine("▶ 开始运行：${flow.name}$suffix")
        lateinit var r: FlowRunner
        r = FlowRunner(this, flow, store, object : FlowRunner.Listener {
            override fun onLog(line: String) {
                if (runner === r) logLine(line)
            }
            override fun onRunning(run: Boolean) {
                if (runner !== r) return
                running = run
                setToggleIcon(run)
                if (!run) uiHandler.post {
                    applyPreview()
                    previewView?.postInvalidate()
                }
                notifyState()
            }
            override fun onActive(compId: String?) {}
        }, runOptions)
        runner = r
        r.start()
    }

    fun logLine(line: String) {
        synchronized(logs) {
            if (logs.size >= 300) logs.removeFirst()
            logs.addLast(line)
        }
        Log.d("ClickFlow", line)
    }

    fun recentLogs(): List<String> = synchronized(logs) { logs.toList() }

    private fun enterEdit() {
        if (running) {
            toast("先按 ⏸ 停止再编辑")
            return
        }
        if (edit?.isShowing == true) return
        detachPreview()
        val ax = barParams?.x ?: getSharedPreferences("cf_ui", MODE_PRIVATE).getInt("bar_x", BarUi.px(this, 8))
        val ay = barParams?.y ?: getSharedPreferences("cf_ui", MODE_PRIVATE).getInt("bar_y", BarUi.px(this, 220))
        val acx = ax + (barView?.width ?: 0) / 2
        try {
            if (!sessionActive) createSession()
            if (edit == null) edit = EditOverlay(this, store)
            edit!!.show(ax, ay, acx)
        } catch (t: Throwable) {
            toast("进入编辑失败: ${t.message}")
            showBar()
        }
    }

    private enum class ProgrammingOrigin { NONE, BAR, EDIT }

    /** 从编辑层「流程」进入编程页时记下编辑工具条锚点，编程页关闭后据此回到编辑页而不是主页 */
    private var editReturnAnchor: Triple<Int, Int, Int>? = null
    private var programmingOrigin: ProgrammingOrigin = ProgrammingOrigin.NONE

    fun openProgramming() {
        if (programmingOrigin == ProgrammingOrigin.NONE) programmingOrigin = ProgrammingOrigin.BAR
        try {
            startActivity(
                Intent(this, ProgrammingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            programmingOrigin = ProgrammingOrigin.NONE
            editReturnAnchor = null
            toast("打开编程页失败: ${t.message}")
            showBar()
        }
    }

    fun openProgrammingFromEdit(anchorX: Int, anchorY: Int, anchorCenterX: Int) {
        editReturnAnchor = Triple(anchorX, anchorY, anchorCenterX)
        programmingOrigin = ProgrammingOrigin.EDIT
        openProgramming()
    }

    /** 编程页关闭：按进入来源精确返回（编辑层 → 回编辑层；主悬浮条 → 回悬浮条；存档页/其他页面 → 仅正常回退） */
    fun onProgrammingClosed() {
        val origin = programmingOrigin
        val a = editReturnAnchor
        programmingOrigin = ProgrammingOrigin.NONE
        editReturnAnchor = null
        when (origin) {
            ProgrammingOrigin.EDIT -> if (a != null) {
                try {
                    if (edit?.isShowing != true) {
                        if (edit == null) edit = EditOverlay(this, store)
                        edit!!.show(a.first, a.second, a.third)
                    }
                    return
                } catch (t: Throwable) {
                    toast("返回编辑页失败: ${t.message}")
                }
                showBar()
            }
            ProgrammingOrigin.BAR -> showBar()
            ProgrammingOrigin.NONE -> Unit
        }
    }

    data class TouchSample(val x: Float, val y: Float, val tMs: Long)

    sealed class ForwardedPlan {
        data class Tap(val x: Float, val y: Float, val durationMs: Long) : ForwardedPlan()
        data class ControlledDrag(
            val points: List<Pair<Float, Float>>,
            val sweepDurationMs: Long,
            val holdMs: Long
        ) : ForwardedPlan()
        data class Fling(
            val points: List<Pair<Float, Float>>,
            val durationMs: Long
        ) : ForwardedPlan()
    }

    /**
     * 编辑层空白处转发：按真实轨迹与抬手瞬时速度转发给底下应用。
     * - 点按 / 长按：原位按住实际时长
     * - 拖动停住（抬手前停稳或末段速度低）：快速滑完真实轨迹并在终点按住 110ms 再抬起，彻底消除长距离慢拖后的惯性飞滑
     * - 甩动滑屏（抬手末段速度高）：按真实末段甩动速度一次发完，保留自然惯性滚动
     */
    fun dispatchForwardedGesture(samples: List<TouchSample>, moved: Boolean) {
        if (canvasView == null || samples.isEmpty()) return
        val dp = resources.displayMetrics.density
        when (val plan = analyzeForwardedGesture(samples, moved, dp)) {
            null -> return
            is ForwardedPlan.Tap -> dispatchTouch(plan.x, plan.y, plan.x, plan.y, plan.durationMs)
            is ForwardedPlan.Fling -> {
                dispatchStrokeChain(buildPath(plan.points), plan.durationMs, holdAtEnd = null)
            }
            is ForwardedPlan.ControlledDrag -> {
                val end = plan.points.last()
                val holdPath = Path().apply {
                    moveTo(end.first, end.second)
                    lineTo(end.first + 0.5f, end.second + 0.5f)
                }
                dispatchStrokeChain(buildPath(plan.points), plan.sweepDurationMs, holdAtEnd = holdPath)
            }
        }
    }

    private fun buildPath(points: List<Pair<Float, Float>>): Path = Path().apply {
        val first = points.first()
        moveTo(first.first, first.second)
        for (i in 1 until points.size) {
            lineTo(points[i].first, points[i].second)
        }
    }

    private fun dispatchStrokeChain(bodyPath: Path, bodyDur: Long, holdAtEnd: Path?) {
        if (canvasView == null) return
        val token = ++injectToken
        injectBlocked = true
        applyCanvasTouch()
        val restored = booleanArrayOf(false)
        fun finish() {
            if (restored[0]) return
            restored[0] = true
            if (token != injectToken) return
            injectBlocked = false
            applyCanvasTouch()
        }
        val holdDur = if (holdAtEnd != null) 110L else 0L
        uiHandler.postDelayed({ finish() }, bodyDur + holdDur + 800L)
        try {
            val willContinue = holdAtEnd != null
            val s1 = GestureDescription.StrokeDescription(bodyPath, 0L, bodyDur, willContinue)
            val dispatched = dispatchGesture(
                GestureDescription.Builder().addStroke(s1).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        uiHandler.post {
                            if (token != injectToken || holdAtEnd == null) {
                                finish()
                                return@post
                            }
                            try {
                                val s2 = s1.continueStroke(holdAtEnd, 0L, 110L, false)
                                val ok2 = dispatchGesture(
                                    GestureDescription.Builder().addStroke(s2).build(),
                                    object : GestureResultCallback() {
                                        override fun onCompleted(gd: GestureDescription?) { uiHandler.post { finish() } }
                                        override fun onCancelled(gd: GestureDescription?) { uiHandler.post { finish() } }
                                    },
                                    null
                                )
                                if (!ok2) finish()
                            } catch (_: Throwable) {
                                finish()
                            }
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        uiHandler.post { finish() }
                    }
                },
                null
            )
            if (!dispatched) finish()
        } catch (_: Throwable) {
            finish()
        }
    }

    fun dispatchTouch(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            val dx = x2 - x1
            val dy = y2 - y1
            if (dx * dx + dy * dy < 4f) lineTo(x1 + 0.5f, y1 + 0.5f) else lineTo(x2, y2)
        }
        dispatchStrokeChain(path, duration.coerceIn(40L, 1500L), holdAtEnd = null)
    }

    fun toastX(msg: String) = toast(msg)

    /** 当前由本服务绘制、会被截进屏幕的浮层矩形（求置信度时剔除这些像素） */
    fun maskedRects(): List<Rect> {
        val out = ArrayList<Rect>()
        val v = barView
        val p = barParams
        if (barWindowShown && v != null && p != null && v.width > 0 && v.height > 0) {
            out.add(Rect(p.x, p.y, p.x + v.width, p.y + v.height))
        }
        previewView?.let { out.addAll(it.maskedRects()) }
        return out
    }

    // ---------------- 设备能力：截图 / 手势 ----------------

    /** 供主页授予 MediaProjection 截图权限（Android 10 及以下唯一通路；11+ 作为后备）。 */
    fun setProjection(resultCode: Int, data: Intent?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ensureForeground()
        val g = grabber ?: ProjectionGrabber(this).also { grabber = it }
        val ok = g.start(resultCode, data)
        if (ok) {
            captureError = null
            toast("截图授权成功（MediaProjection，${screenSizeText()}）")
        } else {
            captureError = g.error ?: "投影启动失败"
            toast("截图授权失败: $captureError")
        }
        notifyState()
    }

    fun isProjectionReady(): Boolean = grabber?.isReady == true

    fun captureModeText(): String {
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "无障碍 takeScreenshot（Android 11+）"
        else "MediaProjection（Android 10 及以下必需）"
        val p = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> if (isProjectionReady()) "已授权" else "未授权（去点「授权截图」）"
            isProjectionReady() -> "已授权（备用）"
            else -> "未授权（不影响 Android 11+）"
        }
        return "$base\nMediaProjection：$p"
    }

    fun captureFailReason(): String = captureError ?: "截图失败"

    @SuppressLint("Deprecation")
    private fun screenSizeText(): String {
        val dm = resources.displayMetrics
        return "${dm.widthPixels}x${dm.heightPixels}"
    }

    /** 整屏像素尺寸（含状态栏/导航栏，1080×2412）；组件归一化坐标、px 定位、截图裁剪都用它 */
    fun displaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val b = wm?.currentWindowMetrics?.bounds
                if (b != null && b.width() > 0 && b.height() > 0) return b.width() to b.height()
            } catch (_: Throwable) {}
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun ensureForeground() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val chId = "cf_capture"
            nm.createNotificationChannel(
                NotificationChannel(chId, "截图通道", NotificationManager.IMPORTANCE_LOW)
            )
            val n = Notification.Builder(this, chId)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("ClickFlow")
                .setContentText("截屏授权已连接，用于条件判断")
                .setOngoing(true)
                .build()
            startForeground(9001, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (t: Throwable) {
            Log.w("ClickFlow", "startForeground 失败: ${t.message}")
        }
    }

    /**
     * 截图统一入口：
     *  - Android 11+：无障碍 takeScreenshot（失败且已授权投影时回退）
     *  - Android 8~10：MediaProjection（需在主页先点「授权截图」）
     * 返回软件 ARGB_8888 Bitmap；失败返回 null，原因见 captureFailReason()。
     */
    suspend fun capture(timeoutMs: Long = 0L): Bitmap? {
        captureError = null
        val startAt = SystemClock.uptimeMillis()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            shotLock.withLock {
                while (true) {
                    val wait = 350L - (SystemClock.uptimeMillis() - lastShotAt)
                    if (wait > 0) delay(wait)
                    lastShotAt = SystemClock.uptimeMillis()
                    val r = captureAccessibilityRaw()
                    if (r.first != null) return r.first!!
                    val code = r.second
                    captureError = if (code != 0) "无障碍截图失败（code=$code），等待重试" else "无障碍截图返回空，等待重试"
                    // 非限流类失败且已授权投影时，顺手试一次投影取帧
                    if (code != 3) {
                        val g = grabber
                        if (g != null && g.isReady) {
                            val p = withContext(Dispatchers.IO) { g.grab() }
                            if (p != null) return p
                        }
                    }
                    if (timeoutMs > 0L && SystemClock.uptimeMillis() - startAt >= timeoutMs) {
                        captureError = "等待截图超时"
                        return null
                    }
                    delay(350)
                }
            }
        }
        val g = grabber
        if (g != null && g.isReady) {
            val b = withContext(Dispatchers.IO) { g.grab() }
            if (b != null) return b
            captureError = g.error ?: "投影取帧超时"
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            captureError = "Android 10 及以下需先到主页点「授权截图」（MediaProjection）"
        }
        return null
    }

    data class BurstCapture(
        val frames: List<Bitmap>,
        val screenWidth: Int,
        val screenHeight: Int,
        val cropRect: Rect,
        val isRealtime: Boolean
    )

    /**
     * 动态快照多帧连拍：
     *  - 已授权 MediaProjection：启用实时流回调，约 1s 内抓 15~30 帧（仅裁剪采样框区域，低内存零卡顿）
     *  - 未授权投影（Android 11+）：自动退化为无障碍 takeScreenshot 低帧率连拍（约 4 帧）
     */
    suspend fun captureBurst(
        rectNorm: android.graphics.RectF,
        durationMs: Long = 1000L,
        maxFrames: Int = 30,
        onProgress: ((Int) -> Unit)? = null
    ): BurstCapture? {
        captureError = null
        val g = grabber
        if (g != null && g.isReady) {
            val br = withContext(Dispatchers.IO) {
                g.grabBurst(rectNorm, durationMs = durationMs, maxFrames = maxFrames, onProgress = onProgress)
            }
            if (br != null && br.frames.isNotEmpty()) {
                return BurstCapture(br.frames, br.screenWidth, br.screenHeight, br.cropRect, isRealtime = true)
            }
            captureError = g.error ?: "投影实时连拍失败"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val targetFallback = 4
            val frames = ArrayList<Bitmap>(targetFallback)
            var sw = 0
            var sh = 0
            var cropRect: Rect? = null
            for (i in 0 until targetFallback) {
                val full = capture(timeoutMs = 2000L) ?: break
                try {
                    if (sw == 0 || sh == 0) {
                        sw = full.width
                        sh = full.height
                        val l = Math.round(rectNorm.left * sw).coerceIn(0, sw - 1)
                        val t = Math.round(rectNorm.top * sh).coerceIn(0, sh - 1)
                        val r = Math.round(rectNorm.right * sw).coerceIn(l + 1, sw)
                        val b = Math.round(rectNorm.bottom * sh).coerceIn(t + 1, sh)
                        cropRect = Rect(l, t, r, b)
                    }
                    val cr = cropRect!!
                    if (cr.right <= full.width && cr.bottom <= full.height) {
                        frames.add(Bitmap.createBitmap(full, cr.left, cr.top, cr.width(), cr.height()))
                        onProgress?.invoke(frames.size)
                    }
                } finally {
                    try { full.recycle() } catch (_: Throwable) {}
                }
            }
            if (frames.isNotEmpty() && cropRect != null) {
                return BurstCapture(frames, sw, sh, cropRect, isRealtime = false)
            }
        } else if (captureError == null) {
            captureError = "Android 10 及以下需先到主页点「授权截图」（MediaProjection）"
        }
        return null
    }

    /** 无障碍 takeScreenshot（Android 11+）：挂起到回调返回 (位图, 错误码)，失败位图为 null。 */
    @SuppressLint("NewApi")
    private suspend fun captureAccessibilityRaw(): Pair<Bitmap?, Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null to -1
        return try {
            suspendCancellableCoroutine { cont ->
                val cb = object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var bmp: Bitmap? = null
                        try {
                            val hb = result.hardwareBuffer
                            try {
                                val wrapped = Bitmap.wrapHardwareBuffer(hb, null)
                                bmp = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hb.close()
                            }
                        } catch (_: Throwable) {
                        }
                        if (cont.isActive) cont.resume(bmp to 0)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null to errorCode)
                    }
                }
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, cb)
            }
        } catch (t: Throwable) {
            null to -2
        }
    }

    /** 抓取当前活动窗口的无障碍节点树（文字/描述/ID/坐标）。纯内存读取，不截图。 */
    @Suppress("DEPRECATION")
    fun dumpNodes(maxLines: Int = 120): String {
        val root = rootInActiveWindow ?: return "当前窗口无节点树（rootInActiveWindow 为 null）"
        val out = StringBuilder()
        var count = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (count >= maxLines) return
            val text = node.text?.toString() ?: ""
            val desc = node.contentDescription?.toString() ?: ""
            val id = node.viewIdResourceName ?: ""
            val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
            if (text.isNotEmpty() || desc.isNotEmpty() || node.isClickable) {
                count++
                val r = Rect()
                node.getBoundsInScreen(r)
                for (i in 0 until minOf(depth, 8)) out.append("  ")
                if (text.isNotEmpty()) out.append('"').append(text.take(30)).append("\" ")
                if (desc.isNotEmpty()) out.append("[desc:").append(desc.take(20)).append("] ")
                out.append(cls)
                if (id.isNotEmpty()) out.append(" #").append(id.substringAfterLast('/'))
                out.append(" ").append(r.toShortString())
                if (node.isClickable) out.append(" clk")
                out.append("\n")
            }
            for (i in 0 until node.childCount) {
                val ch = node.getChild(i) ?: continue
                walk(ch, depth + 1)
                if (count >= maxLines) return
            }
        }
        walk(root, 0)
        val head = "窗口: ${root.packageName} / ${root.className}\n"
        return if (count == 0) {
            head + "节点树为空（页面可能是自绘 / Flutter / 未暴露无障碍节点的 WebView）"
        } else {
            head + "共列出 $count 个节点（含文字/描述/可点击）：\n" + out.toString()
        }
    }

    /** 在屏幕坐标 (x,y) 处点按，按住 holdMs 毫秒。 */
    fun tap(x: Float, y: Float, holdMs: Long = 40L): Boolean {
        return try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, holdMs.coerceAtLeast(1L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (t: Throwable) {
            false
        }
    }

    data class TimedTap(val x: Float, val y: Float, val startMs: Long, val holdMs: Long)

    /** 同时点多处：把多个点按笔（每笔一条路径）放进同一次手势，同时按下/抬起 */
    fun tapMany(points: List<Triple<Float, Float, Long>>): Boolean {
        if (points.isEmpty()) return false
        if (points.size == 1) {
            val p = points[0]
            return tap(p.first, p.second, p.third)
        }
        return try {
            val b = GestureDescription.Builder()
            for ((x, y, holdMs) in points) {
                val path = Path().apply { moveTo(x, y) }
                b.addStroke(GestureDescription.StrokeDescription(path, 0, holdMs.coerceAtLeast(1L)))
            }
            dispatchGesture(b.build(), null, null)
        } catch (t: Throwable) {
            false
        }
    }

    /** 时序连点：同一手势内按 startMs 错峰调度多笔点击（单次最多 10 笔，总时长上限 60s） */
    fun tapSequence(strokes: List<TimedTap>): Boolean {
        if (strokes.isEmpty()) return false
        if (strokes.size == 1 && strokes[0].startMs <= 0L) {
            val s = strokes[0]
            return tap(s.x, s.y, s.holdMs)
        }
        return try {
            val maxBatch = android.accessibilityservice.GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
            val b = GestureDescription.Builder()
            for (s in strokes.take(maxBatch)) {
                val path = Path().apply { moveTo(s.x, s.y) }
                b.addStroke(
                    GestureDescription.StrokeDescription(
                        path,
                        s.startMs.coerceAtLeast(0L),
                        s.holdMs.coerceAtLeast(1L)
                    )
                )
            }
            dispatchGesture(b.build(), null, null)
        } catch (t: Throwable) {
            false
        }
    }

    /** 从 (x1,y1) 滑到 (x2,y2)，用时 durMs 毫秒。 */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durMs: Long = 300L): Boolean {
        return try {
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, durMs.coerceAtLeast(1L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (t: Throwable) {
            false
        }
    }

    /** 沿多个轨迹点依次连续滑动，总耗时 durMs 毫秒。 */
    fun swipePath(points: List<Pair<Float, Float>>, durMs: Long = 500L): Boolean {
        if (points.size < 2) return false
        return try {
            val path = Path()
            val p0 = points[0]
            path.moveTo(p0.first, p0.second)
            var moved = false
            for (i in 1 until points.size) {
                val pt = points[i]
                val dx = pt.first - points[i - 1].first
                val dy = pt.second - points[i - 1].second
                if (dx * dx + dy * dy >= 1f) moved = true
                path.lineTo(pt.first, pt.second)
            }
            if (!moved) path.lineTo(p0.first + 0.5f, p0.second + 0.5f)
            val stroke = GestureDescription.StrokeDescription(path, 0, durMs.coerceIn(1L, 60_000L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (t: Throwable) {
            false
        }
    }

    /** 沿点列按每段独立时间间隔滑动（支持手动多段变速拖动与手指录轨回放）。 */
    fun swipeTimedPath(points: List<Pair<Float, Float>>, segDurs: List<Long>): Boolean =
        swipeTimedPathInternal(points, segDurs, onFinished = null)

    /**
     * 录轨完成后同步将简化后的真实时序轨迹派发给底层页面执行：
     * 执行期间临时设置画布窗穿透（绿色轨迹预览保留），完成后恢复拦截并回调，
     * 便于用户在保存前直观验证底层页面响应是否与保存轨迹一致。
     */
    fun dispatchRecordedPathSync(
        points: List<Pair<Float, Float>>,
        segDurs: List<Long>,
        onComplete: (dispatched: Boolean) -> Unit
    ) {
        if (canvasView == null || points.size < 2) {
            onComplete(false)
            return
        }
        val token = ++injectToken
        injectBlocked = true
        applyCanvasTouch()
        val restored = booleanArrayOf(false)
        var wasDispatched = false
        fun finish(dispatched: Boolean) {
            if (restored[0]) return
            restored[0] = true
            if (token == injectToken) {
                injectBlocked = false
                applyCanvasTouch()
            }
            onComplete(dispatched)
        }
        val totalDur = segDurs.sumOf { it.coerceAtLeast(1L) }.coerceIn(50L, 60_000L)
        uiHandler.postDelayed({ finish(wasDispatched) }, totalDur + 1200L)
        wasDispatched = swipeTimedPathInternal(points, segDurs) { ok ->
            uiHandler.post { finish(ok) }
        }
        if (!wasDispatched) finish(false)
    }

    private fun swipeTimedPathInternal(
        points: List<Pair<Float, Float>>,
        segDurs: List<Long>,
        onFinished: ((Boolean) -> Unit)?
    ): Boolean {
        val stages = buildTimedStrokeStages(points, segDurs)
        if (stages.isEmpty()) {
            onFinished?.invoke(false)
            return false
        }
        fun stagePath(pts: List<Pair<Float, Float>>): Path {
            val path = Path()
            val p0 = pts[0]
            path.moveTo(p0.first, p0.second)
            var moved = false
            for (i in 1 until pts.size) {
                val pt = pts[i]
                val dx = pt.first - pts[i - 1].first
                val dy = pt.second - pts[i - 1].second
                if (dx * dx + dy * dy >= 0.25f) moved = true
                path.lineTo(pt.first, pt.second)
            }
            if (!moved) path.lineTo(p0.first + 0.5f, p0.second + 0.5f)
            return path
        }
        return try {
            if (stages.size == 1) {
                val st = stages[0]
                val stroke = GestureDescription.StrokeDescription(
                    stagePath(st.points),
                    0L,
                    st.durationMs.coerceIn(1L, 60_000L)
                )
                val cb = if (onFinished == null) null else object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onFinished(true)
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onFinished(false)
                    }
                }
                return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), cb, null)
            }
            fun dispatchFrom(index: Int, prevStroke: GestureDescription.StrokeDescription?): Boolean {
                val st = stages[index]
                val willContinue = index < stages.lastIndex
                val path = stagePath(st.points)
                val dur = st.durationMs.coerceIn(1L, 60_000L)
                val stroke = if (prevStroke == null) {
                    GestureDescription.StrokeDescription(path, 0L, dur, willContinue)
                } else {
                    prevStroke.continueStroke(path, 0L, dur, willContinue)
                }
                val cb = if (!willContinue && onFinished == null) null else object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (!willContinue) {
                            onFinished?.invoke(true)
                            return
                        }
                        uiHandler.post {
                            try {
                                val nextOk = dispatchFrom(index + 1, stroke)
                                if (!nextOk) onFinished?.invoke(false)
                            } catch (_: Throwable) {
                                onFinished?.invoke(false)
                            }
                        }
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onFinished?.invoke(false)
                    }
                }
                return dispatchGesture(
                    GestureDescription.Builder().addStroke(stroke).build(),
                    cb,
                    null
                )
            }
            dispatchFrom(0, null)
        } catch (t: Throwable) {
            onFinished?.invoke(false)
            false
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
