package com.clickflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * 采集/编辑层：
 *  - 画布上显示坐标点（绿圈，可拖；首次点选中，再点开改名/坐标/删除）
 *  - 工具条中间固定两个动作键：
 *      空闲：采样 / 快照
 *      采样中：取消 / 拍摄（橙色取景框，可拖可缩放）
 *      快照可视化：取消 / 保存（蓝色半透明画面+灰虚线模板框不可拖，蓝框检测范围可拖可缩放，
 *                  「+点」添加橙色瞄准镜相对锚点）
 *  - 「快照」列表每项有 预览（回到画布可视化）/ 编辑（快照设置）/ 删除
 */
class EditOverlay(private val svc: ClickFlowService, private val store: FlowStore) {

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(Dispatchers.Main)
    var flow: Flow = Flow()
    private var layer: EditLayerView? = null
    private var showing = false
    private var toolbar: LinearLayout? = null
    private var actionBtn1: TextView? = null
    private var actionBtn2: TextView? = null
    private var recPathBtn: TextView? = null
    private var deleteBtn: TextView? = null
    private var undoBtn: BarUi.ArrowView? = null
    private var redoBtn: BarUi.ArrowView? = null
    private var layerHidden = false
    private var capturing = false
    private var libPanel: View? = null
    private var detailPanel: View? = null
    private var pickerPanel: View? = null
    private var pickerCallback: ((String) -> Unit)? = null
    private var inputPanel: View? = null
    private var inputCleanup: (() -> Unit)? = null
    /** 撤回/重做状态：流程 JSON + 采样框与采样中 + 预览上下文（保证采样/预览中间过程也能撤回） */
    private data class UndoState(
        val json: String,
        val sampleActive: Boolean,
        val sl: Float, val st: Float, val sr: Float, val sb: Float,
        val previewId: String?,
        val previewBase: String?,
        val previewDepth: Int
    )
    private val undoStack = ArrayDeque<UndoState>()
    private val redoStack = ArrayDeque<UndoState>()
    private var dragStartState: UndoState? = null

    /** 临时采样框（归一化 left,top,right,bottom） */
    var tempSampleActive = false
    var sampleRect = RectF(0.15f, 0.42f, 0.85f, 0.54f)
    var activeSampleTemplate: SnapshotTemplate? = null

    /** 快照批量设置选中项 */
    private var snapshotBatchMode = false
    private val snapshotBatchSelected = LinkedHashSet<String>()

    /** 删除模式：点亮「删除」后点画布上的点/相对锚点直接删除，与采样互斥 */
    var deleteMode = false
        internal set

    /** 录轨模式：在编辑画布上按住滑动直接采集点列与真实时间间隔，用于统一「拖动」积木 */
    var recordPathMode = false
        private set

    /** 当前在画布上预览的已保存录轨 id */
    var previewPathId: String? = null
        private set

    /** 刚录完、待命名保存的临时轨迹（在弹窗背后实时预览） */
    var pendingRecordedPath: RecordedPath? = null
        private set

    /** 录轨抬手后正在向底层真实页面同步回放 */
    var replayingRecordedPath = false
        private set

    /** 正在画布上可视化的快照 id；非空时处于「取消 / 保存」态 */
    private var previewId: String? = null
    private var previewBaseJson: String? = null
    private var previewUndoDepth = 0
    private var previewBmp: Bitmap? = null
    private var previewMaskOverlayBmp: Bitmap? = null

    fun previewSnapshot(): Snapshot? = previewId?.let { id -> flow.snapshots.firstOrNull { it.id == id } }
    fun previewBitmap(): Bitmap? = previewBmp
    fun previewMaskOverlayBitmap(): Bitmap? = previewMaskOverlayBmp
    fun activePreviewPath(): RecordedPath? =
        pendingRecordedPath ?: previewPathId?.let { id -> flow.recordedPaths.firstOrNull { it.id == id } }

    internal fun hasOpenInputDialog(): Boolean = inputPanel != null

    private var cachedUsageFlowRef: Flow? = null
    private var cachedUsage: CardRules.FlowUsage? = null

    fun invalidateUsageCache() {
        cachedUsage = null
    }

    fun flowUsage(): CardRules.FlowUsage {
        val cur = cachedUsage
        if (cur != null && cachedUsageFlowRef === flow) return cur
        val u = CardRules.collectFlowUsage(flow) { fid ->
            try { store.loadFunc(fid) } catch (_: Throwable) { null }
        }
        cachedUsageFlowRef = flow
        cachedUsage = u
        return u
    }

    val isShowing: Boolean get() = showing

    fun createCanvas(): EditLayerView {
        val v = EditLayerView(svc, this)
        layer = v
        return v
    }

    fun show(anchorX: Int, anchorY: Int, anchorCenterX: Int) {
        if (showing) return
        flow = store.load()
        invalidateUsageCache()
        undoStack.clear()
        redoStack.clear()
        showing = true
        capturing = false
        tempSampleActive = false
        deleteMode = false
        recordPathMode = false
        clearPathPreview()
        clearPreview()
        buildToolbar(anchorX, anchorY, anchorCenterX)
        if (!showing) return
        // 眼睛全局统一：进入编辑自动睁眼保证画布可见，返回主条保持当前状态
        svc.setEyeVisible(true)
        layerHidden = !svc.isLayoutPreviewOn
        layer?.visibility = if (layerHidden) View.INVISIBLE else View.VISIBLE
        layer?.selectedPointId = null
        layer?.selectedRelId = null
        layer?.selectedPathId = null
        svc.setCanvasPassthrough(layerHidden)
        layer?.invalidate()
        refreshToolbar()
    }

    fun hide(restoreMainBar: Boolean = true) {
        closeAllPanels()
        if (previewId != null) exitPreview(true)
        if (showing) save()
        showing = false
        layer?.visibility = View.VISIBLE
        toolbar = null
        actionBtn1 = null
        actionBtn2 = null
        recPathBtn = null
        deleteBtn = null
        undoBtn = null
        redoBtn = null
        layerHidden = false
        capturing = false
        tempSampleActive = false
        deleteMode = false
        recordPathMode = false
        clearPathPreview()
        clearPreview()
        undoStack.clear()
        redoStack.clear()
        dragStartState = null
        svc.exitEditMode()
        if (!restoreMainBar) svc.hideBar()
    }

    fun onSessionClosed() {
        closeAllPanels()
        showing = false
        layer?.visibility = View.VISIBLE
        layer = null
        toolbar = null
        actionBtn1 = null
        actionBtn2 = null
        recPathBtn = null
        deleteBtn = null
        undoBtn = null
        redoBtn = null
        layerHidden = false
        capturing = false
        tempSampleActive = false
        deleteMode = false
        recordPathMode = false
        clearPathPreview()
        clearPreview()
        undoStack.clear()
        redoStack.clear()
        dragStartState = null
    }

    fun save() {
        invalidateUsageCache()
        try { store.save(flow) } catch (_: Throwable) {}
    }

    fun onSelect() {}
    fun onChanged() {}
    fun scheduleSave() { save() }

    private fun setVisible(b: Boolean) {
        val vis = if (b) View.VISIBLE else View.INVISIBLE
        layer?.visibility = if (b && !layerHidden) View.VISIBLE else View.INVISIBLE
        toolbar?.visibility = vis
        svc.setBarOverlayVisible(b)
    }

    private fun buildToolbar(anchorX: Int, anchorY: Int, anchorCenterX: Int) {
        val wwc = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val content = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun btn(label: String, onTap: () -> Unit): TextView {
            val t = BarUi.textItem(svc, label, hPadDp = 5, vPadDp = 5, onTap = onTap)
            content.addView(t, wwc)
            return t
        }
        btn("+点") { onAddPoint() }
        actionBtn1 = btn("采样") { startSampling() }
        actionBtn2 = btn("快照") { openSnapshotList() }
        recPathBtn = btn("录轨") { toggleRecordPathMode() }
        deleteBtn = btn("删除") { toggleDeleteMode() }
        content.addView(BarUi.divider(svc))
        svc.moveEyeToEditContent(content)
        fun arrow(left: Boolean, onTap: () -> Unit): BarUi.ArrowView {
            val a = BarUi.arrow(svc, left)
            a.setOnClickListener { onTap() }
            content.addView(a, wwc)
            return a
        }
        undoBtn = arrow(true) { doUndo() }
        redoBtn = arrow(false) { doRedo() }
        updateUndoButtons()
        content.addView(BarUi.divider(svc))
        btn("存档") { saveArchive() }
        btn("流程") {
            save()
            hide(restoreMainBar = false)
            svc.openProgrammingFromEdit(anchorX, anchorY, anchorCenterX)
        }
        content.addView(BarUi.divider(svc))
        btn("返回") { hide() }.apply {
            setTextColor(0xFF93C5FD.toInt())
        }

        toolbar = content
        if (!svc.enterEditMode(content)) {
            showing = false
            svc.toastX("进入编辑失败")
        }
    }

    private fun setAction(btn: TextView?, label: String, onTap: () -> Unit) {
        if (btn == null) return
        btn.text = label
        btn.setOnClickListener { onTap() }
    }

    /** 中间动作键按状态切换：空闲 采样/快照/录轨 ↔ 采样中 取消/拍摄/动拍/模板 ↔ 预览 取消/保存 */
    private fun refreshToolbar() {
        when {
            tempSampleActive -> {
                setAction(actionBtn1, "取消") { cancelSampling() }
                setAction(actionBtn2, "拍摄") { doCapture() }
                setAction(recPathBtn, "动拍") { doBurstCapture() }
                setAction(deleteBtn, "模板") { chooseSamplingTemplate(onPicked = { tpl -> applySamplingTemplate(tpl) }) }
            }
            previewId != null -> {
                setAction(actionBtn1, "取消") { exitPreview(false) }
                setAction(actionBtn2, "保存") { exitPreview(true) }
                setAction(recPathBtn, "录轨") { toggleRecordPathMode() }
                setAction(deleteBtn, "删除") { toggleDeleteMode() }
            }
            recordPathMode -> {
                setAction(actionBtn1, "取消") { exitRecordPathMode() }
                setAction(actionBtn2, "轨迹") { openRecordedPathList() }
                setAction(recPathBtn, "录轨") { toggleRecordPathMode() }
                setAction(deleteBtn, "删除") { toggleDeleteMode() }
            }
            else -> {
                setAction(actionBtn1, "采样") { startSampling() }
                setAction(actionBtn2, "快照") { openSnapshotList() }
                setAction(recPathBtn, "录轨") { toggleRecordPathMode() }
                setAction(deleteBtn, "删除") { toggleDeleteMode() }
            }
        }
        fun styleTogglePill(btn: TextView?, active: Boolean, color: Int) {
            if (btn == null) return
            if (active) {
                btn.setTextColor(Color.WHITE)
                btn.setShadowLayer(0f, 0f, 0f, 0)
                val pill = GradientDrawable().apply {
                    cornerRadius = BarUi.barPx(svc, 9).toFloat()
                    setColor(color)
                }
                btn.background = android.graphics.drawable.InsetDrawable(
                    pill,
                    BarUi.barPx(svc, 2),
                    BarUi.barPx(svc, 1),
                    BarUi.barPx(svc, 2),
                    BarUi.barPx(svc, 1)
                )
            } else {
                btn.setTextColor(BarUi.TEXT)
                btn.setShadowLayer(0f, 0f, 0f, 0)
                btn.background = null
            }
            btn.setPadding(BarUi.barPx(svc, 5), BarUi.barPx(svc, 5), BarUi.barPx(svc, 5), BarUi.barPx(svc, 5))
        }
        if (tempSampleActive) {
            styleTogglePill(recPathBtn, true, 0xFFD97706.toInt())
            styleTogglePill(deleteBtn, activeSampleTemplate != null, 0xFF7C3AED.toInt())
        } else {
            styleTogglePill(recPathBtn, recordPathMode, 0xFF059669.toInt())
            styleTogglePill(deleteBtn, deleteMode, 0xFFDC2626.toInt())
        }
    }

    private fun clearPathPreview() {
        previewPathId = null
        pendingRecordedPath = null
        replayingRecordedPath = false
    }

    private fun toggleRecordPathMode() {
        if (recordPathMode) {
            exitRecordPathMode()
            return
        }
        closeAllPanels()
        if (previewId != null) exitPreview(true)
        tempSampleActive = false
        deleteMode = false
        recordPathMode = true
        pendingRecordedPath = null
        if (layerHidden) svc.setEyeVisible(true)
        refreshToolbar()
        layer?.invalidate()
        svc.toastX("请在屏幕上按住滑动录制轨迹（点「轨迹」管理）")
    }

    private fun exitRecordPathMode() {
        recordPathMode = false
        replayingRecordedPath = false
        pendingRecordedPath = null
        refreshToolbar()
        layer?.invalidate()
    }

    fun onPathRecorded(raw: List<ClickFlowService.TouchSample>, w: Float, h: Float) {
        if (replayingRecordedPath) return
        val samples = Flow.simplifyPathSamples(raw, w, h)
        if (samples.size < 2) {
            svc.toastX("滑动太短，请重新录制")
            return
        }
        val defaultName = store.uniquePathName(flow)
        val rp = RecordedPath(id = "", name = defaultName, samples = samples.toMutableList())
        pendingRecordedPath = rp
        layer?.invalidate()
        showSaveRecordedPathDialog(rp, defaultName, w, h, allowDemo = true)
    }

    private fun showSaveRecordedPathDialog(
        rp: RecordedPath,
        defaultName: String,
        w: Float,
        h: Float,
        allowDemo: Boolean,
        statusPrefix: String = ""
    ) {
        val actions = if (!allowDemo) emptyList() else listOf(
            ActionSpec("演示", 0xFF059669.toInt(), 0xFFD1FAE5.toInt()) { vals ->
                val typedName = vals.firstOrNull()?.trim().orEmpty().ifEmpty { defaultName }
                // 关闭弹窗但保留待保存轨迹预览，演示完后再弹出「取消 / 保存」
                inputCleanup = null
                closeInputDialog()
                replayingRecordedPath = true
                layer?.invalidate()
                val ptsPx = rp.samples.map { (it.x * w) to (it.y * h) }
                val segDurs = rp.samples.drop(1).map { it.dtMs.toLong().coerceAtLeast(1L) }
                svc.dispatchRecordedPathSync(ptsPx, segDurs) { dispatched ->
                    replayingRecordedPath = false
                    if (!isShowing || !recordPathMode || pendingRecordedPath !== rp) return@dispatchRecordedPathSync
                    if (!dispatched) {
                        svc.toastX("演示派发失败（仍可保存）")
                    }
                    val prefix = if (dispatched) "已完成演示 · " else ""
                    showSaveRecordedPathDialog(rp, typedName, w, h, allowDemo = false, statusPrefix = prefix)
                }
            }
        )
        showInputDialog(
            title = "保存录制轨迹",
            message = "${statusPrefix}共 ${rp.samples.size} 个采样点 · 总时长 ${rp.totalDurationMs()}ms\n保存后可在「拖动」积木的「录轨 path」模式里选用",
            fields = listOf(FieldSpec("轨迹名称", defaultName, false)),
            columns = 1,
            leadingActions = actions
        ) { vals ->
            val nm = vals[0].trim().ifEmpty { store.uniquePathName(flow) }
            pushUndo()
            val saved = RecordedPath(
                id = store.nextPathId(flow),
                name = nm,
                samples = rp.samples.map { it.copy() }.toMutableList()
            )
            flow.recordedPaths.add(saved)
            save()
            pendingRecordedPath = null
            previewPathId = saved.id
            recordPathMode = false
            refreshToolbar()
            layer?.invalidate()
            svc.toastX("已保存轨迹「$nm」（${saved.samples.size}点 · ${saved.totalDurationMs()}ms）")
            true
        }
        inputCleanup = {
            if (pendingRecordedPath === rp) {
                pendingRecordedPath = null
                layer?.invalidate()
            }
        }
    }

    private fun toggleDeleteMode() {
        deleteMode = !deleteMode
        if (deleteMode) {
            tempSampleActive = false
            recordPathMode = false
            pendingRecordedPath = null
        }
        refreshToolbar()
        layer?.invalidate()
    }

    fun deletePoint(p: Point) {
        pushUndo()
        flow.points.removeAll { it.id == p.id }
        Flow.sanitizeReferences(flow)
        if (layer?.selectedPointId == p.id) layer?.selectedPointId = null
        save()
        layer?.invalidate()
    }

    fun deleteRel(snap: Snapshot, rp: RelPoint) {
        pushUndo()
        snap.rels.removeAll { it.id == rp.id }
        Flow.sanitizeReferences(flow)
        if (layer?.selectedRelId == rp.id) layer?.selectedRelId = null
        save()
        layer?.invalidate()
    }

    fun deleteRecordedPath(rp: RecordedPath) {
        pushUndo()
        flow.recordedPaths.removeAll { it.id == rp.id }
        if (previewPathId == rp.id) previewPathId = null
        Flow.sanitizeReferences(flow)
        if (layer?.selectedPathId == rp.id) layer?.selectedPathId = null
        save()
        layer?.invalidate()
    }

    fun openRecordedPathEditor(rp: RecordedPath) {
        val (swi, shi) = svc.displaySize()
        val sw = swi.toFloat()
        val sh = shi.toFloat()
        val first = rp.samples.firstOrNull()
        val last = rp.samples.lastOrNull()
        val sx = Math.round((first?.x ?: 0f) * sw)
        val sy = Math.round((first?.y ?: 0f) * sh)
        val ex = Math.round((last?.x ?: 0f) * sw)
        val ey = Math.round((last?.y ?: 0f) * sh)
        val curTotalMs = rp.totalDurationMs()
        val actions = mutableListOf(
            ActionSpec("删除", 0xFF991B1B.toInt(), 0xFFFEE2E2.toInt()) { _ ->
                closeInputDialog()
                deleteRecordedPath(rp)
            }
        )
        if (rp.samples.size >= 2) {
            actions.add(
                ActionSpec("演示", 0xFF059669.toInt(), 0xFFD1FAE5.toInt()) { _ ->
                    closeInputDialog()
                    if (replayingRecordedPath) return@ActionSpec
                    replayingRecordedPath = true
                    layer?.invalidate()
                    val ptsPx = rp.samples.map { (it.x * sw) to (it.y * sh) }
                    val segDurs = rp.samples.drop(1).map { it.dtMs.toLong().coerceAtLeast(1L) }
                    svc.dispatchRecordedPathSync(ptsPx, segDurs) { dispatched ->
                        replayingRecordedPath = false
                        layer?.invalidate()
                        if (!dispatched) svc.toastX("演示派发失败")
                    }
                }
            )
        }
        showInputDialog(
            title = "录制轨迹设置",
            message = "共 ${rp.samples.size} 个采样点 · 起点(${sx}px, ${sy}px) → 终点(${ex}px, ${ey}px)",
            fields = listOf(
                FieldSpec("名称", rp.name, numeric = false),
                FieldSpec("总时长（ms）", curTotalMs.toString(), numeric = true)
            ),
            columns = 1,
            leadingActions = actions
        ) { vals ->
            val nm = vals[0].trim()
            val newDur = vals[1].trim().toIntOrNull()
            val minDur = (rp.samples.size - 1).coerceAtLeast(10)
            when {
                nm.isEmpty() -> { svc.toastX("名称不能为空"); false }
                newDur == null || newDur < minDur -> { svc.toastX("总时长至少 ${minDur}ms"); false }
                else -> {
                    pushUndo()
                    rp.name = nm
                    if (newDur != curTotalMs && rp.samples.size >= 2) {
                        val oldSum = rp.samples.drop(1).sumOf { it.dtMs.coerceAtLeast(1) }.coerceAtLeast(1)
                        var acc = 0
                        for (i in 1 until rp.samples.size) {
                            val curDt = rp.samples[i].dtMs.coerceAtLeast(1)
                            val scaled = if (i == rp.samples.lastIndex) {
                                (newDur - acc).coerceAtLeast(1)
                            } else {
                                Math.round(curDt.toDouble() * newDur / oldSum).toInt().coerceAtLeast(1)
                            }
                            rp.samples[i].dtMs = scaled
                            acc += scaled
                        }
                    }
                    save()
                    layer?.invalidate()
                    true
                }
            }
        }
    }

    /** 服务统一切换眼睛：显示/隐藏编辑画布并同步触摸穿透 */
    fun applyEyeVisible(visible: Boolean) {
        layerHidden = !visible
        layer?.visibility = if (layerHidden) View.INVISIBLE else View.VISIBLE
        svc.setCanvasPassthrough(layerHidden)
        if (!layerHidden) layer?.invalidate()
    }

    private fun applySamplingTemplate(tpl: SnapshotTemplate?) {
        activeSampleTemplate = tpl
        sampleRect = if (tpl != null) {
            RectF(
                tpl.tx.coerceIn(0f, 0.96f),
                tpl.ty.coerceIn(0f, 0.96f),
                (tpl.tx + tpl.tw).coerceIn(0.04f, 1f),
                (tpl.ty + tpl.th).coerceIn(0.04f, 1f)
            )
        } else {
            RectF(0.15f, 0.42f, 0.85f, 0.54f)
        }
        refreshToolbar()
        layer?.invalidate()
    }

    private fun startSampling(presetTemplate: SnapshotTemplate? = null) {
        if (tempSampleActive) return
        closeAllPanels()
        val tpls = if (presetTemplate == null) store.listSnapshotTemplates() else emptyList()
        if (presetTemplate == null && tpls.isNotEmpty()) {
            chooseSamplingTemplate { chosen ->
                enterSamplingState(chosen)
            }
            return
        }
        enterSamplingState(presetTemplate)
    }

    private fun enterSamplingState(tpl: SnapshotTemplate?) {
        pushUndo()
        deleteMode = false
        recordPathMode = false
        pendingRecordedPath = null
        tempSampleActive = true
        applySamplingTemplate(tpl)
        if (tpl != null) {
            svc.toastX("已套用模板「${tpl.name}」：蓝框=查找范围，半透明点=预设瞄准点")
        }
    }

    private fun chooseSamplingTemplate(onPicked: (SnapshotTemplate?) -> Unit) {
        val tpls = store.listSnapshotTemplates()
        val pal = popupPalette()
        closeInputDialog()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()
        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(14f), px(36f), px(14f), px(20f))
            isClickable = true
            setOnClickListener { removePicker() }
        }
        val card = PopupCardLayout(svc, (shi * 0.72f).toInt()).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        fun tv(s: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(svc).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        }
        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, px(10f))
        }
        head.addView(tv("选择快照模板 / 采样方式", 15.5f, pal.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv("✕", 14f, pal.sub, true).apply {
            gravity = Gravity.CENTER; minWidth = px(28f); minHeight = px(28f)
            setOnClickListener { removePicker() }
        })
        card.addView(head)
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
        val list = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(6f), 0, px(6f)) }
        fun addChoice(label: String, tpl: SnapshotTemplate?) {
            list.addView(tv(label, 13f, pal.choiceFg, true).apply {
                setPadding(px(12f), px(10f), px(12f), px(10f))
                background = GradientDrawable().apply {
                    cornerRadius = px(10f).toFloat()
                    setColor(pal.choiceBg)
                    setStroke(px(1.1f).coerceAtLeast(1), pal.choiceStroke)
                }
                setOnClickListener {
                    removePicker()
                    onPicked(tpl)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(7f)
            })
        }
        addChoice("自由采样（默认居中取景框）", null)
        for (tpl in tpls) {
            addChoice("模板「${tpl.name}」 · ${tpl.rels.size}瞄准点 · 阈值${fmtNum(tpl.threshold * 100f)}%", tpl)
        }
        val sc = BoundedScrollView(svc, (shi * 0.48f).toInt()).apply { addView(list) }
        card.scrollBody = sc
        card.addView(sc)
        val cardW = min((swi * 0.85f).toInt(), px(390f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        removePicker()
        try {
            wm.addView(root, panelLp())
            pickerPanel = root
        } catch (_: Throwable) {}
    }

    fun cancelSampling() {
        if (!tempSampleActive) return
        pushUndo()
        tempSampleActive = false
        activeSampleTemplate = null
        refreshToolbar()
        layer?.invalidate()
    }

    // ---------------- 快照可视化（蓝色画面 + 蓝色检测范围框 + 橙色相对锚点） ----------------

    private fun startPreview(snapId: String) {
        val snap = flow.snapshots.firstOrNull { it.id == snapId } ?: return
        removeLib()
        tempSampleActive = false
        enterPreview(snap.id, snapshotJson(), undoStack.size)
    }

    /** 进入快照可视化编辑态；取消时回到 baseline */
    private fun enterPreview(snapId: String, baselineJson: String, undoDepth: Int) {
        previewId = snapId
        previewBaseJson = baselineJson
        previewUndoDepth = undoDepth
        loadPreviewBitmap(snapId)
        layer?.selectedPointId = null
        layer?.selectedRelId = null
        layer?.selectedPathId = null
        deleteMode = false
        recordPathMode = false
        clearPathPreview()
        if (layerHidden) svc.setEyeVisible(true)
        refreshToolbar()
        updateUndoButtons()
        layer?.invalidate()
    }

    private fun exitPreview(commit: Boolean) {
        val base = previewBaseJson
        if (!commit && base != null) {
            flow = Flow.fromJson(JSONObject(base))
            while (undoStack.size > previewUndoDepth) undoStack.removeLast()
            redoStack.clear()
            save()
        } else {
            save()
        }
        clearPreview()
        tempSampleActive = false
        deleteMode = false
        layer?.selectedPointId = null
        layer?.selectedPathId = null
        updateUndoButtons()
        refreshToolbar()
        layer?.invalidate()
    }

    private fun loadPreviewBitmap(snapId: String?) {
        previewBmp?.let { try { it.recycle() } catch (_: Throwable) {} }
        previewBmp = null
        previewMaskOverlayBmp?.let { try { it.recycle() } catch (_: Throwable) {} }
        previewMaskOverlayBmp = null
        if (snapId == null) return
        val snap = flow.snapshots.firstOrNull { it.id == snapId } ?: return
        previewBmp = if (snap.file.isEmpty()) null else store.loadSnapshot(snap.file)
        if (snap.dynMode == DynamicSnapshotAnalyzer.MODE_MASK && snap.maskFile.isNotBlank()) {
            val m = store.loadSnapshot(snap.maskFile)
            if (m != null) {
                try {
                    val mw = m.width
                    val mh = m.height
                    val px = IntArray(mw * mh)
                    m.getPixels(px, 0, mw, 0, 0, mw, mh)
                    for (i in px.indices) {
                        val a = (px[i] ushr 24) and 0xFF
                        px[i] = if (a <= 127) 0x77EF4444 else Color.TRANSPARENT
                    }
                    previewMaskOverlayBmp = Bitmap.createBitmap(px, mw, mh, Bitmap.Config.ARGB_8888)
                } finally {
                    try { m.recycle() } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun clearPreview() {
        previewId = null
        previewBaseJson = null
        loadPreviewBitmap(null)
        layer?.selectedRelId = null
    }

    // ---------------- 撤回 / 撤回撤回 ----------------

    private fun snapshotJson(): String = flow.toJson().toString()

    private fun captureState(): UndoState = UndoState(
        json = snapshotJson(),
        sampleActive = tempSampleActive,
        sl = sampleRect.left, st = sampleRect.top, sr = sampleRect.right, sb = sampleRect.bottom,
        previewId = previewId,
        previewBase = previewBaseJson,
        previewDepth = previewUndoDepth
    )

    private fun pushUndo() {
        undoStack.addLast(captureState())
        if (undoStack.size > 40) undoStack.removeFirst()
        redoStack.clear()
        updateUndoButtons()
    }

    private fun updateUndoButtons() {
        val canUndo = undoStack.isNotEmpty() && (previewId == null || undoStack.size > previewUndoDepth)
        undoBtn?.setAvailable(canUndo)
        redoBtn?.setAvailable(redoStack.isNotEmpty())
    }

    fun beginDragUndo() { dragStartState = captureState() }

    fun endDragUndo() {
        val before = dragStartState ?: return
        dragStartState = null
        if (before != captureState()) {
            undoStack.addLast(before)
            if (undoStack.size > 40) undoStack.removeFirst()
            redoStack.clear()
            updateUndoButtons()
        }
    }

    fun cancelDragUndo() { dragStartState = null }

    private fun applyState(st: UndoState) {
        flow = Flow.fromJson(JSONObject(st.json))
        invalidateUsageCache()
        tempSampleActive = st.sampleActive
        sampleRect = RectF(st.sl, st.st, st.sr, st.sb)
        closeAllPanels()
        layer?.selectedPointId = null
        layer?.selectedRelId = null
        layer?.selectedPathId = null
        deleteMode = false
        val pid = st.previewId?.takeIf { id -> flow.snapshots.any { it.id == id } }
        previewId = pid
        previewBaseJson = if (pid != null) st.previewBase else null
        previewUndoDepth = if (pid != null) st.previewDepth else 0
        loadPreviewBitmap(pid)
        if (pid != null && layerHidden) svc.setEyeVisible(true)
        refreshToolbar()
        layer?.invalidate()
        save()
    }

    private fun doUndo() {
        if (previewId != null && undoStack.size <= previewUndoDepth) return
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(captureState())
        applyState(prev)
        updateUndoButtons()
    }

    private fun doRedo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(captureState())
        applyState(next)
        updateUndoButtons()
    }

    // ---------------- 存档 ----------------

    private fun saveArchive() {
        save()
        if (store.editingFuncId != null) {
            svc.toastX("func「${flow.name}」已保存")
            return
        }
        val info = store.activeInfo()
        if (info != null) {
            store.saveToActive()
            return
        }
        val saves = try { store.listSaves().filter { it.key != FlowStore.AUTO_KEY } } catch (_: Throwable) { emptyList() }
        val choices = saves.map { s ->
            val label = "覆盖「${s.name}」 · ${s.components} 素材 · ${s.cards} 积木" to {
                if (store.overwriteArchive(s.key)) {
                    flow.name = s.name
                    save()
                    true
                } else {
                    svc.toastX("覆盖失败")
                    false
                }
            }
            label
        }
        showInputDialog(
            title = "保存为存档",
            message = null,
            fields = listOf(FieldSpec("存档名", "默认脚本", numeric = false)),
            columns = 1,
            choices = choices
        ) { vals ->
            val raw = vals[0].trim()
            when {
                raw.isEmpty() -> { svc.toastX("存档名不能为空"); false }
                raw.length > 40 -> { svc.toastX("存档名太长（最多 40 字）"); false }
                else -> {
                    val name = store.uniqueArchiveName(raw)
                    if (store.archiveCurrent(name)) {
                        flow.name = name
                        save()
                        true
                    } else {
                        svc.toastX("存档失败"); false
                    }
                }
            }
        }
    }

    // ---------------- 取点 ----------------

    /** 空闲态加绝对点；快照可视化态加该快照的橙色相对锚点 */
    private fun onAddPoint() {
        if (previewId != null) addRelPoint() else addPoint()
    }

    private fun addPoint() {
        val id = store.nextPointId(flow)
        pushUndo()
        val p = Point(id = id, name = store.uniquePointName(flow), x = 0.5f, y = 0.5f)
        flow.points.add(p)
        layer?.selectedPointId = null
        layer?.selectedRelId = null
        layer?.invalidate()
        save()
    }

    private fun addRelPoint() {
        val snap = previewSnapshot() ?: return
        pushUndo()
        val rp = RelPoint(
            id = store.nextRelId(snap),
            name = store.nextRelName(snap),
            dx = 0f,
            dy = 0f
        )
        snap.rels.add(rp)
        layer?.selectedPointId = null
        layer?.selectedRelId = null
        layer?.invalidate()
        save()
    }

    fun openRelEditor(snap: Snapshot, rp: RelPoint) {
        showInputDialog(
            title = "相对坐标点设置",
            message = null,
            fields = listOf(
                FieldSpec("名称", rp.name, numeric = false),
                FieldSpec("偏移 X（px，相对快照中心）", fmtNum(rp.dx), numeric = false),
                FieldSpec("偏移 Y（px）", fmtNum(rp.dy), numeric = false)
            ),
            columns = 1,
            leadingActions = listOf(
                ActionSpec("删除", 0xFFD92D20.toInt(), 0xFFFFE9E7.toInt()) { _ ->
                    closeInputDialog()
                    pushUndo()
                    snap.rels.removeAll { it.id == rp.id }
                    Flow.sanitizeReferences(flow)
                    layer?.selectedRelId = null
                    layer?.invalidate()
                    save()
                }
            )
        ) { vals ->
            val nm = vals[0].trim()
            val dx = vals[1].trim().toFloatOrNull()
            val dy = vals[2].trim().toFloatOrNull()
            when {
                nm.isEmpty() -> { svc.toastX("名称不能为空"); false }
                dx == null || dy == null -> { svc.toastX("偏移请输入数字（px，可负）"); false }
                else -> {
                    pushUndo()
                    rp.name = nm
                    rp.dx = dx
                    rp.dy = dy
                    layer?.invalidate()
                    save()
                    true
                }
            }
        }
    }

    fun openPointEditor(p: Point) {
        val (swi, shi) = svc.displaySize()
        val sw = swi.toFloat()
        val sh = shi.toFloat()
        showInputDialog(
            title = "坐标点设置",
            message = null,
            fields = listOf(
                FieldSpec("名称", p.name, numeric = false),
                FieldSpec("X（px）", Math.round(p.x * sw).toString(), numeric = true),
                FieldSpec("Y（px）", Math.round(p.y * sh).toString(), numeric = true)
            ),
            columns = 1,
            leadingActions = listOf(
                ActionSpec("删除", 0xFF991B1B.toInt(), 0xFFFEE2E2.toInt()) { _ ->
                    closeInputDialog()
                    pushUndo()
                    flow.points.removeAll { it.id == p.id }
                    Flow.sanitizeReferences(flow)
                    layer?.selectedPointId = null
                    layer?.invalidate()
                    save()
                }
            )
        ) { vals ->
            val nm = vals[0].trim()
            val x = vals[1].trim().toIntOrNull()
            val y = vals[2].trim().toIntOrNull()
            when {
                nm.isEmpty() -> { svc.toastX("名称不能为空"); false }
                x == null || y == null -> { svc.toastX("请输入整数"); false }
                x !in 0 until swi || y !in 0 until shi -> { svc.toastX("坐标超出屏幕：X 0..${swi - 1}，Y 0..${shi - 1}"); false }
                else -> {
                    pushUndo()
                    p.name = nm
                    p.x = (x.toFloat() / sw).coerceIn(0f, 1f)
                    p.y = (y.toFloat() / sh).coerceIn(0f, 1f)
                    layer?.invalidate()
                    save()
                    true
                }
            }
        }
    }

    // ---------------- 采样 / 拍摄 ----------------

    private fun doCapture() {
        if (!tempSampleActive) {
            svc.toastX("先点「采样」画取景框")
            return
        }
        if (capturing) return
        capturing = true
        setVisible(false)
        scope.launch {
            var okId: String? = null
            var baseline: String? = null
            var undoDepth = 0
            var bmp: Bitmap? = null
            try {
                delay(180)
                bmp = svc.capture(timeoutMs = 4000)
                if (bmp == null) {
                    svc.toastX("截图失败：${svc.captureFailReason()}")
                } else {
                    val fw = bmp.width
                    val fh = bmp.height
                    var left = Math.round(sampleRect.left * fw)
                    var top = Math.round(sampleRect.top * fh)
                    var right = Math.round(sampleRect.right * fw)
                    var bottom = Math.round(sampleRect.bottom * fh)
                    left = left.coerceIn(0, fw - 1)
                    top = top.coerceIn(0, fh - 1)
                    right = right.coerceIn(left + 1, fw)
                    bottom = bottom.coerceIn(top + 1, fh)
                    val w = right - left
                    val h = bottom - top
                    if (w < 16 || h < 16) {
                        svc.toastX("采样框太小（至少 16 px）")
                    } else {
                        val crop = Bitmap.createBitmap(bmp, left, top, w, h)
                        val file = store.newSnapshotFile()
                        store.saveSnapshot(crop, file)
                        crop.recycle()
                        val id = store.nextSnapshotId(flow)
                        val nx = left.toFloat() / fw
                        val ny = top.toFloat() / fh
                        val nw = w.toFloat() / fw
                        val nh = h.toFloat() / fh
                        val tpl = activeSampleTemplate
                        val snap = Snapshot(
                            id = id,
                            name = store.uniqueSnapshotName(flow),
                            file = file,
                            threshold = tpl?.threshold ?: AppPrefs.getDefaults(svc).snapThreshold,
                            roiBound = false,
                            rx = tpl?.rx ?: nx, ry = tpl?.ry ?: ny,
                            rw = tpl?.rw ?: nw, rh = tpl?.rh ?: nh,
                            tx = nx, ty = ny, tw = nw, th = nh,
                            rels = tpl?.rels?.mapIndexed { idx, rp ->
                                RelPoint(id = "r${idx + 1}", name = rp.name, dx = rp.dx, dy = rp.dy)
                            }?.toMutableList() ?: mutableListOf(),
                            tplId = tpl?.id ?: ""
                        )
                        baseline = snapshotJson()
                        pushUndo()
                        undoDepth = undoStack.size - 1
                        flow.snapshots.add(snap)
                        store.saveSnapshotToGlobal(snap, store.imgDir)
                        save()
                        okId = id
                    }
                }
            } catch (t: Throwable) {
                svc.toastX("拍快照失败: ${t.message}")
            } finally {
                try { bmp?.recycle() } catch (_: Throwable) {}
                capturing = false
                tempSampleActive = false
                activeSampleTemplate = null
                val doneId = okId
                val base = baseline
                if (doneId != null && base != null && showing) {
                    enterPreview(doneId, base, undoDepth)
                } else {
                    refreshToolbar()
                    layer?.invalidate()
                }
                setVisible(true)
            }
        }
    }

    /** 动拍：1s 实时连拍（已授权投影走 ~30fps 流式抓帧，未授权退化低帧率连拍），自动生成稳定掩码或关键帧组 */
    private fun doBurstCapture() {
        if (!tempSampleActive) {
            svc.toastX("先点「采样」画取景框")
            return
        }
        if (capturing) return
        val (dsw, dsh) = svc.displaySize()
        val estW = Math.round((sampleRect.right - sampleRect.left) * dsw)
        val estH = Math.round((sampleRect.bottom - sampleRect.top) * dsh)
        if (estW < 16 || estH < 16) {
            svc.toastX("采样框太小（至少 16 px）")
            return
        }
        capturing = true
        setVisible(false)
        scope.launch {
            var okId: String? = null
            var baseline: String? = null
            var undoDepth = 0
            var burstFrames: List<Bitmap> = emptyList()
            var analysis: DynamicSnapshotAnalyzer.AnalysisResult? = null
            try {
                delay(150)
                val burst = svc.captureBurst(sampleRect, durationMs = 1000L, maxFrames = 30)
                if (burst == null || burst.frames.isEmpty()) {
                    svc.toastX("动态连拍失败：${svc.captureFailReason()}")
                } else {
                    burstFrames = burst.frames
                    val res = kotlinx.coroutines.withContext(Dispatchers.Default) {
                        DynamicSnapshotAnalyzer.analyze(burstFrames)
                    }
                    analysis = res
                    if (res == null) {
                        svc.toastX("动态快照分析失败")
                    } else {
                        val file = store.newSnapshotFile()
                        store.saveSnapshot(res.template, file)
                        var maskFile = ""
                        val extraFiles = mutableListOf<String>()
                        if (res.dynMode == DynamicSnapshotAnalyzer.MODE_MASK && res.mask != null) {
                            maskFile = store.newSnapshotFile()
                            store.saveSnapshot(res.mask, maskFile)
                        } else if (res.dynMode == DynamicSnapshotAnalyzer.MODE_KEYFRAMES) {
                            for (alt in res.extras) {
                                val ef = store.newSnapshotFile()
                                store.saveSnapshot(alt, ef)
                                extraFiles.add(ef)
                            }
                        }
                        val cr = burst.cropRect
                        val fw = burst.screenWidth.toFloat().coerceAtLeast(1f)
                        val fh = burst.screenHeight.toFloat().coerceAtLeast(1f)
                        val nx = cr.left.toFloat() / fw
                        val ny = cr.top.toFloat() / fh
                        val nw = cr.width().toFloat() / fw
                        val nh = cr.height().toFloat() / fh
                        val id = store.nextSnapshotId(flow)
                        val tpl = activeSampleTemplate
                        val snap = Snapshot(
                            id = id,
                            name = store.uniqueSnapshotName(flow),
                            file = file,
                            threshold = tpl?.threshold ?: AppPrefs.getDefaults(svc).snapThreshold,
                            roiBound = false,
                            rx = tpl?.rx ?: nx, ry = tpl?.ry ?: ny,
                            rw = tpl?.rw ?: nw, rh = tpl?.rh ?: nh,
                            tx = nx, ty = ny, tw = nw, th = nh,
                            rels = tpl?.rels?.mapIndexed { idx, rp ->
                                RelPoint(id = "r${idx + 1}", name = rp.name, dx = rp.dx, dy = rp.dy)
                            }?.toMutableList() ?: mutableListOf(),
                            maskFile = maskFile,
                            extraFiles = extraFiles,
                            dynMode = res.dynMode,
                            dynFrames = res.totalFrames,
                            tplId = tpl?.id ?: ""
                        )
                        baseline = snapshotJson()
                        pushUndo()
                        undoDepth = undoStack.size - 1
                        flow.snapshots.add(snap)
                        store.saveSnapshotToGlobal(snap, store.imgDir)
                        save()
                        okId = id
                        val hint = if (burst.isRealtime) "" else " · 低帧率（主页「授权截图」可开 30fps）"
                        val summary = when (res.dynMode) {
                            DynamicSnapshotAnalyzer.MODE_MASK ->
                                "动态掩码快照：稳定 ${(res.staticRatio * 100f).toInt()}%（${res.totalFrames} 帧$hint）\n红色区为自动忽略的动态特效"
                            DynamicSnapshotAnalyzer.MODE_KEYFRAMES ->
                                "动态多帧快照：提取 ${extraFiles.size + 1} 个关键帧（${res.totalFrames} 帧$hint）"
                            else ->
                                "画面稳定，已存为标准快照（${res.totalFrames} 帧$hint）"
                        }
                        svc.toastX(summary)
                    }
                }
            } catch (t: Throwable) {
                svc.toastX("动拍失败: ${t.message}")
            } finally {
                burstFrames.forEach { try { it.recycle() } catch (_: Throwable) {} }
                analysis?.let { r ->
                    try { r.template.recycle() } catch (_: Throwable) {}
                    try { r.mask?.recycle() } catch (_: Throwable) {}
                    r.extras.forEach { try { it.recycle() } catch (_: Throwable) {} }
                }
                capturing = false
                tempSampleActive = false
                activeSampleTemplate = null
                val doneId = okId
                val base = baseline
                if (doneId != null && base != null && showing) {
                    enterPreview(doneId, base, undoDepth)
                } else {
                    refreshToolbar()
                    layer?.invalidate()
                }
                setVisible(true)
            }
        }
    }

    // ---------------- 快照列表 / 设置 ----------------

    private fun closeAllPanels() {
        closeInputDialog()
        removePicker()
        removeDetail()
        removeLib()
    }

    private fun removeView(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (_: Throwable) {}
    }

    private fun removeLib() { removeView(libPanel); libPanel = null }
    private fun removeDetail() { closeInputDialog(); removeView(detailPanel); detailPanel = null }
    private fun removePicker() {
        removeView(pickerPanel)
        pickerPanel = null
        pickerCallback = null
    }

    private fun panelLp(adjustResize: Boolean = false): WindowManager.LayoutParams {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (adjustResize) lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        return lp
    }

    private data class PopupPalette(
        val scrim: Int,
        val cardBg: Int,
        val cardStroke: Int,
        val divider: Int,
        val text: Int,
        val sub: Int,
        val muted: Int,
        val inputBg: Int,
        val inputStroke: Int,
        val closeBg: Int,
        val choiceBg: Int,
        val choiceFg: Int,
        val choiceStroke: Int,
        val btnBg: Int,
        val dangerBg: Int,
        val dangerFg: Int,
        val dangerStroke: Int
    )

    private fun popupPalette(): PopupPalette = if (AppPrefs.isDark(svc)) {
        PopupPalette(
            scrim = 0xCC04070C.toInt(),
            cardBg = 0xFF16202E.toInt(),
            cardStroke = 0xFF475569.toInt(),
            divider = 0xFF334155.toInt(),
            text = 0xFFF1F5F9.toInt(),
            sub = 0xFFCBD5E1.toInt(),
            muted = 0xFF94A3B8.toInt(),
            inputBg = 0xFF0F172A.toInt(),
            inputStroke = 0xFF475569.toInt(),
            closeBg = 0xFF1E293B.toInt(),
            choiceBg = 0xFF172554.toInt(),
            choiceFg = 0xFFBFDBFE.toInt(),
            choiceStroke = 0xFF60A5FA.toInt(),
            btnBg = 0xFF1E293B.toInt(),
            dangerBg = 0xFF450A0A.toInt(),
            dangerFg = 0xFFFCA5A5.toInt(),
            dangerStroke = 0xFFEF4444.toInt()
        )
    } else {
        PopupPalette(
            scrim = 0xB30B1118.toInt(),
            cardBg = Color.WHITE,
            cardStroke = 0xFF94A3B8.toInt(),
            divider = 0xFFCBD5E1.toInt(),
            text = 0xFF0F172A.toInt(),
            sub = 0xFF334155.toInt(),
            muted = 0xFF475569.toInt(),
            inputBg = 0xFFF8FAFC.toInt(),
            inputStroke = 0xFF94A3B8.toInt(),
            closeBg = 0xFFF1F5F9.toInt(),
            choiceBg = 0xFFDBEAFE.toInt(),
            choiceFg = 0xFF1E3A8A.toInt(),
            choiceStroke = 0xFF2563EB.toInt(),
            btnBg = Color.WHITE,
            dangerBg = 0xFFFEE2E2.toInt(),
            dangerFg = 0xFF991B1B.toInt(),
            dangerStroke = 0xFFDC2626.toInt()
        )
    }

    private fun openPointPicker(title: String, excludeSnap: String? = null, onPick: (String) -> Unit) {
        removePicker()
        val pal = popupPalette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()
        val opts = PointRefs.allPoints(flow).filter { opt ->
            val rel = PointRefs.parseRel(opt.ref)
            excludeSnap == null || rel == null || rel.first != excludeSnap
        }
        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(14f), px(36f), px(14f), px(20f))
            isClickable = true
            setOnClickListener { removePicker() }
        }
        val card = PopupCardLayout(svc, (shi * 0.72f).toInt()).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(10f))
        }
        head.addView(View(svc).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(2f).toFloat()
                setColor(0xFF2563EB.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(18f)).apply { marginEnd = px(8f) })
        head.addView(TextView(svc).apply {
            text = title
            textSize = 15.5f
            setTextColor(pal.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(svc).apply {
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(pal.sub)
            background = GradientDrawable().apply {
                cornerRadius = px(14f).toFloat()
                setColor(pal.closeBg)
                setStroke(px(1f).coerceAtLeast(1), pal.cardStroke)
            }
            minWidth = px(28f)
            minHeight = px(28f)
            setOnClickListener { removePicker() }
        })
        card.addView(head)
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
        if (opts.isEmpty()) {
            card.addView(TextView(svc).apply {
                text = "暂无可用坐标点（回编辑层用「+点」创建）"
                textSize = 13f
                setTextColor(pal.muted)
                setPadding(0, px(14f), 0, px(10f))
            })
        } else {
            val list = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, px(4f), 0, px(6f))
            }
            for (o in opts) {
                list.addView(TextView(svc).apply {
                    text = o.label
                    textSize = 13.5f
                    setTextColor(pal.choiceFg)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(px(12f), px(10f), px(12f), px(10f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(10f).toFloat()
                        setColor(pal.choiceBg)
                        setStroke(px(1.2f).coerceAtLeast(1), pal.choiceStroke)
                    }
                    setOnClickListener {
                        val cb = pickerCallback
                        removePicker()
                        cb?.invoke(o.ref)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(7f)
                })
            }
            val sc = BoundedScrollView(svc, (shi * 0.50f).toInt()).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = true
                addView(list)
            }
            card.scrollBody = sc
            card.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(2f)
            })
        }
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(10f), 0, 0)
        }
        foot.addView(TextView(svc).apply {
            text = "取消"
            textSize = 13f
            setTextColor(pal.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(px(18f), px(8f), px(18f), px(8f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(pal.btnBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.cardStroke)
            }
            setOnClickListener { removePicker() }
        })
        card.addView(foot)
        val cardW = min((swi * 0.85f).toInt(), px(390f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        try {
            wm.addView(root, panelLp())
            pickerPanel = root
            pickerCallback = onPick
        } catch (t: Throwable) {
            svc.toastX("打开选择框失败: ${t.message}")
        }
    }

    private fun openSnapshotList() {
        closeAllPanels()
        val pal = popupPalette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(14f), px(36f), px(14f), px(20f))
            isClickable = true
            setOnClickListener { removeLib() }
        }
        val card = PopupCardLayout(svc, (shi * 0.80f).toInt()).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(14f), px(12f), px(14f), px(10f))
            isClickable = true
            setOnClickListener { }
        }
        fun tv(s: String, size: Float, color: Int, bold: Boolean = false): TextView =
            TextView(svc).apply {
                text = s
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
        fun pill(label: String, fg: Int, bg: Int, border: Int, onTap: () -> Unit): TextView =
            tv(label, 11.5f, fg, true).apply {
                gravity = Gravity.CENTER
                setPadding(px(8f), px(6f), px(8f), px(6f))
                background = GradientDrawable().apply {
                    cornerRadius = px(8f).toFloat()
                    setColor(bg)
                    setStroke(px(1.1f).coerceAtLeast(1), border)
                }
                setOnClickListener { onTap() }
            }

        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(8f))
        }
        head.addView(View(svc).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(2f).toFloat()
                setColor(0xFFEA580C.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(18f)).apply { marginEnd = px(8f) })
        val envHint = if (store.editingFuncId != null) "（当前 func）" else "（当前脚本）"
        head.addView(tv("快照 $envHint", 15f, pal.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv("✕", 14f, pal.sub, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = px(14f).toFloat()
                setColor(pal.closeBg)
                setStroke(px(1f).coerceAtLeast(1), pal.cardStroke)
            }
            minWidth = px(28f)
            minHeight = px(28f)
            setOnClickListener { removeLib() }
        })
        card.addView(head)

        // 顶部快捷区：导入全局快照 / 快照模板 / 批量设置
        val topTools = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, px(8f))
        }
        topTools.addView(pill("从全局库导入", pal.choiceFg, pal.choiceBg, pal.choiceStroke) {
            removeLib()
            openGlobalSnapshotLibrary()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        topTools.addView(pill("模板 (${store.listSnapshotTemplates().size})", pal.text, pal.btnBg, pal.cardStroke) {
            removeLib()
            openSnapshotTemplatesManager()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(5f) })
        topTools.addView(pill(if (snapshotBatchMode) "退出批量" else "批量设置",
            if (snapshotBatchMode) Color.WHITE else pal.text,
            if (snapshotBatchMode) 0xFFEA580C.toInt() else pal.btnBg,
            if (snapshotBatchMode) 0xFFEA580C.toInt() else pal.cardStroke) {
            snapshotBatchMode = !snapshotBatchMode
            if (!snapshotBatchMode) snapshotBatchSelected.clear()
            removeLib()
            openSnapshotList()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(5f) })
        card.addView(topTools)
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))

        if (flow.snapshots.isEmpty()) {
            card.addView(tv("当前环境暂无快照（点「采样」新拍，或点上方「从全局库导入」）", 12.5f, pal.muted).apply {
                setPadding(0, px(16f), 0, px(16f))
            })
        } else {
            val list = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, px(2f), 0, px(4f))
            }
            for (s in flow.snapshots.toList()) {
                if (list.childCount > 0) {
                    list.addView(View(svc).apply { setBackgroundColor(pal.divider) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
                }
                val row = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(8f), 0, px(8f))
                }
                if (snapshotBatchMode) {
                    val checked = s.id in snapshotBatchSelected
                    row.addView(tv(if (checked) "☑" else "☐", 17f, if (checked) 0xFFEA580C.toInt() else pal.muted, true).apply {
                        gravity = Gravity.CENTER
                        minWidth = px(28f); minHeight = px(32f)
                        setOnClickListener {
                            if (checked) snapshotBatchSelected.remove(s.id) else snapshotBatchSelected.add(s.id)
                            removeLib(); openSnapshotList()
                        }
                    })
                }
                val thumb = ImageView(svc).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = px(8f).toFloat()
                        setColor(pal.inputBg)
                        setStroke(px(1f).coerceAtLeast(1), pal.inputStroke)
                    }
                    setPadding(px(2f), px(2f), px(2f), px(2f))
                    store.loadSnapshot(s.file)?.let { setImageBitmap(it) }
                }
                row.addView(thumb, LinearLayout.LayoutParams(px(52f), px(38f)))
                val infoCol = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                infoCol.addView(tv(s.name.takeIf { it.isNotBlank() } ?: s.id, 13.5f, pal.text, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                val meta = "阈值${fmtNum(s.threshold * 100f)}% · ${s.rels.size}瞄准点"
                infoCol.addView(tv(meta, 10.5f, pal.muted).apply { setPadding(0, px(2f), 0, 0) })
                if (s.dynMode.isNotBlank()) {
                    val badge = when (s.dynMode) {
                        DynamicSnapshotAnalyzer.MODE_MASK -> "动态·掩码（${s.dynFrames}帧）"
                        DynamicSnapshotAnalyzer.MODE_KEYFRAMES -> "动态·${s.extraFiles.size + 1}关键帧（${s.dynFrames}帧）"
                        else -> ""
                    }
                    if (badge.isNotEmpty()) {
                        infoCol.addView(tv(badge, 10f, 0xFFD97706.toInt(), true))
                    }
                }
                row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = px(8f)
                    marginEnd = px(6f)
                })
                if (!snapshotBatchMode) {
                    row.addView(pill("预览", pal.choiceFg, pal.choiceBg, pal.choiceStroke) {
                        startPreview(s.id)
                    })
                    row.addView(pill("编辑", pal.text, pal.btnBg, pal.cardStroke) {
                        removeLib()
                        openSnapshotDetail(s.id)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = px(4f)
                    })
                    row.addView(pill("删除", pal.dangerFg, pal.dangerBg, pal.dangerStroke) {
                        pushUndo()
                        flow.snapshots.removeAll { it.id == s.id }
                        Flow.sanitizeReferences(flow)
                        save()
                        layer?.invalidate()
                        removeLib()
                        openSnapshotList()
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = px(4f)
                    })
                } else {
                    row.setOnClickListener {
                        if (s.id in snapshotBatchSelected) snapshotBatchSelected.remove(s.id) else snapshotBatchSelected.add(s.id)
                        removeLib(); openSnapshotList()
                    }
                }
                list.addView(row)
            }
            val sc = BoundedScrollView(svc, (shi * 0.44f).toInt()).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = true
                addView(list)
            }
            card.scrollBody = sc
            card.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(2f)
            })
        }

        if (snapshotBatchMode && flow.snapshots.isNotEmpty()) {
            card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
            val batchBar = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(8f), 0, px(4f))
            }
            val allSelected = snapshotBatchSelected.size == flow.snapshots.size
            batchBar.addView(pill(if (allSelected) "全不选" else "全选", pal.text, pal.btnBg, pal.cardStroke) {
                if (allSelected) snapshotBatchSelected.clear() else snapshotBatchSelected.addAll(flow.snapshots.map { it.id })
                removeLib(); openSnapshotList()
            })
            batchBar.addView(pill("改阈值", pal.choiceFg, pal.choiceBg, pal.choiceStroke) {
                if (snapshotBatchSelected.isEmpty()) { svc.toastX("请先勾选快照"); return@pill }
                removeLib()
                showInputDialog("批量设置匹配阈值", "已选 ${snapshotBatchSelected.size} 张快照", listOf(FieldSpec("阈值 (0.50~1.00)", "0.85", true, decimal = true)), 1) { vals ->
                    val th = vals[0].trim().toFloatOrNull()
                    if (th == null || th < 0.5f || th > 1f) { svc.toastX("阈值应在 0.50~1.00 之间"); return@showInputDialog false }
                    pushUndo()
                    flow.snapshots.filter { it.id in snapshotBatchSelected }.forEach { it.threshold = th }
                    save()
                    svc.toastX("已批量更新 ${snapshotBatchSelected.size} 张快照阈值")
                    openSnapshotList()
                    true
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(5f) })
            batchBar.addView(pill("重置框", pal.text, pal.btnBg, pal.cardStroke) {
                if (snapshotBatchSelected.isEmpty()) { svc.toastX("请先勾选快照"); return@pill }
                pushUndo()
                flow.snapshots.filter { it.id in snapshotBatchSelected }.forEach {
                    it.roiBound = false; it.roiA = ""; it.roiB = ""
                    it.rx = it.tx; it.ry = it.ty; it.rw = it.tw; it.rh = it.th
                }
                save()
                svc.toastX("已将选中快照查找范围重置为采样框")
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(5f) })
            batchBar.addView(pill("存入全局", pal.text, pal.btnBg, pal.cardStroke) {
                if (snapshotBatchSelected.isEmpty()) { svc.toastX("请先勾选快照"); return@pill }
                var n = 0
                flow.snapshots.filter { it.id in snapshotBatchSelected }.forEach {
                    store.saveSnapshotToGlobal(it, store.imgDir)
                    n++
                }
                save()
                svc.toastX("已将 $n 张快照同步到全局库")
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(5f) })
            batchBar.addView(pill("批量删", pal.dangerFg, pal.dangerBg, pal.dangerStroke) {
                if (snapshotBatchSelected.isEmpty()) { svc.toastX("请先勾选快照"); return@pill }
                pushUndo()
                flow.snapshots.removeAll { it.id in snapshotBatchSelected }
                snapshotBatchSelected.clear()
                Flow.sanitizeReferences(flow)
                save(); layer?.invalidate()
                removeLib(); openSnapshotList()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(5f) })
            card.addView(batchBar)
        }

        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(8f), 0, 0)
        }
        foot.addView(tv("关闭", 13f, pal.text, true).apply {
            setPadding(px(20f), px(8f), px(20f), px(8f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(pal.btnBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.cardStroke)
            }
            setOnClickListener { removeLib() }
        })
        card.addView(foot)

        val cardW = min((swi * 0.88f).toInt(), px(420f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        try {
            wm.addView(root, panelLp())
            libPanel = root
        } catch (t: Throwable) {
            svc.toastX("打开快照列表失败: ${t.message}")
        }
    }

    private fun openGlobalSnapshotLibrary() {
        closeAllPanels()
        val pal = popupPalette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()
        val selectedIds = LinkedHashSet<String>()

        fun buildAndShow() {
            removeLib()
            val entries = store.listGlobalSnapshots()
            val root = FrameLayout(svc).apply {
                setBackgroundColor(pal.scrim)
                setPadding(px(14f), px(36f), px(14f), px(20f))
                isClickable = true
                setOnClickListener { removeLib() }
            }
            val card = PopupCardLayout(svc, (shi * 0.80f).toInt()).apply {
                background = GradientDrawable().apply {
                    cornerRadius = px(18f).toFloat(); setColor(pal.cardBg)
                    setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
                }
                setPadding(px(14f), px(12f), px(14f), px(10f))
                isClickable = true; setOnClickListener { }
            }
            fun tv(s: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(svc).apply {
                text = s; textSize = size; setTextColor(color)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
            fun pill(label: String, fg: Int, bg: Int, border: Int, onTap: () -> Unit): TextView =
                tv(label, 11.5f, fg, true).apply {
                    setPadding(px(9f), px(6f), px(9f), px(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(8f).toFloat(); setColor(bg)
                        setStroke(px(1.1f).coerceAtLeast(1), border)
                    }
                    setOnClickListener { onTap() }
                }
            val head = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, px(8f))
            }
            head.addView(tv("跨脚本全局快照库（需显式导入）", 14.5f, pal.text, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(pill("返回", pal.text, pal.btnBg, pal.cardStroke) {
                removeLib(); openSnapshotList()
            })
            card.addView(head)
            card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))

            if (entries.isEmpty()) {
                card.addView(tv("全局快照库为空（在任意脚本拍摄或同步的快照都会保存完整裁剪框与瞄准点到此库）", 12.5f, pal.muted).apply {
                    setPadding(0, px(16f), 0, px(16f))
                })
            } else {
                val list = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4f), 0, px(4f)) }
                for (e in entries) {
                    val s = e.snap
                    val checked = e.id in selectedIds
                    val row = LinearLayout(svc).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8f), 0, px(8f))
                    }
                    row.addView(tv(if (checked) "☑" else "☐", 17f, if (checked) pal.choiceFg else pal.muted, true).apply {
                        gravity = Gravity.CENTER; minWidth = px(28f); minHeight = px(32f)
                        setOnClickListener {
                            if (checked) selectedIds.remove(e.id) else selectedIds.add(e.id)
                            buildAndShow()
                        }
                    })
                    val thumb = ImageView(svc).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        background = GradientDrawable().apply {
                            cornerRadius = px(8f).toFloat(); setColor(pal.inputBg)
                            setStroke(px(1f).coerceAtLeast(1), pal.inputStroke)
                        }
                        setPadding(px(2f), px(2f), px(2f), px(2f))
                        store.loadGlobalSnapshotBitmap(s.file)?.let { setImageBitmap(it) }
                    }
                    row.addView(thumb, LinearLayout.LayoutParams(px(50f), px(36f)))
                    val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                    val importedAlready = flow.snapshots.any { it.globalId == e.id }
                    val title = (s.name.ifBlank { e.id }) + if (importedAlready) "（已导入）" else ""
                    col.addView(tv(title, 13f, pal.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    col.addView(tv("${s.rels.size}瞄准点 · 阈值${fmtNum(s.threshold * 100f)}%", 10.5f, pal.muted))
                    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = px(8f); marginEnd = px(6f)
                    })
                    row.addView(pill("导入", pal.choiceFg, pal.choiceBg, pal.choiceStroke) {
                        pushUndo()
                        val imp = store.importGlobalSnapshotIntoFlow(e.id, flow, store.imgDir)
                        if (imp != null) {
                            save(); layer?.invalidate()
                            svc.toastX("已导入「${imp.name}」（含裁剪框与 ${imp.rels.size} 个瞄准点）")
                        }
                        buildAndShow()
                    })
                    list.addView(row)
                }
                val sc = BoundedScrollView(svc, (shi * 0.45f).toInt()).apply { addView(list) }
                card.scrollBody = sc; card.addView(sc)
            }

            if (entries.isNotEmpty()) {
                card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
                val bar = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8f), 0, 0)
                }
                bar.addView(pill("批量导入(${selectedIds.size})", Color.WHITE, 0xFF2563EB.toInt(), 0xFF1E40AF.toInt()) {
                    if (selectedIds.isEmpty()) { svc.toastX("请先勾选要导入的全局快照"); return@pill }
                    pushUndo()
                    var n = 0
                    for (gid in selectedIds) if (store.importGlobalSnapshotIntoFlow(gid, flow, store.imgDir) != null) n++
                    save(); layer?.invalidate()
                    svc.toastX("已导入 $n 份快照到当前环境")
                    buildAndShow()
                })
                bar.addView(pill("批量改阈值", pal.text, pal.btnBg, pal.cardStroke) {
                    if (selectedIds.isEmpty()) { svc.toastX("请先勾选全局快照"); return@pill }
                    removeLib()
                    showInputDialog("批量改全局快照阈值", "已选 ${selectedIds.size} 份", listOf(FieldSpec("阈值 (0.50~1.00)", "0.85", true, decimal = true)), 1) { vals ->
                        val th = vals[0].trim().toFloatOrNull()
                        if (th == null || th < 0.5f || th > 1f) { svc.toastX("阈值应在 0.50~1.00 之间"); return@showInputDialog false }
                        val cnt = store.batchUpdateGlobalThresholds(selectedIds, th)
                        svc.toastX("已更新全局库 $cnt 份快照阈值")
                        openGlobalSnapshotLibrary()
                        true
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(6f) })
                bar.addView(pill("批量删库", pal.dangerFg, pal.dangerBg, pal.dangerStroke) {
                    if (selectedIds.isEmpty()) { svc.toastX("请先勾选全局快照"); return@pill }
                    var n = 0
                    for (gid in selectedIds.toList()) if (store.deleteGlobalSnapshot(gid)) n++
                    selectedIds.clear()
                    svc.toastX("已从全局库删除 $n 份快照")
                    buildAndShow()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(6f) })
                card.addView(bar)
            }
            val cardW = min((swi * 0.88f).toInt(), px(420f))
            root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            try {
                wm.addView(root, panelLp())
                libPanel = root
            } catch (_: Throwable) {}
        }
        buildAndShow()
    }

    private fun openSnapshotTemplatesManager() {
        closeAllPanels()
        val pal = popupPalette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()

        fun buildAndShow() {
            removeLib()
            val tpls = store.listSnapshotTemplates()
            val root = FrameLayout(svc).apply {
                setBackgroundColor(pal.scrim); setPadding(px(14f), px(36f), px(14f), px(20f))
                isClickable = true; setOnClickListener { removeLib() }
            }
            val card = PopupCardLayout(svc, (shi * 0.78f).toInt()).apply {
                background = GradientDrawable().apply {
                    cornerRadius = px(18f).toFloat(); setColor(pal.cardBg)
                    setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
                }
                setPadding(px(14f), px(12f), px(14f), px(10f))
                isClickable = true; setOnClickListener { }
            }
            fun tv(s: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(svc).apply {
                text = s; textSize = size; setTextColor(color)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
            fun pill(label: String, fg: Int, bg: Int, border: Int, onTap: () -> Unit): TextView =
                tv(label, 11.5f, fg, true).apply {
                    setPadding(px(9f), px(6f), px(9f), px(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(8f).toFloat(); setColor(bg)
                        setStroke(px(1.1f).coerceAtLeast(1), border)
                    }
                    setOnClickListener { onTap() }
                }
            val head = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, px(8f))
            }
            head.addView(tv("快照模板管理", 15f, pal.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(pill("返回", pal.text, pal.btnBg, pal.cardStroke) { removeLib(); openSnapshotList() })
            card.addView(head)
            card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
            if (tpls.isEmpty()) {
                card.addView(tv("暂无快照模板（在任意「快照编辑」详情中点「存为模板」即可生成固定取景框+查找区间+瞄准点模板）", 12.5f, pal.muted).apply {
                    setPadding(0, px(16f), 0, px(16f))
                })
            } else {
                val list = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4f), 0, px(4f)) }
                for (tpl in tpls) {
                    val row = LinearLayout(svc).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8f), 0, px(8f))
                    }
                    val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(tv(tpl.name, 13.5f, pal.text, true))
                    col.addView(tv("${tpl.rels.size}瞄准点 · 阈值${fmtNum(tpl.threshold * 100f)}%", 11f, pal.muted))
                    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(pill("去采样", Color.WHITE, 0xFF7C3AED.toInt(), 0xFF5B21B6.toInt()) {
                        removeLib()
                        startSampling(tpl)
                    })
                    row.addView(pill("删除", pal.dangerFg, pal.dangerBg, pal.dangerStroke) {
                        store.deleteSnapshotTemplate(tpl.id)
                        buildAndShow()
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(5f) })
                    list.addView(row)
                }
                val sc = BoundedScrollView(svc, (shi * 0.45f).toInt()).apply { addView(list) }
                card.scrollBody = sc; card.addView(sc)
            }
            val cardW = min((swi * 0.88f).toInt(), px(420f))
            root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            try {
                wm.addView(root, panelLp())
                libPanel = root
            } catch (_: Throwable) {}
        }
        buildAndShow()
    }

    private fun openRecordedPathList() {
        closeAllPanels()
        val pal = popupPalette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(14f), px(36f), px(14f), px(20f))
            isClickable = true
            setOnClickListener { removeLib() }
        }
        val card = PopupCardLayout(svc, (shi * 0.76f).toInt()).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        fun tv(s: String, size: Float, color: Int, bold: Boolean = false): TextView =
            TextView(svc).apply {
                text = s
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(10f))
        }
        head.addView(View(svc).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(2f).toFloat()
                setColor(0xFF059669.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(18f)).apply { marginEnd = px(8f) })
        head.addView(tv("录轨管理", 16f, pal.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv("✕", 14f, pal.sub, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = px(14f).toFloat()
                setColor(pal.closeBg)
                setStroke(px(1f).coerceAtLeast(1), pal.cardStroke)
            }
            minWidth = px(28f)
            minHeight = px(28f)
            setOnClickListener { removeLib() }
        })
        card.addView(head)
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))

        if (flow.recordedPaths.isEmpty()) {
            card.addView(tv("暂无录制轨迹（点工具条「录轨」后在屏幕滑动即可录制）", 13f, pal.muted).apply {
                setPadding(0, px(14f), 0, px(14f))
            })
        } else {
            val list = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, px(2f), 0, px(4f))
            }
            for (rp in flow.recordedPaths.toList()) {
                if (list.childCount > 0) {
                    list.addView(View(svc).apply { setBackgroundColor(pal.divider) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
                }
                val row = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(10f), 0, px(10f))
                }
                val info = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                info.addView(tv(rp.name.ifBlank { rp.id }, 13.5f, pal.text, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                info.addView(tv("${rp.samples.size} 点 · ${rp.totalDurationMs()}ms", 11.5f, pal.muted).apply {
                    setPadding(0, px(2f), 0, 0)
                })
                row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = px(6f)
                })
                fun pill(label: String, fg: Int, bg: Int, border: Int, onTap: () -> Unit): TextView =
                    tv(label, 11.5f, fg, true).apply {
                        setPadding(px(9f), px(6f), px(9f), px(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = px(8f).toFloat()
                            setColor(bg)
                            setStroke(px(1.2f).coerceAtLeast(1), border)
                        }
                        setOnClickListener { onTap() }
                    }
                val isPrev = previewPathId == rp.id
                row.addView(pill(if (isPrev) "收起" else "预览", pal.choiceFg, pal.choiceBg, pal.choiceStroke) {
                    previewPathId = if (isPrev) null else rp.id
                    if (!isPrev && layerHidden) svc.setEyeVisible(true)
                    layer?.invalidate()
                    removeLib()
                })
                row.addView(pill("改名", pal.text, pal.btnBg, pal.cardStroke) {
                    removeLib()
                    showInputDialog(
                        title = "重命名轨迹",
                        message = null,
                        fields = listOf(FieldSpec("轨迹名称", rp.name, false)),
                        columns = 1
                    ) { vals ->
                        val nm = vals[0].trim()
                        if (nm.isEmpty()) { svc.toastX("名称不能为空"); return@showInputDialog false }
                        pushUndo()
                        rp.name = nm
                        save()
                        layer?.invalidate()
                        true
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = px(5f)
                })
                row.addView(pill("删除", pal.dangerFg, pal.dangerBg, pal.dangerStroke) {
                    deleteRecordedPath(rp)
                    removeLib()
                    openRecordedPathList()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = px(5f)
                })
                list.addView(row)
            }
            val sc = BoundedScrollView(svc, (shi * 0.52f).toInt()).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = true
                addView(list)
            }
            card.scrollBody = sc
            card.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(2f)
            })
        }
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(10f), 0, 0)
        }
        if (previewPathId != null) {
            foot.addView(tv("清除预览", 13f, pal.muted, true).apply {
                setPadding(px(14f), px(8f), px(14f), px(8f))
                setOnClickListener {
                    previewPathId = null
                    layer?.invalidate()
                    removeLib()
                }
            })
            foot.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        }
        foot.addView(tv("关闭", 13f, pal.text, true).apply {
            setPadding(px(20f), px(8f), px(20f), px(8f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(pal.btnBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.cardStroke)
            }
            setOnClickListener { removeLib() }
        })
        card.addView(foot)

        val cardW = min((swi * 0.86f).toInt(), px(410f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        try {
            wm.addView(root, panelLp())
            libPanel = root
        } catch (t: Throwable) {
            svc.toastX("打开录轨列表失败: ${t.message}")
        }
    }

    private fun openSnapshotDetail(snapId: String) {
        val orig = flow.snapshots.firstOrNull { it.id == snapId } ?: return
        val pal = popupPalette()
        closeInputDialog()
        removePicker(); removeDetail(); removeLib()
        val work = orig.copy()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()
        val sw = swi.toFloat()
        val sh = shi.toFloat()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(14f), px(36f), px(14f), px(20f))
            isClickable = true
        }
        val card = PopupCardLayout(svc, (shi * 0.78f).toInt()).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        val body = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(2f), 0, px(10f))
        }
        val scroll = BoundedScrollView(svc, (shi * 0.58f).toInt()).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.scrollBody = scroll
        val cardW = min((swi * 0.87f).toInt(), px(420f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        fun tv(s: String, size: Float, color: Int, bold: Boolean = false): TextView =
            TextView(svc).apply {
                text = s
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
        fun makeEdit(value: String, decimal: Boolean): EditText = EditText(svc).apply {
            setText(value)
            textSize = 14f
            setSingleLine(true)
            setTextColor(pal.text)
            inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(pal.inputBg)
                setStroke(px(1.1f).coerceAtLeast(1), pal.inputStroke)
            }
            setPadding(px(9f), px(8f), px(9f), px(8f))
        }
        fun row4(labels: List<String>, values: List<String>): List<EditText> {
            val row = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
            val eds = ArrayList<EditText>(4)
            for (k in labels.indices) {
                val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv(labels[k], 10.5f, pal.muted).apply { setPadding(px(2f), 0, 0, px(2f)) })
                val et = makeEdit(values[k], false)
                col.addView(et)
                eds.add(et)
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (k > 0) marginStart = px(6f)
                })
            }
            body.addView(row)
            return eds
        }

        // 标题行（固定在卡片顶部，不随表单滚走）
        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(10f))
        }
        head.addView(View(svc).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(2f).toFloat()
                setColor(0xFFEA580C.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(18f)).apply { marginEnd = px(8f) })
        head.addView(tv("快照设置", 16f, pal.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv("✕", 13.5f, pal.sub, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = px(14f).toFloat()
                setColor(pal.closeBg)
                setStroke(px(1f).coerceAtLeast(1), pal.cardStroke)
            }
            minWidth = px(28f)
            minHeight = px(28f)
            setOnClickListener { removeDetail() }
        })
        card.addView(head)
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))

        body.addView(tv("名称", 11.5f, pal.sub, true).apply { setPadding(0, px(10f), 0, px(3f)) })
        val nameEt = EditText(svc).apply {
            setText(work.name)
            textSize = 14f
            setSingleLine(true)
            setTextColor(pal.text)
            inputType = InputType.TYPE_CLASS_TEXT
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(pal.inputBg)
                setStroke(px(1.1f).coerceAtLeast(1), pal.inputStroke)
            }
            setPadding(px(10f), px(8f), px(10f), px(8f))
        }
        body.addView(nameEt)

        body.addView(tv("阈值（0.50 ~ 1.00）", 11.5f, pal.sub, true).apply { setPadding(0, px(8f), 0, px(3f)) })
        val thrEt = makeEdit(String.format(Locale.US, "%.2f", work.threshold), true)
        body.addView(thrEt)

        body.addView(tv("查找范围", 12.5f, pal.sub, true).apply { setPadding(0, px(12f), 0, px(2f)) })
        val swRoi = Switch(svc).apply {
            text = "绑定两点（关闭 = 定死在拍快照时的框）"
            textSize = 12.5f
            setTextColor(pal.text)
            isChecked = work.roiBound
            setPadding(0, px(4f), 0, px(2f))
        }
        body.addView(swRoi)

        val fixX = Math.round(work.rx * sw).coerceIn(0, (swi - 1).coerceAtLeast(0))
        val fixY = Math.round(work.ry * sh).coerceIn(0, (shi - 1).coerceAtLeast(0))
        val fixW = Math.round(work.rw * sw).coerceAtMost((swi - fixX).coerceAtLeast(0))
        val fixH = Math.round(work.rh * sh).coerceAtMost((shi - fixY).coerceAtLeast(0))
        val fixVals = listOf(fixX, fixY, fixW, fixH).map { it.toString() }
        val eFix = row4(listOf("X", "Y", "宽", "高"), fixVals)

        fun bindText(isA: Boolean): String =
            "点 ${if (isA) "A" else "B"}：" + PointRefs.displayName(flow, if (isA) work.roiA else work.roiB)
        fun selectRow(t: String): TextView = tv(t, 13f, pal.choiceFg, true).apply {
            setPadding(px(11f), px(9f), px(11f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(pal.choiceBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.choiceStroke)
            }
        }
        val btnA = selectRow(bindText(true))
        val btnB = selectRow(bindText(false))
        btnA.setOnClickListener {
            openPointPicker("选择查找范围 · 点 A", excludeSnap = snapId) { ref ->
                work.roiA = ref
                btnA.text = bindText(true)
            }
        }
        btnB.setOnClickListener {
            openPointPicker("选择查找范围 · 点 B", excludeSnap = snapId) { ref ->
                work.roiB = ref
                btnB.text = bindText(false)
            }
        }
        body.addView(btnA, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(6f)
        })
        body.addView(btnB, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(6f)
        })

        body.addView(tv("相对坐标点（偏移 = 相对快照中心的 px）", 12.5f, pal.sub, true).apply {
            setPadding(0, px(12f), 0, px(2f))
        })
        val relList = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        body.addView(relList)

        var rebuildRels: () -> Unit = {}

        fun openRelDialog(editing: RelPoint?) {
            val defName = editing?.name ?: store.nextRelName(orig)
            showInputDialog(
                title = if (editing == null) "添加相对坐标点" else "编辑相对坐标点",
                message = null,
                fields = listOf(
                    FieldSpec("名称", defName, numeric = false),
                    FieldSpec("偏移 X（px，可负，可小数）", fmtNum(editing?.dx ?: 0f), numeric = false),
                    FieldSpec("偏移 Y（px）", fmtNum(editing?.dy ?: 0f), numeric = false)
                ),
                columns = 1
            ) { vals ->
                val nm = vals[0].trim()
                val dx = vals[1].trim().toFloatOrNull()
                val dy = vals[2].trim().toFloatOrNull()
                when {
                    nm.isEmpty() -> { svc.toastX("名称不能为空"); false }
                    dx == null || dy == null -> { svc.toastX("偏移请输入数字（px，可负）"); false }
                    else -> {
                        pushUndo()
                        if (editing == null) {
                            orig.rels.add(RelPoint(id = store.nextRelId(orig), name = nm, dx = dx, dy = dy))
                        } else {
                            editing.name = nm; editing.dx = dx; editing.dy = dy
                        }
                        rebuildRels()
                        layer?.invalidate()
                        save()
                        true
                    }
                }
            }
        }

        rebuildRels = lbl@{
            relList.removeAllViews()
            if (orig.rels.isEmpty()) {
                relList.addView(tv("暂无相对坐标点", 12f, pal.muted).apply { setPadding(0, px(6f), 0, px(6f)) })
                return@lbl
            }
            for (rp in orig.rels.toList()) {
                val row = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(7f), 0, px(7f))
                }
                val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv(rp.name.takeIf { it.isNotBlank() } ?: rp.id, 13f, pal.text, true))
                col.addView(tv("偏移 (${fmtNum(rp.dx)}, ${fmtNum(rp.dy)}) px", 11.5f, pal.muted).apply {
                    setPadding(0, px(2f), 0, 0)
                })
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                fun pillBtn(label: String, fg: Int, bg: Int, strokeCol: Int, onTap: () -> Unit): TextView =
                    tv(label, 12f, fg, true).apply {
                        setPadding(px(10f), px(6f), px(10f), px(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = px(8f).toFloat()
                            setColor(bg)
                            setStroke(px(1.1f).coerceAtLeast(1), strokeCol)
                        }
                        setOnClickListener { onTap() }
                    }
                row.addView(pillBtn("编辑", pal.text, pal.btnBg, pal.cardStroke) { openRelDialog(rp) })
                row.addView(pillBtn("删除", pal.dangerFg, pal.dangerBg, pal.dangerStroke) {
                    pushUndo()
                    orig.rels.remove(rp)
                    Flow.sanitizeReferences(flow)
                    rebuildRels()
                    layer?.invalidate()
                    save()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = px(6f)
                })
                relList.addView(row)
            }
        }
        rebuildRels()
        body.addView(tv("＋ 添加相对坐标点", 12.5f, pal.choiceFg, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(9f), 0, px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(pal.choiceBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.choiceStroke)
            }
            setOnClickListener { openRelDialog(null) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(6f)
        })

        // 存为模板 / 更新到全局快照库
        val tplGlobalRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10f), 0, 0)
        }
        tplGlobalRow.addView(tv("存为快照模板", 12f, 0xFF7C3AED.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(8f), 0, px(8f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(if (AppPrefs.isDark(svc)) 0xFF2E1065.toInt() else 0xFFF3E8FF.toInt())
                setStroke(px(1.1f).coerceAtLeast(1), 0xFF8B5CF6.toInt())
            }
            setOnClickListener {
                val snapNow = flow.snapshots.firstOrNull { it.id == snapId } ?: orig
                val tpl = store.createTemplateFromSnapshot(nameEt.text.toString().ifBlank { snapNow.name }, snapNow)
                svc.toastX("已存为快照模板「${tpl.name}」")
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tplGlobalRow.addView(tv("同步到全局库", 12f, pal.choiceFg, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(8f), 0, px(8f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(pal.choiceBg)
                setStroke(px(1.1f).coerceAtLeast(1), pal.choiceStroke)
            }
            setOnClickListener {
                val snapNow = flow.snapshots.firstOrNull { it.id == snapId } ?: orig
                store.saveSnapshotToGlobal(snapNow, store.imgDir)
                save()
                svc.toastX("已更新到跨脚本全局快照库")
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(6f) })
        body.addView(tplGlobalRow)

        fun syncEnabled() {
            val bound = swRoi.isChecked
            for (e in eFix) { e.isEnabled = !bound; e.alpha = if (bound) 0.35f else 1f }
            btnA.isEnabled = bound; btnA.alpha = if (bound) 1f else 0.35f
            btnB.isEnabled = bound; btnB.alpha = if (bound) 1f else 0.35f
        }
        swRoi.setOnCheckedChangeListener { _, _ -> syncEnabled() }
        syncEnabled()

        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))

        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(10f), 0, 0)
        }
        foot.addView(tv("关闭", 13.5f, pal.text, true).apply {
            setPadding(px(16f), px(9f), px(16f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(pal.btnBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.cardStroke)
            }
            setOnClickListener { removeDetail() }
        })
        foot.addView(tv("保存", 13.5f, Color.WHITE, true).apply {
            setPadding(px(20f), px(9f), px(20f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(0xFF2563EB.toInt())
                setStroke(px(1.2f).coerceAtLeast(1), 0xFF1E3A8A.toInt())
            }
            setOnClickListener {
                val nm = nameEt.text.toString().trim()
                val th = thrEt.text.toString().trim().toFloatOrNull()
                val bound = swRoi.isChecked
                if (nm.isEmpty()) { svc.toastX("名称不能为空"); return@setOnClickListener }
                if (nm.length > 40) { svc.toastX("名称太长（最多 40 字）"); return@setOnClickListener }
                if (th == null || th < 0.5f || th > 1f) { svc.toastX("阈值要在 0.50~1.00 之间"); return@setOnClickListener }
                var fixedX = 0; var fixedY = 0; var fixedW = 0; var fixedH = 0
                if (!bound) {
                    val v = eFix.map { it.text.toString().trim().toIntOrNull() }
                    if (v.any { it == null }) { svc.toastX("查找范围请输入整数 px"); return@setOnClickListener }
                    fixedX = v[0]!!; fixedY = v[1]!!; fixedW = v[2]!!; fixedH = v[3]!!
                    if (fixedW < 16 || fixedH < 16) { svc.toastX("查找范围宽高至少 16 px"); return@setOnClickListener }
                    if (fixedX < 0 || fixedY < 0 || fixedX + fixedW > swi || fixedY + fixedH > shi) {
                        svc.toastX("查找范围超出屏幕"); return@setOnClickListener
                    }
                } else {
                    if (work.roiA.isEmpty() || work.roiB.isEmpty()) {
                        svc.toastX("查找范围绑定两点：点 A / 点 B 都要选择"); return@setOnClickListener
                    }
                    if (!PointRefs.exists(flow, work.roiA) || !PointRefs.exists(flow, work.roiB)) {
                        svc.toastX("查找范围绑定的坐标点不存在"); return@setOnClickListener
                    }
                    if (Flow.wouldCreateRoiCycle(flow, snapId, work.roiA, work.roiB)) {
                        svc.toastX("查找范围不能循环依赖快照"); return@setOnClickListener
                    }
                }
                pushUndo()
                val target = flow.snapshots.firstOrNull { it.id == snapId }
                if (target != null) {
                    target.name = nm
                    target.threshold = th
                    target.roiBound = bound
                    target.roiA = work.roiA
                    target.roiB = work.roiB
                    if (!bound) {
                        target.rx = fixedX.toFloat() / sw
                        target.ry = fixedY.toFloat() / sh
                        target.rw = fixedW.toFloat() / sw
                        target.rh = fixedH.toFloat() / sh
                    }
                    Flow.sanitizeReferences(flow)
                    save()
                }
                removeDetail()
                layer?.invalidate()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(6f)
        })
        card.addView(foot)

        try {
            wm.addView(root, panelLp(adjustResize = true))
            detailPanel = root
        } catch (t: Throwable) {
            svc.toastX("打开快照设置失败: ${t.message}")
        }
    }

    // ---------------- 通用输入弹窗（与旧版一致） ----------------

    private data class FieldSpec(val label: String, val value: String, val numeric: Boolean, val decimal: Boolean = false)
    private data class ActionSpec(val label: String, val fg: Int, val bg: Int, val onTap: (List<String>) -> Unit)

    private fun closeInputDialog() {
        val v = inputPanel
        if (v != null) {
            try {
                val imm = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(v.windowToken, 0)
            } catch (_: Throwable) {}
            try { wm.removeView(v) } catch (_: Throwable) {}
        }
        try { inputCleanup?.invoke() } catch (_: Throwable) {}
        inputPanel = null
        inputCleanup = null
    }

    private fun showInputDialog(
        title: String,
        message: String?,
        fields: List<FieldSpec>,
        columns: Int = 2,
        choices: List<Pair<String, () -> Boolean>> = emptyList(),
        leadingActions: List<ActionSpec> = emptyList(),
        previewFile: String? = null,
        onSave: (List<String>) -> Boolean
    ) {
        closeInputDialog()
        val pal = popupPalette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(14f), px(36f), px(14f), px(20f))
            isClickable = true
            setOnClickListener { closeInputDialog() }
        }
        val card = PopupCardLayout(svc, (shi * 0.78f).toInt()).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.3f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        val body = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(2f), 0, px(12f))
        }
        val dialogScroll = BoundedScrollView(svc, (shi * 0.56f).toInt()).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.scrollBody = dialogScroll
        val cardW = min((swi * 0.86f).toInt(), px(400f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(10f))
        }
        head.addView(View(svc).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(2f).toFloat()
                setColor(0xFF2563EB.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(18f)).apply { marginEnd = px(8f) })
        head.addView(TextView(svc).apply {
            text = title
            textSize = 16f
            setTextColor(pal.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(svc).apply {
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(pal.sub)
            background = GradientDrawable().apply {
                cornerRadius = px(14f).toFloat()
                setColor(pal.closeBg)
                setStroke(px(1f).coerceAtLeast(1), pal.cardStroke)
            }
            minWidth = px(28f)
            minHeight = px(28f)
            setOnClickListener { closeInputDialog() }
        })
        card.addView(head)
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))
        if (!message.isNullOrBlank()) {
            body.addView(TextView(svc).apply {
                text = message
                textSize = 12f
                setTextColor(pal.muted)
                setLineSpacing(px(3f).toFloat(), 1f)
                setPadding(0, px(8f), 0, px(4f))
            })
        }
        if (!previewFile.isNullOrBlank()) {
            val bmp = store.loadSnapshot(previewFile)
            if (bmp != null) {
                body.addView(ImageView(svc).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bmp)
                    background = GradientDrawable().apply {
                        cornerRadius = px(10f).toFloat()
                        setColor(pal.inputBg)
                        setStroke(px(1f).coerceAtLeast(1), pal.inputStroke)
                    }
                    setPadding(px(4f), px(4f), px(4f), px(4f))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(148f)).apply {
                    topMargin = px(10f)
                })
            }
        }

        val edits = ArrayList<EditText>()
        var i = 0
        while (i < fields.size) {
            val row = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(10f), 0, 0)
            }
            for (col in 0 until columns) {
                if (i >= fields.size) break
                val f = fields[i]
                val colBox = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                colBox.addView(TextView(svc).apply {
                    text = f.label
                    textSize = 12f
                    setTextColor(pal.sub)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    includeFontPadding = false
                    setPadding(px(2f), 0, 0, px(4f))
                })
                val et = EditText(svc).apply {
                    setText(f.value)
                    textSize = 14f
                    setTextColor(pal.text)
                    setSingleLine(true)
                    inputType = when {
                        f.decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        f.numeric -> InputType.TYPE_CLASS_NUMBER
                        else -> InputType.TYPE_CLASS_TEXT
                    }
                    background = GradientDrawable().apply {
                        cornerRadius = px(10f).toFloat()
                        setColor(pal.inputBg)
                        setStroke(px(1.2f).coerceAtLeast(1), pal.inputStroke)
                    }
                    setPadding(px(12f), px(10f), px(12f), px(10f))
                    setSelection(text.length)
                }
                edits.add(et)
                colBox.addView(et)
                row.addView(colBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (col > 0) marginStart = px(10f)
                })
                i++
            }
            body.addView(row)
        }

        if (choices.isNotEmpty()) {
            body.addView(TextView(svc).apply {
                text = "或覆盖已有存档"
                textSize = 12f
                setTextColor(pal.muted)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
                setPadding(px(2f), px(12f), 0, px(4f))
            })
            for ((label, action) in choices) {
                body.addView(TextView(svc).apply {
                    text = label
                    textSize = 13f
                    setTextColor(pal.choiceFg)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(px(12f), px(10f), px(12f), px(10f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(10f).toFloat()
                        setColor(pal.choiceBg)
                        setStroke(px(1.2f).coerceAtLeast(1), pal.choiceStroke)
                    }
                    setOnClickListener {
                        if (action()) closeInputDialog()
                    }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(6f)
                })
            }
        }

        card.addView(dialogScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)))

        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(10f), 0, 0)
        }
        val isDark = AppPrefs.isDark(svc)
        for ((ai, act) in leadingActions.withIndex()) {
            val isDelete = act.label.contains("删除")
            val actFg = when {
                isDelete -> pal.dangerFg
                isDark -> 0xFF6EE7B7.toInt()
                else -> act.fg
            }
            val actBg = when {
                isDelete -> pal.dangerBg
                isDark -> 0xFF064E3B.toInt()
                else -> act.bg
            }
            val actStroke = when {
                isDelete -> pal.dangerStroke
                isDark -> 0xFF10B981.toInt()
                else -> 0xFF6EE7B7.toInt()
            }
            foot.addView(TextView(svc).apply {
                text = act.label
                textSize = 13f
                setTextColor(actFg)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(px(14f), px(9f), px(14f), px(9f))
                background = GradientDrawable().apply {
                    cornerRadius = px(10f).toFloat()
                    setColor(actBg)
                    setStroke(px(1.2f).coerceAtLeast(1), actStroke)
                }
                setOnClickListener {
                    val vals = edits.map { it.text.toString() }
                    act.onTap(vals)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (ai > 0) marginStart = px(6f)
            })
        }
        if (leadingActions.isNotEmpty()) {
            foot.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        }
        foot.addView(TextView(svc).apply {
            text = "取消"
            textSize = 13f
            setTextColor(pal.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(16f), px(9f), px(16f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(pal.btnBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.cardStroke)
            }
            setOnClickListener { closeInputDialog() }
        })
        foot.addView(TextView(svc).apply {
            text = "保存"
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(18f), px(9f), px(18f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(0xFF2563EB.toInt())
                setStroke(px(1.2f).coerceAtLeast(1), 0xFF1E3A8A.toInt())
            }
            setOnClickListener {
                val vals = edits.map { it.text.toString() }
                if (onSave(vals)) closeInputDialog()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(8f)
        })
        card.addView(foot)

        val lp = panelLp(adjustResize = true)
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
        try {
            wm.addView(root, lp)
            inputPanel = root
            val first = edits.firstOrNull() ?: return
            first.requestFocus()
            inputCleanup = { first.clearFocus() }
            root.postDelayed({
                try {
                    val imm = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(first, InputMethodManager.SHOW_IMPLICIT)
                } catch (_: Throwable) {}
            }, 180)
        } catch (t: Throwable) {
            svc.toastX("弹窗失败: ${t.message}")
        }
    }

    private fun fmtNum(v: Float): String =
        if (Math.abs(v - Math.round(v)) < 0.005f) Math.round(v).toString() else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
}

/** 坐标点/快照/轨迹标记绘制（编辑层与只读布局预览共用）：支持「轻量清爽」总览态与「豪华高亮」可操作/选中态 */
class MarkerArt(private val dp: Float) {
    // 普通点击（+点）：透明内底 + 深夹浅（深蓝夹亮蓝，与绿色拖动轨迹区分）
    private val COL_POINT_DARK = 0xF51E3A8A.toInt()
    private val COL_POINT_LIGHT = 0xFA60A5FA.toInt()
    private val COL_POINT_TEXT = 0xFFDBEAFE.toInt()

    // 快照瞄准点：透明内底 + 深夹浅（暗橙夹橙色）
    private val COL_ANCHOR_DARK = 0xF57C2D12.toInt()
    private val COL_ANCHOR_LIGHT = 0xFAFB923C.toInt()
    private val COL_ANCHOR_TEXT = 0xFFFFEDD5.toInt()

    private val COL_SELECT = 0xFF38BDF8.toInt()
    private val POINT_NUM_REGEX = Regex("^点(\\d{1,3})$")

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = COL_POINT_DARK
        strokeCap = Paint.Cap.ROUND
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        color = COL_POINT_DARK
    }
    private val textFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE60F172A.toInt()
    }
    private val pillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
        color = 0x80FFFFFF.toInt()
    }
    private val pillRect = RectF()

    private val snapLightHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x260B1118
        strokeWidth = 1.15f * dp
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f)
    }
    private val snapLightStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x72FFFFFF
        strokeWidth = 0.65f * dp
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f)
    }
    private val snapRichFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x1CF97316
    }
    private val snapRichHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xDD0B1118.toInt()
        strokeWidth = 2.8f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val snapRichStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFDBA74.toInt()
        strokeWidth = 1.6f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }

    private val edgePath = Path()
    private val dragEdgeHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x28064E3B
        strokeWidth = 1.4f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dragEdgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x6B10B981
        strokeWidth = 0.75f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f)
    }

    private val curvePath = Path()
    private val curveSelGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x6638BDF8
        strokeWidth = 9.2f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val curveLightHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x28064E3B
        strokeWidth = 1.5f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val curveLightStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x6E10B981
        strokeWidth = 0.8f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val curveRichHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC064E3B.toInt()
        strokeWidth = 6.4f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val curveRichStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xF210B981.toInt()
        strokeWidth = 3.2f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val linkHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val linkStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    /** 保持一致的标准标记尺寸（轻量总览通过超细边框与高透明度退让，而非缩成小点） */
    private fun markerRadius(sel: Boolean, @Suppress("UNUSED_PARAMETER") rich: Boolean): Float =
        if (sel) 13.0f * dp else 12.0f * dp

    /** 把「点1」→「1」或 1~2 字短名提取出来直接画进圆圈中间；长名称返回 null 走外部标签 */
    fun compactCenterLabel(name: String): String? {
        val clean = name.trim()
        val m = POINT_NUM_REGEX.matchEntire(clean)
        if (m != null) return m.groupValues[1]
        return if (clean.length in 1..2) clean else null
    }

    private fun drawOutlinedCenterText(
        c: Canvas,
        s: String,
        cx: Float,
        cy: Float,
        sizeSp: Float,
        outlineDp: Float,
        fillColor: Int,
        outlineColor: Int
    ) {
        val sz = sizeSp * dp
        textStroke.textSize = sz
        textStroke.strokeWidth = outlineDp * dp
        textStroke.color = outlineColor
        textFill.textSize = sz
        textFill.color = fillColor
        val fm = textFill.fontMetrics
        val by = cy - (fm.ascent + fm.descent) / 2f
        c.drawText(s, cx, by, textStroke)
        c.drawText(s, cx, by, textFill)
    }

    private fun drawContrastRing(
        c: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        darkColor: Int,
        lightColor: Int,
        rich: Boolean
    ) {
        halo.color = darkColor
        halo.strokeWidth = (if (rich) 4.8f else 1.4f) * dp
        c.drawCircle(cx, cy, r, halo)
        stroke.color = lightColor
        stroke.strokeWidth = (if (rich) 2.3f else 0.75f) * dp
        c.drawCircle(cx, cy, r, stroke)
    }

    fun drawLabel(
        c: Canvas,
        s: String,
        cx: Float,
        cy: Float,
        sizeSp: Float,
        borderColor: Int = 0x80FFFFFF.toInt(),
        bgColor: Int = 0xE60F172A.toInt(),
        borderWidthDp: Float = 1f,
        textColor: Int = Color.WHITE
    ) {
        val sz = sizeSp * dp
        textFill.textSize = sz
        textFill.color = textColor
        val fm = textFill.fontMetrics
        val tw = textFill.measureText(s)
        val padH = if (sizeSp < 9.5f) 5.5f * dp else 7f * dp
        val padV = if (sizeSp < 9.5f) 2.0f * dp else 3f * dp
        val halfH = (fm.descent - fm.ascent) / 2f + padV
        pillRect.set(cx - tw / 2f - padH, cy - halfH, cx + tw / 2f + padH, cy + halfH)
        pillBg.color = bgColor
        c.drawRoundRect(pillRect, halfH, halfH, pillBg)
        pillBorder.color = borderColor
        pillBorder.strokeWidth = borderWidthDp * dp
        c.drawRoundRect(pillRect, halfH, halfH, pillBorder)
        val by = cy - (fm.ascent + fm.descent) / 2f
        c.drawText(s, cx, by, textFill)
    }

    /** 普通「+点」标记：rich=false 标准尺寸但超细低透明度蓝环；rich=true 豪华外光晕加厚对比环 */
    private fun drawOrdinaryPoint(
        c: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        centerText: String?,
        sel: Boolean,
        rich: Boolean
    ) {
        if (sel) {
            stroke.color = COL_SELECT
            stroke.strokeWidth = 2.2f * dp
            c.drawCircle(cx, cy, r + 3.6f * dp, stroke)
        } else if (rich) {
            stroke.color = 0x553B82F6
            stroke.strokeWidth = 3.2f * dp
            c.drawCircle(cx, cy, r + 2.8f * dp, stroke)
        }
        val darkCol = if (rich) COL_POINT_DARK else 0x3D1E3A8A
        val lightCol = if (rich) COL_POINT_LIGHT else 0x7A60A5FA
        drawContrastRing(c, cx, cy, r, darkCol, lightCol, rich)
        if (centerText != null) {
            val sz = if (centerText.length == 1) 11f else 9f
            drawOutlinedCenterText(
                c, centerText, cx, cy, sz,
                if (rich) 3.0f else 1.25f,
                if (rich) COL_POINT_TEXT else 0xA8E0F2FE.toInt(),
                darkCol
            )
        } else {
            fill.color = darkCol
            c.drawCircle(cx, cy, 3.0f * dp, fill)
            fill.color = lightCol
            c.drawCircle(cx, cy, 1.8f * dp, fill)
        }
    }

    fun drawPoint(c: Canvas, p: Point, sel: Boolean, rich: Boolean, w: Float, h: Float) {
        val cx = p.x * w
        val cy = p.y * h
        val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
        val centerTxt = compactCenterLabel(nm)
        val r = markerRadius(sel, rich)
        drawOrdinaryPoint(c, cx, cy, r, centerTxt, sel, rich)
        if (centerTxt == null) {
            val ly = (cy + r + 14f * dp).coerceAtMost(h - 10f * dp)
            drawLabel(
                c, nm, cx, ly,
                10.2f,
                if (rich) 0xDD60A5FA.toInt() else 0x4860A5FA,
                if (rich) 0xE60F172A.toInt() else 0x520F172A,
                if (rich) 1.0f else 0.6f,
                if (rich) Color.WHITE else 0xB8FFFFFF.toInt()
            )
        }
    }

    fun drawLinkLine(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, rich: Boolean) {
        linkHalo.color = if (rich) 0xCC0B1118.toInt() else 0x260B1118
        linkHalo.strokeWidth = (if (rich) 3.0f else 1.15f) * dp
        c.drawLine(x1, y1, x2, y2, linkHalo)
        linkStroke.color = if (rich) 0xFFFACC15.toInt() else 0x6EFACC15
        linkStroke.strokeWidth = (if (rich) 1.5f else 0.65f) * dp
        c.drawLine(x1, y1, x2, y2, linkStroke)
    }

    /** 快照相对瞄准点：rich=false 标准尺寸超细高透准星；rich=true 豪华准星 */
    fun drawAnchorMarker(
        c: Canvas,
        cx: Float,
        cy: Float,
        name: String,
        sel: Boolean,
        h: Float,
        rich: Boolean = true
    ) {
        val centerTxt = compactCenterLabel(name)
        val r = markerRadius(sel, rich)
        val tickInset = when {
            centerTxt == null -> 4.8f
            centerTxt.length >= 2 -> 1.4f
            else -> 3.4f
        }
        val tickIn = r - tickInset * dp
        val tickOut = r + 1.6f * dp

        if (sel) {
            stroke.color = COL_SELECT
            stroke.strokeWidth = 2.2f * dp
            c.drawCircle(cx, cy, r + 3.6f * dp, stroke)
        } else if (rich) {
            stroke.color = 0x55FB923C
            stroke.strokeWidth = 3.2f * dp
            c.drawCircle(cx, cy, r + 2.8f * dp, stroke)
        }
        val darkCol = if (rich) COL_ANCHOR_DARK else 0x3D7C2D12
        val lightCol = if (rich) COL_ANCHOR_LIGHT else 0x7AFB923C
        drawContrastRing(c, cx, cy, r, darkCol, lightCol, rich)

        halo.color = darkCol
        halo.strokeWidth = (if (rich) 3.2f else 1.35f) * dp
        c.drawLine(cx - tickOut, cy, cx - tickIn, cy, halo)
        c.drawLine(cx + tickIn, cy, cx + tickOut, cy, halo)
        c.drawLine(cx, cy - tickOut, cx, cy - tickIn, halo)
        c.drawLine(cx, cy + tickIn, cx, cy + tickOut, halo)
        stroke.color = lightCol
        stroke.strokeWidth = (if (rich) 1.4f else 0.7f) * dp
        c.drawLine(cx - tickOut, cy, cx - tickIn, cy, stroke)
        c.drawLine(cx + tickIn, cy, cx + tickOut, cy, stroke)
        c.drawLine(cx, cy - tickOut, cx, cy - tickIn, stroke)
        c.drawLine(cx, cy + tickIn, cx, cy + tickOut, stroke)

        if (centerTxt != null) {
            val sz = if (centerTxt.length == 1) 10.5f else 8.8f
            drawOutlinedCenterText(
                c, centerTxt, cx, cy, sz,
                if (rich) 3.0f else 1.25f,
                if (rich) COL_ANCHOR_TEXT else 0xA8FFEDD5.toInt(),
                darkCol
            )
        } else {
            fill.color = darkCol
            c.drawCircle(cx, cy, 3.0f * dp, fill)
            fill.color = lightCol
            c.drawCircle(cx, cy, 1.8f * dp, fill)
            val ly = (cy + r + 14f * dp).coerceAtMost(h - 10f * dp)
            drawLabel(
                c, name, cx, ly,
                10.2f,
                if (rich) 0xCCFB923C.toInt() else 0x48FB923C,
                if (rich) 0xE60F172A.toInt() else 0x520F172A,
                if (rich) 1.0f else 0.6f,
                if (rich) Color.WHITE else 0xB8FFFFFF.toInt()
            )
        }
    }

    /** 绘制快照非预览态边框：rich=false 超细虚线高透标签；rich=true 豪华半透明填充+橙色四角折角 */
    fun drawSnapshotFrame(c: Canvas, s: Snapshot, w: Float, h: Float, rich: Boolean) {
        val l = s.tx * w
        val t = s.ty * h
        val r = l + s.tw * w
        val b = t + s.th * h
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        if (rich) {
            c.drawRect(l, t, r, b, snapRichFill)
            c.drawRect(l, t, r, b, snapRichHalo)
            c.drawRect(l, t, r, b, snapRichStroke)
            drawCornerBrackets(c, l, t, r, b, 11f * dp, 0xFFFB923C.toInt())
            val arm = 5.5f * dp
            halo.color = 0xEE0B1118.toInt()
            halo.strokeWidth = 3.2f * dp
            c.drawLine(cx - arm, cy, cx + arm, cy, halo)
            c.drawLine(cx, cy - arm, cx, cy + arm, halo)
            stroke.color = 0xFFFDBA74.toInt()
            stroke.strokeWidth = 1.6f * dp
            c.drawLine(cx - arm, cy, cx + arm, cy, stroke)
            c.drawLine(cx, cy - arm, cx, cy + arm, stroke)
        } else {
            c.drawRect(l, t, r, b, snapLightHalo)
            c.drawRect(l, t, r, b, snapLightStroke)
            val arm = 5.5f * dp
            halo.color = 0x260B1118
            halo.strokeWidth = 1.15f * dp
            c.drawLine(cx - arm, cy, cx + arm, cy, halo)
            c.drawLine(cx, cy - arm, cx, cy + arm, halo)
            stroke.color = 0x72FFFFFF
            stroke.strokeWidth = 0.65f * dp
            c.drawLine(cx - arm, cy, cx + arm, cy, stroke)
            c.drawLine(cx, cy - arm, cx, cy + arm, stroke)
        }
        val nm = s.name.takeIf { it.isNotBlank() } ?: s.id
        drawLabel(
            c, nm,
            cx.coerceIn(40f * dp, (w - 40f * dp).coerceAtLeast(40f * dp)),
            (t - 12f * dp).coerceAtLeast(14f * dp),
            10.0f,
            if (rich) 0xEEFB923C.toInt() else 0x45FFFFFF,
            if (rich) 0xE60F172A.toInt() else 0x520F172A,
            if (rich) 1.0f else 0.6f,
            if (rich) Color.WHITE else 0xB8FFFFFF.toInt()
        )
    }

    /** 绘制普通多点拖动箭头连线（轻量总览用） */
    fun drawDragEdge(c: Canvas, ptsPx: List<Pair<Float, Float>>, rich: Boolean = false) {
        if (ptsPx.size < 2) return
        edgePath.rewind()
        edgePath.moveTo(ptsPx[0].first, ptsPx[0].second)
        for (i in 1 until ptsPx.size) edgePath.lineTo(ptsPx[i].first, ptsPx[i].second)
        dragEdgeHalo.color = if (rich) 0x99064E3B.toInt() else 0x28064E3B
        dragEdgeHalo.strokeWidth = (if (rich) 4.6f else 1.4f) * dp
        dragEdgeStroke.color = if (rich) 0xEE10B981.toInt() else 0x6B10B981
        dragEdgeStroke.strokeWidth = (if (rich) 2.2f else 0.75f) * dp
        c.drawPath(edgePath, dragEdgeHalo)
        c.drawPath(edgePath, dragEdgeStroke)
        val prev = ptsPx[ptsPx.size - 2]
        val end = ptsPx.last()
        val dx = end.first - prev.first
        val dy = end.second - prev.second
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len > 4f * dp) {
            val ang = kotlin.math.atan2(dy.toDouble(), dx.toDouble())
            val headLen = 8.0f * dp
            val spread = 0.48
            val p1x = end.first - (headLen * kotlin.math.cos(ang - spread)).toFloat()
            val p1y = end.second - (headLen * kotlin.math.sin(ang - spread)).toFloat()
            val p2x = end.first - (headLen * kotlin.math.cos(ang + spread)).toFloat()
            val p2y = end.second - (headLen * kotlin.math.sin(ang + spread)).toFloat()
            edgePath.rewind()
            edgePath.moveTo(p1x, p1y)
            edgePath.lineTo(end.first, end.second)
            edgePath.lineTo(p2x, p2y)
            c.drawPath(edgePath, dragEdgeHalo)
            stroke.color = if (rich) 0xEE34D399.toInt() else 0x7534D399
            stroke.strokeWidth = (if (rich) 2.2f else 0.75f) * dp
            c.drawPath(edgePath, stroke)
        }
    }

    /** 绘制录制轨迹曲线：rich=false 超细高透绿线与正常大小高透起终点；rich=true 豪华可操作粗线与手柄 */
    fun drawCurvePath(
        c: Canvas,
        rp: RecordedPath,
        w: Float,
        h: Float,
        sel: Boolean,
        rich: Boolean
    ) {
        if (rp.samples.size < 2) return
        curvePath.rewind()
        val s0 = rp.samples[0]
        curvePath.moveTo(s0.x * w, s0.y * h)
        for (i in 1 until rp.samples.size) {
            val s = rp.samples[i]
            curvePath.lineTo(s.x * w, s.y * h)
        }
        if (sel) {
            c.drawPath(curvePath, curveSelGlow)
        }
        if (rich) {
            c.drawPath(curvePath, curveRichHalo)
            c.drawPath(curvePath, curveRichStroke)
        } else {
            c.drawPath(curvePath, curveLightHalo)
            c.drawPath(curvePath, curveLightStroke)
        }
        val end = rp.samples.last()
        val sx = s0.x * w; val sy = s0.y * h
        val ex = end.x * w; val ey = end.y * h
        if (sel) {
            stroke.color = COL_SELECT
            stroke.strokeWidth = 2.0f * dp
            c.drawCircle(sx, sy, 9.5f * dp, stroke)
            c.drawCircle(ex, ey, 12.2f * dp, stroke)
        }
        fill.color = if (rich) 0xDD0B1118.toInt() else 0x360B1118
        c.drawCircle(sx, sy, 6.8f * dp, fill)
        fill.color = if (rich) 0xFF34D399.toInt() else 0x6E34D399
        c.drawCircle(sx, sy, 5.2f * dp, fill)

        fill.color = if (rich) 0xDD0B1118.toInt() else 0x360B1118
        c.drawCircle(ex, ey, 9.5f * dp, fill)
        fill.color = if (rich) 0xFF059669.toInt() else 0x6E059669
        c.drawCircle(ex, ey, 7.2f * dp, fill)

        val label = if (rp.id.isBlank()) "待保存 · ${rp.totalDurationMs()}ms" else "${rp.name} · ${rp.totalDurationMs()}ms"
        drawLabel(
            c, label,
            sx.coerceIn(56f * dp, (w - 56f * dp).coerceAtLeast(56f * dp)),
            (sy - 18f * dp).coerceAtLeast(22f * dp),
            10.2f,
            if (sel) COL_SELECT else if (rich) 0xEE10B981.toInt() else 0x4810B981,
            if (rich) 0xE60F172A.toInt() else 0x520F172A,
            if (rich) 1.0f else 0.6f,
            if (rich) Color.WHITE else 0xB8FFFFFF.toInt()
        )
    }

    /** 绘制干脆利落的四角 L 型取景折角（无笨重大圆球） */
    fun drawCornerBrackets(c: Canvas, l: Float, t: Float, r: Float, b: Float, armLen: Float, color: Int) {
        val len = armLen.coerceAtMost(min(r - l, b - t) / 2.2f).coerceAtLeast(5f * dp)
        fun pass(p: Paint) {
            c.drawLine(l, t, l + len, t, p); c.drawLine(l, t, l, t + len, p)
            c.drawLine(r - len, t, r, t, p); c.drawLine(r, t, r, t + len, p)
            c.drawLine(l, b - len, l, b, p); c.drawLine(l, b, l + len, b, p)
            c.drawLine(r - len, b, r, b, p); c.drawLine(r, b - len, r, b, p)
        }
        halo.color = 0xEE0B1118.toInt()
        halo.strokeWidth = 5.6f * dp
        pass(halo)
        stroke.color = color
        stroke.strokeWidth = 3.2f * dp
        pass(stroke)
    }

    fun drawAll(c: Canvas, flow: Flow, selectedPointId: String?, w: Float, h: Float, rich: Boolean = true) {
        if (w <= 0f || h <= 0f) return
        for (p in flow.points) {
            val sel = p.id == selectedPointId
            drawPoint(c, p, sel, rich || sel, w, h)
        }
    }
}

/**
 * 只读布局预览层（初始态总览） + 运行时可视化：
 *  - 初始态仅以轻量清爽样式绘出流程图中实际用到的快照、坐标点、相对瞄准点、拖动连线与录轨曲线（含引用的 func 子流程）
 *  - 未被任何流程卡片引用的组件不显示，保证总览视图清晰克制
 *  - 运行时无操作不常显底图，仅展示 0.16s 瞬时交互与识别反馈；眼睛睁着时标记区域通过 maskedRects() 剔除
 */
class LayoutPreviewView(
    private val svc: ClickFlowService,
    private val flow: Flow,
    funcLoader: (String) -> Flow? = { svc.loadFuncFlow(it) }
) : View(svc) {
    private val dp = resources.displayMetrics.density
    private val art = MarkerArt(resources.displayMetrics.density)
    private val usage: CardRules.FlowUsage = CardRules.collectFlowUsage(flow, funcLoader)
    private val loc = IntArray(2)
    private val lock = Any()
    private val taps = ArrayList<TapFlash>()
    private val drags = ArrayList<DragAnim>()
    private val locates = ArrayList<LocateFlash>()
    private data class TapFlash(val x: Float, val y: Float, val isRel: Boolean, val at: Long)
    private data class DragAnim(
        val points: List<Pair<Float, Float>>,
        val segDurs: List<Long>,
        val totalDur: Long,
        val startAt: Long
    )
    private data class LocateFlash(
        val found: Boolean,
        val l: Float,
        val t: Float,
        val r: Float,
        val b: Float,
        val roiL: Float,
        val roiT: Float,
        val roiR: Float,
        val roiB: Float,
        val at: Long,
        val frameSeq: Int
    )

    private val FLASH_MS = 160L
    private val dragPath = Path()

    // 普通点击：亮起的半透明蓝点
    private val tapBlueFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x773B82F6
    }
    private val tapBlueStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE60A5FA.toInt()
        strokeWidth = 2.4f * dp
    }
    // 相对瞄准点：亮起的半透明黄点
    private val tapYellowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x77FACC15
    }
    private val tapYellowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFDE047.toInt()
        strokeWidth = 2.4f * dp
    }
    private val tapHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xBB0B1118.toInt()
        strokeWidth = 4.4f * dp
    }
    private val tapDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    // 拖动过程：半透明绿线 + 移动的半透明绿点
    private val dragTrailHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x88064E3B.toInt()
        strokeWidth = 5f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dragTrailLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x8810B981.toInt()
        strokeWidth = 2.6f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dragDotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x9910B981.toInt()
    }
    private val dragDotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE6EE7B7.toInt()
        strokeWidth = 2.2f * dp
    }
    // 检测范围提示框（淡蓝虚线）
    private val roiSearchBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xBB38BDF8.toInt()
        strokeWidth = 1.6f * dp
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f)
    }
    private val foundHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeWidth = 4f * dp
        pathEffect = DashPathEffect(floatArrayOf(7f * dp, 4f * dp), 0f)
    }
    private val foundBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF22C55E.toInt()
        strokeWidth = 2.2f * dp
        pathEffect = DashPathEffect(floatArrayOf(7f * dp, 4f * dp), 0f)
    }
    private val missBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCCEF4444.toInt()
        strokeWidth = 1.8f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val xHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE0B1118.toInt()
        strokeWidth = 5.4f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val xStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFEF4444.toInt()
        strokeWidth = 2.8f * dp
        strokeCap = Paint.Cap.ROUND
    }

    internal fun previewUsage(): CardRules.FlowUsage = usage

    private fun resolveRefPx(src: Flow, ref: String, w: Float, h: Float): Pair<Float, Float>? {
        PointRefs.parseAbs(ref)?.let { id ->
            val p = src.points.firstOrNull { it.id == id } ?: return null
            return p.x * w to p.y * h
        }
        val rel = PointRefs.parseRel(ref) ?: return null
        val owner = src.snapshots.firstOrNull { it.id == rel.first } ?: return null
        val rp = owner.rel(rel.second) ?: return null
        return ((owner.tx + owner.tw / 2f) * w + rp.dx) to ((owner.ty + owner.th / 2f) * h + rp.dy)
    }

    private fun drawOverviewScope(canvas: Canvas, src: Flow, u: CardRules.FlowUsage, w: Float, h: Float) {
        for (s in src.snapshots) {
            if (s.id !in u.snapIds) continue
            art.drawSnapshotFrame(canvas, s, w, h, rich = false)
        }
        for (edge in u.dragEdges) {
            val pts = edge.ptRefs.mapNotNull { resolveRefPx(src, it, w, h) }
            if (pts.size >= 2) art.drawDragEdge(canvas, pts, rich = false)
        }
        for (rp in src.recordedPaths) {
            if (rp.id in u.recPathIds) {
                art.drawCurvePath(canvas, rp, w, h, sel = false, rich = false)
            }
        }
        for (p in src.points) {
            if (p.id in u.absPointIds) {
                art.drawPoint(canvas, p, sel = false, rich = false, w = w, h = h)
            }
        }
        for (s in src.snapshots) {
            if (s.id !in u.snapIds) continue
            val cx = (s.tx + s.tw / 2f) * w; val cy = (s.ty + s.th / 2f) * h
            for (rp in s.rels) {
                if ((s.id to rp.id) !in u.relKeys) continue
                val x = cx + rp.dx; val y = cy + rp.dy
                art.drawLinkLine(canvas, x, y, cx, cy, rich = false)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                art.drawAnchorMarker(canvas, x, y, nm, sel = false, h = h, rich = false)
            }
        }
    }

    fun flashTap(x: Float, y: Float, isRel: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        synchronized(lock) { taps.add(TapFlash(x, y, isRel, now)) }
        invalidate()
        postDelayed({ invalidate() }, FLASH_MS + 20L)
    }

    fun flashDrag(points: List<Pair<Float, Float>>, segDurs: List<Long>) {
        if (points.size < 2) return
        val safeDurs = if (segDurs.size >= points.size - 1) {
            segDurs.take(points.size - 1).map { it.coerceAtLeast(1L) }
        } else {
            List(points.size - 1) { 150L }
        }
        val total = safeDurs.sum().coerceAtLeast(1L)
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            drags.removeAll { now - it.startAt >= it.totalDur + FLASH_MS }
            drags.add(DragAnim(points.toList(), safeDurs, total, now))
        }
        invalidate()
    }

    fun flashLocate(found: Boolean, left: Int, top: Int, w: Int, h: Int, roi: Rect, frameSeq: Int) {
        val now = SystemClock.uptimeMillis()
        val f = if (found) {
            LocateFlash(
                true,
                left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat(),
                roi.left.toFloat(), roi.top.toFloat(), roi.right.toFloat(), roi.bottom.toFloat(),
                now, frameSeq
            )
        } else {
            val cx = roi.exactCenterX(); val cy = roi.exactCenterY()
            LocateFlash(
                false,
                cx, cy, cx, cy,
                roi.left.toFloat(), roi.top.toFloat(), roi.right.toFloat(), roi.bottom.toFloat(),
                now, frameSeq
            )
        }
        synchronized(lock) {
            locates.removeAll { it.frameSeq != frameSeq || now - it.at >= FLASH_MS }
            for (i in locates.indices) locates[i] = locates[i].copy(at = now)
            locates.add(f)
        }
        invalidate()
        postDelayed({ invalidate() }, FLASH_MS + 20L)
    }

    private fun interpolateDragPoint(d: DragAnim, elapsed: Long): Pair<Float, Float> {
        if (elapsed <= 0L) return d.points.first()
        var acc = 0L
        for (i in d.segDurs.indices) {
            val seg = d.segDurs[i]
            if (elapsed <= acc + seg) {
                val frac = ((elapsed - acc).toFloat() / seg.toFloat()).coerceIn(0f, 1f)
                val a = d.points[i]
                val b = d.points[i + 1]
                return (a.first + (b.first - a.first) * frac) to (a.second + (b.second - a.second) * frac)
            }
            acc += seg
        }
        return d.points.last()
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        val (sw, sh) = svc.displaySize()
        val w = sw.toFloat(); val h = sh.toFloat()
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        // 仅在非运行态（初始静态总览）绘制流程中实际涉及到的组件；运行时无操作保持屏幕干净
        if (!svc.isRunningFlow()) {
            for (ov in usage.funcOverlays) {
                drawOverviewScope(canvas, ov.flow, ov.usage, w, h)
            }
            drawOverviewScope(canvas, flow, usage, w, h)
        }
        val now = SystemClock.uptimeMillis()
        val tapList: List<TapFlash>
        val dragList: List<DragAnim>
        val locList: List<LocateFlash>
        var needNextFrame = false
        synchronized(lock) {
            taps.removeAll { now - it.at >= FLASH_MS }
            drags.removeAll { now - it.startAt >= it.totalDur + FLASH_MS }
            locates.removeAll { now - it.at >= FLASH_MS }
            tapList = taps.toList()
            dragList = drags.toList()
            locList = locates.toList()
            if (dragList.isNotEmpty()) needNextFrame = true
        }
        for (e in locList) {
            if (e.roiR > e.roiL && e.roiB > e.roiT) {
                canvas.drawRect(e.roiL, e.roiT, e.roiR, e.roiB, if (e.found) roiSearchBox else missBox)
            }
            if (e.found) {
                canvas.drawRect(e.l, e.t, e.r, e.b, foundHalo)
                canvas.drawRect(e.l, e.t, e.r, e.b, foundBox)
            } else {
                val arm = 11f * dp
                canvas.drawLine(e.l - arm, e.t - arm, e.l + arm, e.t + arm, xHalo)
                canvas.drawLine(e.l - arm, e.t + arm, e.l + arm, e.t - arm, xHalo)
                canvas.drawLine(e.l - arm, e.t - arm, e.l + arm, e.t + arm, xStroke)
                canvas.drawLine(e.l - arm, e.t + arm, e.l + arm, e.t - arm, xStroke)
            }
        }
        for (d in dragList) {
            dragPath.rewind()
            dragPath.moveTo(d.points[0].first, d.points[0].second)
            for (i in 1 until d.points.size) {
                dragPath.lineTo(d.points[i].first, d.points[i].second)
            }
            canvas.drawPath(dragPath, dragTrailHalo)
            canvas.drawPath(dragPath, dragTrailLine)
            val cur = interpolateDragPoint(d, now - d.startAt)
            canvas.drawCircle(cur.first, cur.second, 13f * dp, tapHalo)
            canvas.drawCircle(cur.first, cur.second, 13f * dp, dragDotFill)
            canvas.drawCircle(cur.first, cur.second, 13f * dp, dragDotStroke)
            canvas.drawCircle(cur.first, cur.second, 2.8f * dp, tapDot)
        }
        for (t in tapList) {
            val fillP = if (t.isRel) tapYellowFill else tapBlueFill
            val strokeP = if (t.isRel) tapYellowStroke else tapBlueStroke
            canvas.drawCircle(t.x, t.y, 16f * dp, fillP)
            canvas.drawCircle(t.x, t.y, 16f * dp, tapHalo)
            canvas.drawCircle(t.x, t.y, 16f * dp, strokeP)
            canvas.drawCircle(t.x, t.y, 3.0f * dp, tapDot)
        }
        canvas.restore()
        if (needNextFrame) {
            postInvalidateOnAnimation()
        }
    }

    private fun addRect(out: MutableList<Rect>, l: Float, t: Float, r: Float, b: Float) {
        val li = Math.floor(l.toDouble()).toInt()
        val ti = Math.floor(t.toDouble()).toInt()
        val ri = Math.ceil(r.toDouble()).toInt()
        val bi = Math.ceil(b.toDouble()).toInt()
        if (ri > li && bi > ti) out.add(Rect(li, ti, ri, bi))
    }

    private fun addLineSampleRects(out: MutableList<Rect>, x1: Float, y1: Float, x2: Float, y2: Float, halfPadPx: Float) {
        val dx = x2 - x1; val dy = y2 - y1
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val steps = (len / (12f * dp)).toInt().coerceAtLeast(1)
        for (i in 0..steps) {
            val f = i.toFloat() / steps
            val px = x1 + dx * f; val py = y1 + dy * f
            addRect(out, px - halfPadPx, py - halfPadPx, px + halfPadPx, py + halfPadPx)
        }
    }

    private fun addScopeMaskedRects(out: MutableList<Rect>, src: Flow, u: CardRules.FlowUsage, w: Float, h: Float) {
        for (p in src.points) {
            if (p.id !in u.absPointIds) continue
            val cx = p.x * w; val cy = p.y * h
            addRect(out, cx - 14f * dp, cy - 14f * dp, cx + 14f * dp, cy + 14f * dp)
            val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
            if (art.compactCenterLabel(nm) == null) {
                val half = (nm.length.coerceAtLeast(1) * 6.0f + 7f) * dp
                addRect(out, cx - half, cy + 12f * dp, cx + half, cy + 38f * dp)
            }
        }
        for (edge in u.dragEdges) {
            val pts = edge.ptRefs.mapNotNull { resolveRefPx(src, it, w, h) }
            for (i in 0 until pts.size - 1) {
                addLineSampleRects(out, pts[i].first, pts[i].second, pts[i + 1].first, pts[i + 1].second, 2.5f * dp)
            }
        }
        for (rp in src.recordedPaths) {
            if (rp.id !in u.recPathIds || rp.samples.size < 2) continue
            for (i in 0 until rp.samples.size - 1) {
                val a = rp.samples[i]; val b = rp.samples[i + 1]
                addLineSampleRects(out, a.x * w, a.y * h, b.x * w, b.y * h, 3f * dp)
            }
            val s0 = rp.samples[0]
            addRect(out, s0.x * w - 54f * dp, (s0.y * h - 28f * dp).coerceAtLeast(4f * dp), s0.x * w + 54f * dp, s0.y * h)
        }
        for (s in src.snapshots) {
            if (s.id !in u.snapIds) continue
            val l = s.tx * w; val t = s.ty * h
            val r = l + s.tw * w; val b = t + s.th * h
            val th = 2.5f * dp
            addRect(out, l - 2f * dp, t - 2f * dp, r + 2f * dp, t + th)
            addRect(out, l - 2f * dp, b - th, r + 2f * dp, b + 2f * dp)
            addRect(out, l - 2f * dp, t - 2f * dp, l + th, b + 2f * dp)
            addRect(out, r - th, t - 2f * dp, r + 2f * dp, b + 2f * dp)
            val cx = (l + r) / 2f; val cy = (t + b) / 2f
            addRect(out, cx - 7f * dp, cy - 7f * dp, cx + 7f * dp, cy + 7f * dp)
            val nm = s.name.takeIf { it.isNotBlank() } ?: s.id
            val sHalf = (nm.length.coerceAtLeast(1) * 6.0f + 8f) * dp
            addRect(out, cx - sHalf, (t - 24f * dp).coerceAtLeast(2f * dp), cx + sHalf, t)
            for (rp in s.rels) {
                if ((s.id to rp.id) !in u.relKeys) continue
                val x = cx + rp.dx; val y = cy + rp.dy
                addRect(out, x - 15f * dp, y - 15f * dp, x + 15f * dp, y + 15f * dp)
                val rnm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                if (art.compactCenterLabel(rnm) == null) {
                    val half = (rnm.length.coerceAtLeast(1) * 6.0f + 7f) * dp
                    addRect(out, x - half, y + 12f * dp, x + half, y + 38f * dp)
                }
                addLineSampleRects(out, x, y, cx, cy, 2f * dp)
            }
        }
    }

    /** 预览层上会被截进屏幕的标记/特效矩形（模板查找时剔除这些像素） */
    fun maskedRects(): List<Rect> {
        val (sw, sh) = svc.displaySize()
        val w = sw.toFloat(); val h = sh.toFloat()
        val out = ArrayList<Rect>()
        if (!svc.isRunningFlow()) {
            for (ov in usage.funcOverlays) addScopeMaskedRects(out, ov.flow, ov.usage, w, h)
            addScopeMaskedRects(out, flow, usage, w, h)
        }
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            taps.removeAll { now - it.at >= FLASH_MS }
            for (t in taps) addRect(out, t.x - 19f * dp, t.y - 19f * dp, t.x + 19f * dp, t.y + 19f * dp)
            drags.removeAll { now - it.startAt >= it.totalDur + FLASH_MS }
            for (d in drags) {
                val cur = interpolateDragPoint(d, now - d.startAt)
                addRect(out, cur.first - 16f * dp, cur.second - 16f * dp, cur.first + 16f * dp, cur.second + 16f * dp)
            }
            locates.removeAll { now - it.at >= FLASH_MS }
            for (e in locates) {
                if (e.found) {
                    val th = 4f * dp
                    addRect(out, e.l - 2f * dp, e.t - 2f * dp, e.r + 2f * dp, e.t + th)
                    addRect(out, e.l - 2f * dp, e.b - th, e.r + 2f * dp, e.b + 2f * dp)
                    addRect(out, e.l - 2f * dp, e.t - 2f * dp, e.l + th, e.b + 2f * dp)
                    addRect(out, e.r - th, e.t - 2f * dp, e.r + 2f * dp, e.b + 2f * dp)
                } else {
                    addRect(out, e.l - 14f * dp, e.t - 14f * dp, e.l + 14f * dp, e.t + 14f * dp)
                }
            }
        }
        return out
    }
}

/** 全屏透明画布：总览底图 + 未入流程组件豪华高亮 + 拖动/双击/删除坐标点与录轨曲线 + 采样/快照可视化编辑 */
class EditLayerView(
    private val svc: ClickFlowService,
    private val overlay: EditOverlay
) : View(svc) {

    var selectedPointId: String? = null
    var selectedRelId: String? = null
    var selectedPathId: String? = null
    private val dp = resources.displayMetrics.density
    private var mode = 0        // 0无 1移采样框 2缩采样框 3拖坐标点 4移检测框 5缩检测框 6拖相对锚点 7拖录轨曲线
    private var downX = 0f
    private var downY = 0f
    private var sL0 = 0f; private var sT0 = 0f; private var sR0 = 0f; private var sB0 = 0f
    private var pX0 = 0f; private var pY0 = 0f
    private var rL0 = 0f; private var rT0 = 0f; private var rR0 = 0f; private var rB0 = 0f
    private var relDownX = 0f; private var relDownY = 0f
    private var pathSamples0: List<Pair<Float, Float>> = emptyList()
    private var pointWasSelected = false
    private var relWasSelected = false
    private var pathWasSelected = false
    private var lastTappedPathId: String? = null
    private var lastPathTapAt = 0L
    private val doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong().coerceAtLeast(250L)
    private var moved = false
    private var fwdTracking = false
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var fwdMoved = false
    private var fwdClearedSelection = false
    private val fwdSamples = ArrayList<ClickFlowService.TouchSample>(64)
    private val fwdDrawPath = Path()
    private val recDotHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xBB0B1118.toInt()
    }
    private val recTrailHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC064E3B.toInt()
        strokeWidth = 6f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val recTrailLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE10B981.toInt()
        strokeWidth = 3f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val recStartFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF34D399.toInt()
    }
    private val recEndFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF059669.toInt()
    }
    private val slopPx = ViewConfiguration.get(context).scaledTouchSlop
    private val loc = IntArray(2)
    private val art = MarkerArt(resources.displayMetrics.density)

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFF97316.toInt()
        strokeWidth = 2f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val frameHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xDD0B1118.toInt()
        strokeWidth = 3.8f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val frameFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x22F97316
    }
    private val previewBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = 140
    }
    private val previewTint = Paint().apply {
        style = Paint.Style.FILL
        color = 0x3D2563EB
    }
    private val dashedHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xDD0B1118.toInt()
        strokeWidth = 2.6f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val dashedBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 1.4f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val crossHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE0B1118.toInt()
        strokeWidth = 3.6f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val centerCross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 1.7f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val roiHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xDD0B1118.toInt()
        strokeWidth = 4f * dp
    }
    private val roiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF3B82F6.toInt()
        strokeWidth = 2.2f * dp
        strokeCap = Paint.Cap.ROUND
    }

    private fun clamp(v: Float, lo: Float, hi: Float): Float = if (v < lo) lo else if (v > hi) hi else v
    private fun dist(x: Float, y: Float, px: Float, py: Float): Float =
        Math.hypot((x - px).toDouble(), (y - py).toDouble()).toFloat()

    private fun pointToSegDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-4f) return dist(px, py, ax, ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
        return dist(px, py, ax + t * dx, ay + t * dy)
    }

    internal fun hitRecordedPath(x: Float, y: Float, w: Float, h: Float): RecordedPath? {
        val maxDist = 24f * dp
        var best: RecordedPath? = null
        var bestDist = maxDist
        val paths = overlay.flow.recordedPaths
        for (i in paths.indices.reversed()) {
            val rp = paths[i]
            val samples = rp.samples
            if (samples.size < 2) continue
            var minD = Float.MAX_VALUE
            for (k in 0 until samples.size - 1) {
                val a = samples[k]
                val b = samples[k + 1]
                val d = pointToSegDist(x, y, a.x * w, a.y * h, b.x * w, b.y * h)
                if (d < minD) minD = d
            }
            if (minD <= bestDist) {
                bestDist = minD
                best = rp
            }
        }
        return best
    }

    private fun refPxFrom(src: Flow, ref: String, w: Float, h: Float): Pair<Float, Float>? {
        PointRefs.parseAbs(ref)?.let { id ->
            val p = src.points.firstOrNull { it.id == id } ?: return null
            return p.x * w to p.y * h
        }
        val rel = PointRefs.parseRel(ref) ?: return null
        val owner = src.snapshots.firstOrNull { it.id == rel.first } ?: return null
        val rp = owner.rel(rel.second) ?: return null
        return ((owner.tx + owner.tw / 2f) * w + rp.dx) to ((owner.ty + owner.th / 2f) * h + rp.dy)
    }

    private fun drawFuncBaseOverview(canvas: Canvas, ov: CardRules.FuncOverview, w: Float, h: Float) {
        val src = ov.flow
        val u = ov.usage
        for (s in src.snapshots) {
            if (s.id !in u.snapIds) continue
            art.drawSnapshotFrame(canvas, s, w, h, rich = false)
        }
        for (edge in u.dragEdges) {
            val pts = edge.ptRefs.mapNotNull { refPxFrom(src, it, w, h) }
            if (pts.size >= 2) art.drawDragEdge(canvas, pts, rich = false)
        }
        for (rp in src.recordedPaths) {
            if (rp.id in u.recPathIds) {
                art.drawCurvePath(canvas, rp, w, h, sel = false, rich = false)
            }
        }
        for (p in src.points) {
            if (p.id in u.absPointIds) {
                art.drawPoint(canvas, p, sel = false, rich = false, w = w, h = h)
            }
        }
        for (s in src.snapshots) {
            if (s.id !in u.snapIds) continue
            val cx = (s.tx + s.tw / 2f) * w; val cy = (s.ty + s.th / 2f) * h
            for (rp in s.rels) {
                if ((s.id to rp.id) !in u.relKeys) continue
                val x = cx + rp.dx; val y = cy + rp.dy
                art.drawLinkLine(canvas, x, y, cx, cy, rich = false)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                art.drawAnchorMarker(canvas, x, y, nm, sel = false, h = h, rich = false)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        val (sw, sh) = svc.displaySize()
        val w = sw.toFloat(); val h = sh.toFloat()
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val snap = overlay.previewSnapshot()
        val usage = overlay.flowUsage()

        // 1. 底图：引用 func 的轻量总览元素
        for (ov in usage.funcOverlays) {
            drawFuncBaseOverview(canvas, ov, w, h)
        }

        // 2. 当前流程快照：已入流程用轻量底图（同时绘出其已入流程的相对锚点），未入流程升级为豪华高亮样式
        for (s in overlay.flow.snapshots) {
            if (snap != null && s.id == snap.id) continue
            val inFlow = s.id in usage.snapIds
            art.drawSnapshotFrame(canvas, s, w, h, rich = !inFlow)
            val cx = (s.tx + s.tw / 2f) * w; val cy = (s.ty + s.th / 2f) * h
            for (rp in s.rels) {
                if ((s.id to rp.id) !in usage.relKeys) continue
                val x = cx + rp.dx; val y = cy + rp.dy
                art.drawLinkLine(canvas, x, y, cx, cy, rich = false)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                art.drawAnchorMarker(canvas, x, y, nm, sel = false, h = h, rich = false)
            }
        }

        // 3. 底图：流程图中已连线的普通拖动矢线
        for (edge in usage.dragEdges) {
            val pts = edge.ptRefs.mapNotNull { refPx(it, w, h) }
            if (pts.size >= 2) art.drawDragEdge(canvas, pts, rich = false)
        }

        // 4. 当前正在可视化编辑的快照本体与检测框
        if (snap != null) drawSnapshotPreview(canvas, snap, w, h)

        // 5. 所有当前页面普通点：已入流程且未选中 → 轻量底图；未入流程或当前选中 → 豪华高亮
        for (p in overlay.flow.points) {
            val inFlow = p.id in usage.absPointIds
            val sel = p.id == selectedPointId
            art.drawPoint(canvas, p, sel = sel, rich = !inFlow || sel, w = w, h = h)
        }

        // 6. 当前可视化快照下的相对瞄准点：已入流程且未选中 → 轻量底图；未入流程或选中 → 豪华高亮
        if (snap != null) drawRelAnchors(canvas, snap, usage, w, h)

        // 7. 所有当前页面已保存录轨曲线（总览底图用轻量，未入流程/选中/置顶预览用豪华，均可直接拖动/双击/删除）
        for (rp in overlay.flow.recordedPaths) {
            val inFlow = rp.id in usage.recPathIds
            val sel = rp.id == selectedPathId
            val isPrev = rp.id == overlay.previewPathId
            art.drawCurvePath(canvas, rp, w, h, sel = sel, rich = !inFlow || sel || isPrev)
        }
        overlay.pendingRecordedPath?.let { rp ->
            art.drawCurvePath(canvas, rp, w, h, sel = false, rich = true)
        }

        // 8. 正在采样中的橙色取景框（若选中模板则同时绘出模板比对区间与半透明预设瞄准点）
        if (overlay.tempSampleActive) {
            val tpl = overlay.activeSampleTemplate
            if (tpl != null) {
                val rl = tpl.rx * w; val rt = tpl.ry * h
                val rr2 = rl + tpl.rw * w; val rb = rt + tpl.rh * h
                canvas.drawRect(rl, rt, rr2, rb, roiHalo)
                canvas.drawRect(rl, rt, rr2, rb, roiPaint)
                art.drawCornerBrackets(canvas, rl, rt, rr2, rb, 14f * dp, 0xFF60A5FA.toInt())
                art.drawLabel(
                    canvas, "模板查找区 · ${tpl.name}",
                    ((rl + rr2) / 2f).coerceIn(56f * dp, (w - 56f * dp).coerceAtLeast(56f * dp)),
                    (rt - 14f * dp).coerceAtLeast(16f * dp),
                    10.0f,
                    0xCC60A5FA.toInt()
                )
            }
            val r = overlay.sampleRect
            val l = r.left * w; val t = r.top * h; val rr = r.right * w; val b = r.bottom * h
            canvas.drawRect(l, t, rr, b, frameFill)
            canvas.drawRect(l, t, rr, b, frameHalo)
            canvas.drawRect(l, t, rr, b, framePaint)
            art.drawCornerBrackets(canvas, l, t, rr, b, 18f * dp, 0xFFFB923C.toInt())
            art.drawLabel(
                canvas, if (tpl != null) "模板采样" else "采样",
                (l + 32f * dp).coerceAtMost(w - 32f * dp),
                (t + 16f * dp).coerceAtMost(b - 12f * dp),
                10.5f,
                0xCCFB923C.toInt()
            )
            if (tpl != null && tpl.rels.isNotEmpty()) {
                val cx = (l + rr) / 2f
                val cy = (t + b) / 2f
                for (rp in tpl.rels) {
                    val ax = cx + rp.dx
                    val ay = cy + rp.dy
                    art.drawLinkLine(canvas, ax, ay, cx, cy, rich = false)
                    art.drawAnchorMarker(canvas, ax, ay, rp.name.ifBlank { rp.id }, sel = false, h = h, rich = false)
                }
            }
        }

        // 9. 录轨按住拖动过程中的实时轨迹
        if (overlay.recordPathMode && fwdTracking && fwdMoved && fwdSamples.size >= 2) {
            fwdDrawPath.rewind()
            fwdDrawPath.moveTo(fwdSamples[0].x, fwdSamples[0].y)
            for (k in 1 until fwdSamples.size) {
                fwdDrawPath.lineTo(fwdSamples[k].x, fwdSamples[k].y)
            }
            canvas.drawPath(fwdDrawPath, recTrailHalo)
            canvas.drawPath(fwdDrawPath, recTrailLine)
            val tail = fwdSamples.last()
            canvas.drawCircle(fwdSamples[0].x, fwdSamples[0].y, 7f * dp, recDotHalo)
            canvas.drawCircle(fwdSamples[0].x, fwdSamples[0].y, 5f * dp, recStartFill)
            canvas.drawCircle(tail.x, tail.y, 10f * dp, recDotHalo)
            canvas.drawCircle(tail.x, tail.y, 7.5f * dp, recEndFill)
        }
        canvas.restore()
    }

    /** 快照可视化：双层对比虚线模板框 + 利落蓝色折角检测范围框 */
    private fun drawSnapshotPreview(c: Canvas, snap: Snapshot, w: Float, h: Float) {
        val l = snap.tx * w; val t = snap.ty * h
        val r = l + snap.tw * w; val b = t + snap.th * h
        val bmp = overlay.previewBitmap()
        if (bmp != null) c.drawBitmap(bmp, null, RectF(l, t, r, b), previewBmpPaint)
        val maskOverlay = overlay.previewMaskOverlayBitmap()
        if (maskOverlay != null) c.drawBitmap(maskOverlay, null, RectF(l, t, r, b), null)
        c.drawRect(l, t, r, b, previewTint)
        c.drawRect(l, t, r, b, dashedHalo)
        c.drawRect(l, t, r, b, dashedBorder)
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val arm = 7f * dp
        c.drawLine(cx - arm, cy, cx + arm, cy, crossHalo)
        c.drawLine(cx, cy - arm, cx, cy + arm, crossHalo)
        c.drawLine(cx - arm, cy, cx + arm, cy, centerCross)
        c.drawLine(cx, cy - arm, cx, cy + arm, centerCross)
        val roi = roiRectPx(snap, w, h) ?: return
        val out = 2.5f * dp
        val dr = RectF(roi.left - out, roi.top - out, roi.right + out, roi.bottom + out)
        c.drawRect(dr, roiHalo)
        c.drawRect(dr, roiPaint)
        if (!snap.roiBound) {
            art.drawCornerBrackets(c, dr.left, dr.top, dr.right, dr.bottom, 18f * dp, 0xFF60A5FA.toInt())
        }
    }

    /** 相对锚点：未入流程/选中用豪华瞄准镜，已入流程且未选中用轻量底图 */
    private fun drawRelAnchors(c: Canvas, snap: Snapshot, usage: CardRules.FlowUsage, w: Float, h: Float) {
        val cx = (snap.tx + snap.tw / 2f) * w
        val cy = (snap.ty + snap.th / 2f) * h
        for (rp in snap.rels) {
            val inFlow = (snap.id to rp.id) in usage.relKeys
            val sel = rp.id == selectedRelId
            art.drawLinkLine(c, cx + rp.dx, cy + rp.dy, cx, cy, rich = !inFlow || sel)
        }
        for (rp in snap.rels) {
            val inFlow = (snap.id to rp.id) in usage.relKeys
            val sel = rp.id == selectedRelId
            val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
            art.drawAnchorMarker(c, cx + rp.dx, cy + rp.dy, nm, sel, h, rich = !inFlow || sel)
        }
    }

    /** 快照的检测范围矩形（px）；固定框直接用 rx/ry/rw/rh，绑定两点按点当前位置估算 */
    private fun roiRectPx(snap: Snapshot, w: Float, h: Float): RectF? {
        if (!snap.roiBound) {
            val l = Math.round(snap.rx * w).toFloat()
            val t = Math.round(snap.ry * h).toFloat()
            val r = Math.round((snap.rx + snap.rw) * w).toFloat()
            val b = Math.round((snap.ry + snap.rh) * h).toFloat()
            return RectF(l, t, r, b)
        }
        val a = refPx(snap.roiA, w, h) ?: return null
        val b = refPx(snap.roiB, w, h) ?: return null
        return RectF(min(a.first, b.first), min(a.second, b.second), max(a.first, b.first), max(a.second, b.second))
    }

    private fun refPx(ref: String, w: Float, h: Float): Pair<Float, Float>? = refPxFrom(overlay.flow, ref, w, h)

    private data class SampleHit(val mode: Int, val corner: Int)

    private fun sampleHit(x: Float, y: Float, w: Float, h: Float): SampleHit? {
        val r = overlay.sampleRect
        val l = r.left * w; val t = r.top * h; val rr = r.right * w; val b = r.bottom * h
        val cs = listOf(l to t, rr to t, l to b, rr to b)
        for (k in 0..3) if (dist(x, y, cs[k].first, cs[k].second) < 26f * dp) return SampleHit(2, k)
        if (x >= l && x <= rr && y >= t && y <= b) return SampleHit(1, 0)
        return null
    }

    private fun roiHit(x: Float, y: Float, roi: RectF): SampleHit? {
        val cs = listOf(roi.left to roi.top, roi.right to roi.top, roi.left to roi.bottom, roi.right to roi.bottom)
        for (k in 0..3) if (dist(x, y, cs[k].first, cs[k].second) < 26f * dp) return SampleHit(5, k)
        if (x >= roi.left && x <= roi.right && y >= roi.top && y <= roi.bottom) return SampleHit(4, 0)
        return null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val (swi, shi) = svc.displaySize()
        val w = swi.toFloat()
        val h = shi.toFloat()
        if (w <= 0f || h <= 0f) return false
        getLocationOnScreen(loc)
        val x = e.x + loc[0]
        val y = e.y + loc[1]
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = 0; moved = false; fwdTracking = false
                if (overlay.deleteMode) {
                    val snap = overlay.previewSnapshot()
                    if (snap != null) {
                        val cx = (snap.tx + snap.tw / 2f) * w; val cy = (snap.ty + snap.th / 2f) * h
                        for (i in snap.rels.indices.reversed()) {
                            val rp = snap.rels[i]
                            if (dist(x, y, cx + rp.dx, cy + rp.dy) < 30f * dp) {
                                overlay.deleteRel(snap, rp)
                                return true
                            }
                        }
                    }
                    val comps = overlay.flow.points
                    for (i in comps.indices.reversed()) {
                        val p = comps[i]
                        if (dist(x, y, p.x * w, p.y * h) < 30f * dp) {
                            overlay.deletePoint(p)
                            return true
                        }
                    }
                    val hitPath = hitRecordedPath(x, y, w, h)
                    if (hitPath != null) {
                        overlay.deleteRecordedPath(hitPath)
                        return true
                    }
                    return true
                }
                if (overlay.recordPathMode) {
                    if (overlay.replayingRecordedPath) return true
                    if (selectedPointId != null || selectedRelId != null || selectedPathId != null) {
                        selectedPointId = null
                        selectedRelId = null
                        selectedPathId = null
                        invalidate()
                    }
                    fwdTracking = true
                    fwdMoved = false
                    fwdClearedSelection = false
                    downX = x; downY = y; lastX = x; lastY = y
                    downTime = SystemClock.uptimeMillis()
                    fwdSamples.clear()
                    fwdSamples.add(ClickFlowService.TouchSample(x, y, downTime))
                    return true
                }
                val snap = overlay.previewSnapshot()
                // 命中相对锚点（橙色，后添加的在上）
                if (snap != null) {
                    val cx = (snap.tx + snap.tw / 2f) * w; val cy = (snap.ty + snap.th / 2f) * h
                    var hitRel: RelPoint? = null
                    for (i in snap.rels.indices.reversed()) {
                        val rp = snap.rels[i]
                        if (dist(x, y, cx + rp.dx, cy + rp.dy) < 30f * dp) { hitRel = rp; break }
                    }
                    if (hitRel != null) {
                        relWasSelected = hitRel.id == selectedRelId
                        selectedRelId = hitRel.id
                        selectedPointId = null
                        selectedPathId = null
                        relDownX = hitRel.dx; relDownY = hitRel.dy
                        downX = x; downY = y
                        mode = 6
                        overlay.beginDragUndo()
                        invalidate()
                        return true
                    }
                }
                // 命中坐标点（后添加的在上）
                val comps = overlay.flow.points
                var hit: Point? = null
                for (i in comps.indices.reversed()) {
                    val p = comps[i]
                    if (dist(x, y, p.x * w, p.y * h) < 30f * dp) { hit = p; break }
                }
                if (hit != null) {
                    pointWasSelected = hit.id == selectedPointId
                    selectedPointId = hit.id
                    selectedRelId = null
                    selectedPathId = null
                    pX0 = hit.x; pY0 = hit.y
                    downX = x; downY = y
                    mode = 3
                    overlay.beginDragUndo()
                    overlay.onSelect()
                    invalidate()
                    return true
                }
                // 采样中：点优先，未命中点再拖采样框
                if (overlay.tempSampleActive) {
                    val sh = sampleHit(x, y, w, h)
                    if (sh != null) {
                        val r = overlay.sampleRect
                        sL0 = r.left; sT0 = r.top; sR0 = r.right; sB0 = r.bottom
                        downX = x; downY = y
                        mode = sh.mode; corner = sh.corner
                        overlay.beginDragUndo()
                    }
                    invalidate()
                    return true
                }
                // 命中检测范围蓝框（仅固定框可拖）
                if (snap != null && !snap.roiBound) {
                    val roi = roiRectPx(snap, w, h)
                    val rh = if (roi != null) roiHit(x, y, roi) else null
                    if (roi != null && rh != null) {
                        rL0 = roi.left; rT0 = roi.top; rR0 = roi.right; rB0 = roi.bottom
                        downX = x; downY = y
                        mode = rh.mode; corner = rh.corner
                        overlay.beginDragUndo()
                        return true
                    }
                }
                // 命中录轨绿色曲线：首次点选高亮，再次点选或双击打开轨迹设置，按住可整体平移拖动
                val hitPath = hitRecordedPath(x, y, w, h)
                if (hitPath != null) {
                    val nowTap = SystemClock.uptimeMillis()
                    val isQuickDoubleTap = (hitPath.id == lastTappedPathId) && (nowTap - lastPathTapAt <= doubleTapTimeoutMs)
                    pathWasSelected = (hitPath.id == selectedPathId) || isQuickDoubleTap
                    lastTappedPathId = hitPath.id
                    lastPathTapAt = nowTap
                    selectedPathId = hitPath.id
                    selectedPointId = null
                    selectedRelId = null
                    pathSamples0 = hitPath.samples.map { it.x to it.y }
                    downX = x; downY = y
                    mode = 7
                    overlay.beginDragUndo()
                    invalidate()
                    return true
                }
                val hadSelection = selectedPointId != null || selectedRelId != null || selectedPathId != null
                if (hadSelection) {
                    selectedPointId = null
                    selectedRelId = null
                    selectedPathId = null
                    invalidate()
                }
                fwdTracking = true
                fwdMoved = false
                fwdClearedSelection = hadSelection
                downX = x; downY = y; lastX = x; lastY = y
                downTime = SystemClock.uptimeMillis()
                fwdSamples.clear()
                fwdSamples.add(ClickFlowService.TouchSample(x, y, downTime))
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (fwdTracking) {
                    val now = SystemClock.uptimeMillis()
                    if (!fwdMoved && dist(x, y, downX, downY) > slopPx) fwdMoved = true
                    val lastT = fwdSamples.lastOrNull()?.tMs ?: downTime
                    val movedEnough = dist(x, y, lastX, lastY) >= 2f
                    val pauseBeat = overlay.recordPathMode && (now - lastT >= 120L)
                    if (movedEnough || pauseBeat) {
                        fwdSamples.add(ClickFlowService.TouchSample(x, y, now))
                        if (movedEnough) { lastX = x; lastY = y }
                    }
                    if (overlay.recordPathMode && fwdMoved) invalidate()
                    return true
                }
                if (mode == 0) return true
                if (!moved && Math.hypot((x - downX).toDouble(), (y - downY).toDouble()) > slopPx) moved = true
                if (!moved) return true
                val dxPx = x - downX
                val dyPx = y - downY
                when (mode) {
                    1 -> {
                        val wp = (sR0 - sL0) * w
                        val hp = (sB0 - sT0) * h
                        val nl = clamp(sL0 * w + dxPx, 0f, (w - wp).coerceAtLeast(0f)) / w
                        val nt = clamp(sT0 * h + dyPx, 0f, (h - hp).coerceAtLeast(0f)) / h
                        overlay.sampleRect = RectF(nl, nt, nl + (sR0 - sL0), nt + (sB0 - sT0))
                    }
                    2 -> {
                        var l = sL0 * w; var t = sT0 * h; var r = sR0 * w; var b = sB0 * h
                        when (corner) {
                            0 -> { l = sL0 * w + dxPx; t = sT0 * h + dyPx }
                            1 -> { r = sR0 * w + dxPx; t = sT0 * h + dyPx }
                            2 -> { l = sL0 * w + dxPx; b = sB0 * h + dyPx }
                            3 -> { r = sR0 * w + dxPx; b = sB0 * h + dyPx }
                        }
                        l = clamp(l, 0f, w); t = clamp(t, 0f, h)
                        r = clamp(r, 0f, w); b = clamp(b, 0f, h)
                        if (r - l >= 16f * dp && b - t >= 16f * dp) {
                            overlay.sampleRect = RectF(l / w, t / h, r / w, b / h)
                        }
                    }
                    3 -> {
                        val p = overlay.flow.points.firstOrNull { it.id == selectedPointId } ?: return true
                        p.x = clamp(pX0 + dxPx / w, 0f, 1f)
                        p.y = clamp(pY0 + dyPx / h, 0f, 1f)
                    }
                    4 -> {
                        val snap = overlay.previewSnapshot() ?: return true
                        val wInt = Math.round(rR0 - rL0)
                        val hInt = Math.round(rB0 - rT0)
                        val nl = Math.round(clamp(rL0 + dxPx, 0f, (w - wInt).coerceAtLeast(0f)))
                        val nt = Math.round(clamp(rT0 + dyPx, 0f, (h - hInt).coerceAtLeast(0f)))
                        snap.rx = nl / w; snap.ry = nt / h
                        snap.rw = wInt / w; snap.rh = hInt / h
                    }
                    5 -> {
                        val snap = overlay.previewSnapshot() ?: return true
                        var l = rL0; var t = rT0; var r = rR0; var b = rB0
                        when (corner) {
                            0 -> { l = rL0 + dxPx; t = rT0 + dyPx }
                            1 -> { r = rR0 + dxPx; t = rT0 + dyPx }
                            2 -> { l = rL0 + dxPx; b = rB0 + dyPx }
                            3 -> { r = rR0 + dxPx; b = rB0 + dyPx }
                        }
                        val li = Math.round(clamp(l, 0f, w))
                        val ti = Math.round(clamp(t, 0f, h))
                        val ri = Math.round(clamp(r, 0f, w))
                        val bi = Math.round(clamp(b, 0f, h))
                        if (ri - li >= 16f * dp && bi - ti >= 16f * dp) {
                            snap.rx = li / w; snap.ry = ti / h
                            snap.rw = (ri - li) / w; snap.rh = (bi - ti) / h
                        }
                    }
                    6 -> {
                        val snap = overlay.previewSnapshot() ?: return true
                        val rp = snap.rels.firstOrNull { it.id == selectedRelId } ?: return true
                        val cx = (snap.tx + snap.tw / 2f) * w; val cy = (snap.ty + snap.th / 2f) * h
                        rp.dx = clamp(relDownX + dxPx, -cx, w - cx)
                        rp.dy = clamp(relDownY + dyPx, -cy, h - cy)
                    }
                    7 -> {
                        val rp = overlay.flow.recordedPaths.firstOrNull { it.id == selectedPathId } ?: return true
                        if (pathSamples0.size != rp.samples.size || pathSamples0.isEmpty()) return true
                        var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
                        for ((sx, sy) in pathSamples0) {
                            if (sx < minX) minX = sx
                            if (sx > maxX) maxX = sx
                            if (sy < minY) minY = sy
                            if (sy > maxY) maxY = sy
                        }
                        val ndx = clamp(dxPx / w, -minX, 1f - maxX)
                        val ndy = clamp(dyPx / h, -minY, 1f - maxY)
                        for (i in rp.samples.indices) {
                            rp.samples[i].x = pathSamples0[i].first + ndx
                            rp.samples[i].y = pathSamples0[i].second + ndy
                        }
                    }
                }
                invalidate()
                overlay.onChanged()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (fwdTracking) {
                    val wasMoved = fwdMoved
                    val hadSel = fwdClearedSelection
                    fwdTracking = false
                    fwdMoved = false
                    fwdClearedSelection = false
                    val upTime = SystemClock.uptimeMillis()
                    if (overlay.recordPathMode) {
                        if (e.actionMasked == MotionEvent.ACTION_UP && wasMoved) {
                            val tail = fwdSamples.lastOrNull()
                            if (tail == null || tail.x != x || tail.y != y || upTime > tail.tMs) {
                                fwdSamples.add(ClickFlowService.TouchSample(x, y, upTime))
                            }
                            val snapshot = fwdSamples.toList()
                            fwdSamples.clear()
                            invalidate()
                            overlay.onPathRecorded(snapshot, w, h)
                        } else {
                            fwdSamples.clear()
                            invalidate()
                            if (e.actionMasked == MotionEvent.ACTION_UP) {
                                svc.toastX("滑动太短，请按住拖动录制")
                            }
                        }
                        return true
                    }
                    if (e.actionMasked == MotionEvent.ACTION_UP && (!hadSel || wasMoved)) {
                        val tail = fwdSamples.lastOrNull()
                        if (tail == null || tail.x != x || tail.y != y || upTime > tail.tMs) {
                            fwdSamples.add(ClickFlowService.TouchSample(x, y, upTime))
                        }
                        val snapshot = fwdSamples.toList()
                        fwdSamples.clear()
                        invalidate()
                        svc.dispatchForwardedGesture(snapshot, wasMoved)
                    } else {
                        fwdSamples.clear()
                        invalidate()
                    }
                    return true
                }
                if (mode == 3) {
                    val p = overlay.flow.points.firstOrNull { it.id == selectedPointId }
                    if (moved) {
                        overlay.endDragUndo()
                        overlay.scheduleSave()
                    } else {
                        overlay.cancelDragUndo()
                        if (p != null && pointWasSelected && e.actionMasked == MotionEvent.ACTION_UP) overlay.openPointEditor(p)
                    }
                    mode = 0
                    return true
                }
                if (mode == 6) {
                    val snap = overlay.previewSnapshot()
                    val rp = snap?.rels?.firstOrNull { it.id == selectedRelId }
                    if (moved) {
                        overlay.endDragUndo()
                        overlay.scheduleSave()
                    } else {
                        overlay.cancelDragUndo()
                        if (snap != null && rp != null && relWasSelected && e.actionMasked == MotionEvent.ACTION_UP) overlay.openRelEditor(snap, rp)
                    }
                    mode = 0
                    return true
                }
                if (mode == 7) {
                    val rp = overlay.flow.recordedPaths.firstOrNull { it.id == selectedPathId }
                    if (moved) {
                        overlay.endDragUndo()
                        overlay.scheduleSave()
                    } else {
                        overlay.cancelDragUndo()
                        if (rp != null && pathWasSelected && e.actionMasked == MotionEvent.ACTION_UP) {
                            lastTappedPathId = null
                            overlay.openRecordedPathEditor(rp)
                        }
                    }
                    mode = 0
                    return true
                }
                if (mode != 0) {
                    mode = 0
                    if (moved) { overlay.endDragUndo(); overlay.scheduleSave() } else overlay.cancelDragUndo()
                }
                return true
            }
        }
        return true
    }

    private var corner = 0
}

/** 根据可用空间与最大高度自动封顶的内部滚动容器：内容短时贴合内容高度，溢出时平滑滚动 */
internal class BoundedScrollView(context: Context, var maxScrollH: Int) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val cap = when (hMode) {
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY -> min(maxScrollH, hSize)
            else -> maxScrollH
        }.coerceAtLeast(1)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
    }
}

/** 弹窗卡片容器：固定头部与底部按钮栏，仅中间 BoundedScrollView 滚动，杜绝圆角和标题/按钮被截断 */
internal class PopupCardLayout(
    context: Context,
    private val maxCardH: Int
) : LinearLayout(context) {
    var scrollBody: BoundedScrollView? = null

    init {
        orientation = VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val limitH = if (hMode == MeasureSpec.UNSPECIFIED) maxCardH else min(maxCardH, hSize)
        val sb = scrollBody
        if (sb != null && sb.parent === this) {
            var fixedH = paddingTop + paddingBottom
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c === sb || c.visibility == GONE) continue
                val lp = c.layoutParams as LayoutParams
                val cwSpec = getChildMeasureSpec(
                    widthMeasureSpec,
                    paddingLeft + paddingRight + lp.leftMargin + lp.rightMargin,
                    lp.width
                )
                val chSpec = getChildMeasureSpec(
                    MeasureSpec.makeMeasureSpec(limitH, MeasureSpec.AT_MOST),
                    0,
                    lp.height
                )
                c.measure(cwSpec, chSpec)
                fixedH += c.measuredHeight + lp.topMargin + lp.bottomMargin
            }
            val sbLp = sb.layoutParams as LayoutParams
            sb.maxScrollH = (limitH - fixedH - sbLp.topMargin - sbLp.bottomMargin).coerceAtLeast(1)
        }
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(limitH.coerceAtLeast(1), MeasureSpec.AT_MOST)
        )
    }
}
