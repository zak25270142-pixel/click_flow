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

    /** 删除模式：点亮「删除」后点画布上的点/相对锚点直接删除，与采样互斥 */
    var deleteMode = false
        private set

    /** 录轨模式：在编辑画布上按住滑动直接采集点列与真实时间间隔，用于统一「拖动」积木 */
    var recordPathMode = false
        private set

    /** 当前在画布上预览的已保存录轨 id */
    var previewPathId: String? = null
        private set

    /** 刚录完、待命名保存的临时轨迹（在弹窗背后实时预览） */
    var pendingRecordedPath: RecordedPath? = null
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

    val isShowing: Boolean get() = showing

    fun createCanvas(): EditLayerView {
        val v = EditLayerView(svc, this)
        layer = v
        return v
    }

    fun show(anchorX: Int, anchorY: Int, anchorCenterX: Int) {
        if (showing) return
        flow = store.load()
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

    /** 中间动作键按状态切换：空闲 采样/快照/录轨 ↔ 采样中 取消/拍摄/动拍 ↔ 预览 取消/保存 */
    private fun refreshToolbar() {
        when {
            tempSampleActive -> {
                setAction(actionBtn1, "取消") { cancelSampling() }
                setAction(actionBtn2, "拍摄") { doCapture() }
                setAction(recPathBtn, "动拍") { doBurstCapture() }
            }
            previewId != null -> {
                setAction(actionBtn1, "取消") { exitPreview(false) }
                setAction(actionBtn2, "保存") { exitPreview(true) }
                setAction(recPathBtn, "录轨") { toggleRecordPathMode() }
            }
            recordPathMode -> {
                setAction(actionBtn1, "取消") { exitRecordPathMode() }
                setAction(actionBtn2, "轨迹") { openRecordedPathList() }
                setAction(recPathBtn, "录轨") { toggleRecordPathMode() }
            }
            else -> {
                setAction(actionBtn1, "采样") { startSampling() }
                setAction(actionBtn2, "快照") { openSnapshotList() }
                setAction(recPathBtn, "录轨") { toggleRecordPathMode() }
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
        } else {
            styleTogglePill(recPathBtn, recordPathMode, 0xFF059669.toInt())
        }
        styleTogglePill(deleteBtn, deleteMode, 0xFFDC2626.toInt())
    }

    private fun clearPathPreview() {
        previewPathId = null
        pendingRecordedPath = null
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
        pendingRecordedPath = null
        refreshToolbar()
        layer?.invalidate()
    }

    fun onPathRecorded(raw: List<ClickFlowService.TouchSample>, w: Float, h: Float) {
        val samples = Flow.simplifyPathSamples(raw, w, h)
        if (samples.size < 2) {
            svc.toastX("滑动太短，请重新录制")
            return
        }
        val defaultName = store.uniquePathName(flow)
        val rp = RecordedPath(id = "", name = defaultName, samples = samples.toMutableList())
        pendingRecordedPath = rp
        layer?.invalidate()
        showInputDialog(
            title = "保存录制轨迹",
            message = "共 ${rp.samples.size} 个采样点 · 总时长 ${rp.totalDurationMs()}ms\n保存后可在「拖动」积木的「录轨 path」模式里选用",
            fields = listOf(FieldSpec("轨迹名称", defaultName, false)),
            columns = 1,
            leadingActions = listOf(
                ActionSpec("重录", 0xFF059669.toInt(), 0xFFD1FAE5.toInt()) {
                    pendingRecordedPath = null
                    closeInputDialog()
                    layer?.invalidate()
                    svc.toastX("请重新滑动录制轨迹")
                }
            )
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
        layer?.invalidate()
        save()
    }

    fun deleteRel(snap: Snapshot, rp: RelPoint) {
        pushUndo()
        snap.rels.removeAll { it.id == rp.id }
        Flow.sanitizeReferences(flow)
        if (layer?.selectedRelId == rp.id) layer?.selectedRelId = null
        layer?.invalidate()
        save()
    }

    /** 服务统一切换眼睛：显示/隐藏编辑画布并同步触摸穿透 */
    fun applyEyeVisible(visible: Boolean) {
        layerHidden = !visible
        layer?.visibility = if (layerHidden) View.INVISIBLE else View.VISIBLE
        svc.setCanvasPassthrough(layerHidden)
        if (!layerHidden) layer?.invalidate()
    }

    private fun startSampling() {
        if (tempSampleActive) return
        closeAllPanels()
        pushUndo()
        deleteMode = false
        recordPathMode = false
        pendingRecordedPath = null
        tempSampleActive = true
        sampleRect = RectF(0.15f, 0.42f, 0.85f, 0.54f)
        refreshToolbar()
        layer?.invalidate()
    }

    fun cancelSampling() {
        if (!tempSampleActive) return
        pushUndo()
        tempSampleActive = false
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
        tempSampleActive = st.sampleActive
        sampleRect = RectF(st.sl, st.st, st.sr, st.sb)
        closeAllPanels()
        layer?.selectedPointId = null
        layer?.selectedRelId = null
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
                        val snap = Snapshot(
                            id = id,
                            name = store.uniqueSnapshotName(flow),
                            file = file,
                            threshold = AppPrefs.getDefaults(svc).snapThreshold,
                            roiBound = false,
                            rx = nx, ry = ny, rw = nw, rh = nh,
                            tx = nx, ty = ny, tw = nw, th = nh
                        )
                        baseline = snapshotJson()
                        pushUndo()
                        undoDepth = undoStack.size - 1
                        flow.snapshots.add(snap)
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
                        val snap = Snapshot(
                            id = id,
                            name = store.uniqueSnapshotName(flow),
                            file = file,
                            threshold = AppPrefs.getDefaults(svc).snapThreshold,
                            roiBound = false,
                            rx = nx, ry = ny, rw = nw, rh = nh,
                            tx = nx, ty = ny, tw = nw, th = nh,
                            maskFile = maskFile,
                            extraFiles = extraFiles,
                            dynMode = res.dynMode,
                            dynFrames = res.totalFrames
                        )
                        baseline = snapshotJson()
                        pushUndo()
                        undoDepth = undoStack.size - 1
                        flow.snapshots.add(snap)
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
        val cardW = min((swi * 0.90f).toInt(), px(460f))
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
                setColor(0xFFEA580C.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(18f)).apply { marginEnd = px(8f) })
        head.addView(tv("快照", 16f, pal.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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

        if (flow.snapshots.isEmpty()) {
            card.addView(tv("暂无快照（点「采样」拍一张）", 13f, pal.muted).apply {
                setPadding(0, px(14f), 0, px(14f))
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
                    setPadding(0, px(10f), 0, px(10f))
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
                row.addView(thumb, LinearLayout.LayoutParams(px(56f), px(40f)))
                val infoCol = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                infoCol.addView(tv(s.name.takeIf { it.isNotBlank() } ?: s.id, 13.5f, pal.text, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (s.dynMode.isNotBlank()) {
                    val badge = when (s.dynMode) {
                        DynamicSnapshotAnalyzer.MODE_MASK -> "动态·掩码（${s.dynFrames}帧）"
                        DynamicSnapshotAnalyzer.MODE_KEYFRAMES -> "动态·${s.extraFiles.size + 1}关键帧（${s.dynFrames}帧）"
                        else -> ""
                    }
                    if (badge.isNotEmpty()) {
                        infoCol.addView(tv(badge, 10.5f, 0xFFD97706.toInt(), true).apply {
                            setPadding(0, px(2f), 0, 0)
                        })
                    }
                }
                row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = px(10f)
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
                row.addView(pill("预览", pal.choiceFg, pal.choiceBg, pal.choiceStroke) {
                    startPreview(s.id)
                })
                row.addView(pill("编辑", pal.text, pal.btnBg, pal.cardStroke) {
                    removeLib()
                    openSnapshotDetail(s.id)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = px(5f)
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

        val cardW = min((swi * 0.92f).toInt(), px(500f))
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        try {
            wm.addView(root, panelLp())
            libPanel = root
        } catch (t: Throwable) {
            svc.toastX("打开快照列表失败: ${t.message}")
        }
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
                    pushUndo()
                    flow.recordedPaths.removeAll { it.id == rp.id }
                    if (previewPathId == rp.id) previewPathId = null
                    Flow.sanitizeReferences(flow)
                    save()
                    layer?.invalidate()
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

        val cardW = min((swi * 0.92f).toInt(), px(500f))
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
        val cardW = min((swi * 0.93f).toInt(), px(520f))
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
        val cardW = min((swi * 0.91f).toInt(), px(500f))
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
        for ((ai, act) in leadingActions.withIndex()) {
            foot.addView(TextView(svc).apply {
                text = act.label
                textSize = 13f
                setTextColor(pal.dangerFg)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(px(14f), px(9f), px(14f), px(9f))
                background = GradientDrawable().apply {
                    cornerRadius = px(10f).toFloat()
                    setColor(pal.dangerBg)
                    setStroke(px(1.2f).coerceAtLeast(1), pal.dangerStroke)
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

/** 坐标点标记绘制（编辑层与只读布局预览共用）：短名/编号直接居中画在圆内，长名使用高对比带白边胶囊 */
class MarkerArt(private val dp: Float) {
    // 普通点击（+点）：透明内底 + 深夹浅（墨绿夹淡绿）
    private val COL_POINT_DARK = 0xF514532D.toInt()
    private val COL_POINT_LIGHT = 0xFA86EFAC.toInt()
    private val COL_POINT_TEXT = 0xFFDCFCE7.toInt()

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

    /** 统一半径：普通点与快照相对锚点占用完全相同的空间 */
    private fun markerRadius(sel: Boolean): Float = (if (sel) 12.5f else 11.5f) * dp

    /** 把「点1」→「1」或 1~2 字短名提取出来直接画进圆圈中间；长名称返回 null 走外部标签 */
    fun compactCenterLabel(name: String): String? {
        val clean = name.trim()
        val m = POINT_NUM_REGEX.matchEntire(clean)
        if (m != null) return m.groupValues[1]
        return if (clean.length in 1..2) clean else null
    }

    /** 绘制带深色细描边的居中文字，确保全透明背景在深/浅/花底色上均清晰可读 */
    private fun drawOutlinedCenterText(
        c: Canvas,
        s: String,
        cx: Float,
        cy: Float,
        sizeSp: Float,
        fillColor: Int,
        outlineColor: Int
    ) {
        val sz = sizeSp * dp
        textStroke.textSize = sz
        textStroke.strokeWidth = 3.0f * dp
        textStroke.color = outlineColor
        textFill.textSize = sz
        textFill.color = fillColor
        val fm = textFill.fontMetrics
        val by = cy - (fm.ascent + fm.descent) / 2f
        c.drawText(s, cx, by, textStroke)
        c.drawText(s, cx, by, textFill)
    }

    /** 绘制「深夹浅」双层高对比环（外缘深、中芯浅、内缘深） */
    private fun drawContrastRing(c: Canvas, cx: Float, cy: Float, r: Float, darkColor: Int, lightColor: Int) {
        halo.color = darkColor
        halo.strokeWidth = 4.6f * dp
        c.drawCircle(cx, cy, r, halo)
        stroke.color = lightColor
        stroke.strokeWidth = 2.2f * dp
        c.drawCircle(cx, cy, r, stroke)
    }

    fun drawLabel(c: Canvas, s: String, cx: Float, cy: Float, sizeSp: Float, borderColor: Int = 0x80FFFFFF.toInt()) {
        val sz = sizeSp * dp
        textFill.textSize = sz
        textFill.color = Color.WHITE
        val fm = textFill.fontMetrics
        val tw = textFill.measureText(s)
        val padH = 7f * dp
        val padV = 3f * dp
        val halfH = (fm.descent - fm.ascent) / 2f + padV
        pillRect.set(cx - tw / 2f - padH, cy - halfH, cx + tw / 2f + padH, cy + halfH)
        c.drawRoundRect(pillRect, halfH, halfH, pillBg)
        pillBorder.color = borderColor
        pillBorder.strokeWidth = 1f * dp
        c.drawRoundRect(pillRect, halfH, halfH, pillBorder)
        val by = cy - (fm.ascent + fm.descent) / 2f
        c.drawText(s, cx, by, textFill)
    }

    /** 绘制作用于普通「+点」的圆形标记（透明内底 + 墨绿夹淡绿环 + 居中编号，无刻线） */
    private fun drawOrdinaryPoint(c: Canvas, cx: Float, cy: Float, r: Float, centerText: String?, sel: Boolean) {
        if (sel) {
            stroke.color = COL_SELECT
            stroke.strokeWidth = 1.9f * dp
            c.drawCircle(cx, cy, r + 3.4f * dp, stroke)
        }
        drawContrastRing(c, cx, cy, r, COL_POINT_DARK, COL_POINT_LIGHT)
        if (centerText != null) {
            val sz = if (centerText.length == 1) 11f else 9f
            drawOutlinedCenterText(c, centerText, cx, cy, sz, COL_POINT_TEXT, COL_POINT_DARK)
        } else {
            // 极小双色中心点，尽量不遮挡下方目标图标
            fill.color = COL_POINT_DARK
            c.drawCircle(cx, cy, 3.0f * dp, fill)
            fill.color = COL_POINT_LIGHT
            c.drawCircle(cx, cy, 1.8f * dp, fill)
        }
    }

    /** 绘制作用于快照相对锚点的克制型瞄准点（与普通点同半径 + 透明内底 + 暗橙夹橙色环 + 内收短刻线） */
    fun drawAnchorMarker(c: Canvas, cx: Float, cy: Float, name: String, sel: Boolean, h: Float) {
        val centerTxt = compactCenterLabel(name)
        val r = markerRadius(sel)
        // 四向短刻线紧贴圆环内外，总占用空间与普通点完全一致
        val tickInset = when {
            centerTxt == null -> 4.8f
            centerTxt.length >= 2 -> 1.4f
            else -> 3.4f
        }
        val tickIn = r - tickInset * dp
        val tickOut = r + 1.5f * dp

        if (sel) {
            stroke.color = COL_SELECT
            stroke.strokeWidth = 1.9f * dp
            c.drawCircle(cx, cy, r + 3.4f * dp, stroke)
        }
        drawContrastRing(c, cx, cy, r, COL_ANCHOR_DARK, COL_ANCHOR_LIGHT)

        // 四向细准星刻线（暗橙夹橙色，与环一致）
        halo.color = COL_ANCHOR_DARK
        halo.strokeWidth = 3.2f * dp
        c.drawLine(cx - tickOut, cy, cx - tickIn, cy, halo)
        c.drawLine(cx + tickIn, cy, cx + tickOut, cy, halo)
        c.drawLine(cx, cy - tickOut, cx, cy - tickIn, halo)
        c.drawLine(cx, cy + tickIn, cx, cy + tickOut, halo)
        stroke.color = COL_ANCHOR_LIGHT
        stroke.strokeWidth = 1.35f * dp
        c.drawLine(cx - tickOut, cy, cx - tickIn, cy, stroke)
        c.drawLine(cx + tickIn, cy, cx + tickOut, cy, stroke)
        c.drawLine(cx, cy - tickOut, cx, cy - tickIn, stroke)
        c.drawLine(cx, cy + tickIn, cx, cy + tickOut, stroke)

        if (centerTxt != null) {
            val sz = if (centerTxt.length == 1) 10.5f else 8.8f
            drawOutlinedCenterText(c, centerTxt, cx, cy, sz, COL_ANCHOR_TEXT, COL_ANCHOR_DARK)
        } else {
            fill.color = COL_ANCHOR_DARK
            c.drawCircle(cx, cy, 3.2f * dp, fill)
            fill.color = COL_ANCHOR_LIGHT
            c.drawCircle(cx, cy, 2.0f * dp, fill)
            drawLabel(c, name, cx, (cy + r + 14f * dp).coerceAtMost(h - 10f * dp), 10.5f, 0xCCFB923C.toInt())
        }
    }

    /** 绘制干脆利落的四角 L 型取景折角（无笨重大圆球） */
    fun drawCornerBrackets(c: Canvas, l: Float, t: Float, r: Float, b: Float, armLen: Float, color: Int) {
        val len = armLen.coerceAtMost(min(r - l, b - t) / 2.2f).coerceAtLeast(5f * dp)
        fun pass(p: Paint) {
            // 左上
            c.drawLine(l, t, l + len, t, p); c.drawLine(l, t, l, t + len, p)
            // 右上
            c.drawLine(r - len, t, r, t, p); c.drawLine(r, t, r, t + len, p)
            // 左下
            c.drawLine(l, b - len, l, b, p); c.drawLine(l, b, l + len, b, p)
            // 右下
            c.drawLine(r - len, b, r, b, p); c.drawLine(r, b - len, r, b, p)
        }
        halo.color = 0xEE0B1118.toInt()
        halo.strokeWidth = 5.6f * dp
        pass(halo)
        stroke.color = color
        stroke.strokeWidth = 3.2f * dp
        pass(stroke)
    }

    fun drawAll(c: Canvas, flow: Flow, selectedPointId: String?, w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        for (p in flow.points) {
            val cx = p.x * w
            val cy = p.y * h
            val sel = p.id == selectedPointId
            val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
            val centerTxt = compactCenterLabel(nm)
            val r = markerRadius(sel)
            drawOrdinaryPoint(c, cx, cy, r, centerTxt, sel)
            if (centerTxt == null) {
                drawLabel(c, nm, cx, (cy + r + 14f * dp).coerceAtMost(h - 10f * dp), 10.5f, 0xCC86EFAC.toInt())
            }
        }
    }
}

/**
 * 只读布局预览层 + 运行时可视化：
 *  - 常显：绝对坐标点、各快照拍摄框（黑虚线+中心十字）、相对锚点（橙圈+黄连线）
 *  - 运行时特效（各 0.1s）：点击位置高亮圈、识别命中绿色虚线框、未命中在查找范围中心打红 X
 *  - 眼睛睁着时运行也不隐藏；标记/特效矩形通过 maskedRects() 从模板查找中剔除，避免干扰识别
 */
class LayoutPreviewView(private val svc: ClickFlowService, private val flow: Flow) : View(svc) {
    private val dp = resources.displayMetrics.density
    private val art = MarkerArt(resources.displayMetrics.density)
    private val loc = IntArray(2)
    private val lock = Any()
    private val taps = ArrayList<TapFlash>()
    private val locates = ArrayList<LocateFlash>()
    private data class TapFlash(val x: Float, val y: Float, val at: Long)
    private data class LocateFlash(val found: Boolean, val l: Float, val t: Float, val r: Float, val b: Float, val at: Long, val frameSeq: Int)

    private val dashedHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xDD0B1118.toInt()
        strokeWidth = 2.6f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 1.7f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val linkHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeWidth = 3f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val link = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFACC15.toInt()
        strokeWidth = 1.5f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val tapFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x44FACC15
    }
    private val tapHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeWidth = 4.6f * dp
    }
    private val tapStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFACC15.toInt()
        strokeWidth = 2.4f * dp
    }
    private val tapDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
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

    fun flashTap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        synchronized(lock) { taps.add(TapFlash(x, y, now)) }
        invalidate()
        postDelayed({ invalidate() }, 130)
    }

    fun flashLocate(found: Boolean, left: Int, top: Int, w: Int, h: Int, roi: Rect, frameSeq: Int) {
        val now = SystemClock.uptimeMillis()
        val f = if (found) {
            LocateFlash(true, left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat(), now, frameSeq)
        } else {
            val cx = roi.exactCenterX(); val cy = roi.exactCenterY()
            LocateFlash(false, cx, cy, cx, cy, now, frameSeq)
        }
        synchronized(lock) {
            // 同一帧上的多次比对结果归为一组：清掉上一帧的，全部刷新为“现在”一起显示
            locates.removeAll { it.frameSeq != frameSeq || now - it.at >= 100L }
            for (i in locates.indices) locates[i] = locates[i].copy(at = now)
            locates.add(f)
        }
        invalidate()
        postDelayed({ invalidate() }, 130)
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        val (sw, sh) = svc.displaySize()
        val w = sw.toFloat(); val h = sh.toFloat()
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        for (s in flow.snapshots) {
            val l = s.tx * w; val t = s.ty * h
            val r = l + s.tw * w; val b = t + s.th * h
            canvas.drawRect(l, t, r, b, dashedHalo)
            canvas.drawRect(l, t, r, b, dashed)
            val cx = (l + r) / 2f; val cy = (t + b) / 2f
            val arm = 7f * dp
            canvas.drawLine(cx - arm, cy, cx + arm, cy, crossHalo)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, crossHalo)
            canvas.drawLine(cx - arm, cy, cx + arm, cy, cross)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, cross)
        }
        art.drawAll(canvas, flow, null, w, h)
        for (s in flow.snapshots) {
            val cx = (s.tx + s.tw / 2f) * w; val cy = (s.ty + s.th / 2f) * h
            for (rp in s.rels) {
                val x = cx + rp.dx; val y = cy + rp.dy
                canvas.drawLine(x, y, cx, cy, linkHalo)
                canvas.drawLine(x, y, cx, cy, link)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                art.drawAnchorMarker(canvas, x, y, nm, false, h)
            }
        }
        val now = SystemClock.uptimeMillis()
        val tapList: List<TapFlash>
        val locList: List<LocateFlash>
        synchronized(lock) {
            taps.removeAll { now - it.at >= 100L }
            locates.removeAll { now - it.at >= 100L }
            tapList = taps.toList()
            locList = locates.toList()
        }
        for (t in tapList) {
            canvas.drawCircle(t.x, t.y, 17f * dp, tapFill)
            canvas.drawCircle(t.x, t.y, 17f * dp, tapHalo)
            canvas.drawCircle(t.x, t.y, 17f * dp, tapStroke)
            canvas.drawCircle(t.x, t.y, 3.2f * dp, tapDot)
        }
        for (e in locList) {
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
        canvas.restore()
    }

    private fun addRect(out: MutableList<Rect>, l: Float, t: Float, r: Float, b: Float) {
        val li = Math.floor(l.toDouble()).toInt()
        val ti = Math.floor(t.toDouble()).toInt()
        val ri = Math.ceil(r.toDouble()).toInt()
        val bi = Math.ceil(b.toDouble()).toInt()
        if (ri > li && bi > ti) out.add(Rect(li, ti, ri, bi))
    }

    /** 预览层上会被截进屏幕的标记/特效矩形（模板查找时剔除这些像素） */
    fun maskedRects(): List<Rect> {
        val (sw, sh) = svc.displaySize()
        val w = sw.toFloat(); val h = sh.toFloat()
        val out = ArrayList<Rect>()
        for (p in flow.points) {
            val cx = p.x * w; val cy = p.y * h
            addRect(out, cx - 18f * dp, cy - 18f * dp, cx + 18f * dp, cy + 18f * dp)
            val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
            val half = (nm.length.coerceAtLeast(1) * 6.5f + 6f) * dp
            addRect(out, cx - half, cy + 10f * dp, cx + half, cy + 34f * dp)
        }
        for (s in flow.snapshots) {
            val l = s.tx * w; val t = s.ty * h
            val r = l + s.tw * w; val b = t + s.th * h
            val th = 4f * dp
            addRect(out, l - 2f * dp, t - 2f * dp, r + 2f * dp, t + th)
            addRect(out, l - 2f * dp, b - th, r + 2f * dp, b + 2f * dp)
            addRect(out, l - 2f * dp, t - 2f * dp, l + th, b + 2f * dp)
            addRect(out, r - th, t - 2f * dp, r + 2f * dp, b + 2f * dp)
            val cx = (l + r) / 2f; val cy = (t + b) / 2f
            addRect(out, cx - 10f * dp, cy - 10f * dp, cx + 10f * dp, cy + 10f * dp)
            val acx = (s.tx + s.tw / 2f) * w; val acy = (s.ty + s.th / 2f) * h
            for (rp in s.rels) {
                val x = acx + rp.dx; val y = acy + rp.dy
                addRect(out, x - 23f * dp, y - 23f * dp, x + 23f * dp, y + 23f * dp)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                val half = (nm.length.coerceAtLeast(1) * 6.5f + 6f) * dp
                addRect(out, x - half, y + 10f * dp, x + half, y + 34f * dp)
                val dx = acx - x; val dy = acy - y
                val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (len > 1f) {
                    val steps = (len / (12f * dp)).toInt().coerceAtLeast(1)
                    for (i in 0..steps) {
                        val f = i.toFloat() / steps
                        val px = x + dx * f; val py = y + dy * f
                        addRect(out, px - 3f * dp, py - 3f * dp, px + 3f * dp, py + 3f * dp)
                    }
                }
            }
        }
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            taps.removeAll { now - it.at >= 100L }
            for (t in taps) addRect(out, t.x - 18f * dp, t.y - 18f * dp, t.x + 18f * dp, t.y + 18f * dp)
            locates.removeAll { now - it.at >= 100L }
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

/** 全屏透明画布：拖动坐标点 / 调整临时采样框 / 快照可视化编辑 */
class EditLayerView(
    private val svc: ClickFlowService,
    private val overlay: EditOverlay
) : View(svc) {

    var selectedPointId: String? = null
    var selectedRelId: String? = null
    private val dp = resources.displayMetrics.density
    private var mode = 0        // 0无 1移采样框 2缩采样框 3拖坐标点 4移检测框 5缩检测框 6拖相对锚点
    private var downX = 0f
    private var downY = 0f
    private var sL0 = 0f; private var sT0 = 0f; private var sR0 = 0f; private var sB0 = 0f
    private var pX0 = 0f; private var pY0 = 0f
    private var rL0 = 0f; private var rT0 = 0f; private var rR0 = 0f; private var rB0 = 0f
    private var relDownX = 0f; private var relDownY = 0f
    private var pointWasSelected = false
    private var relWasSelected = false
    private var moved = false
    private var fwdTracking = false
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var fwdMoved = false
    private var fwdClearedSelection = false
    private val fwdSamples = ArrayList<ClickFlowService.TouchSample>(64)
    private val fwdDrawPath = Path()
    private val fwdTrailHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xAA0B1118.toInt()
        strokeWidth = 4.6f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fwdTrailLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xD860A5FA.toInt()
        strokeWidth = 2.4f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val fwdDotHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xBB0B1118.toInt()
    }
    private val fwdDotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xEE3B82F6.toInt()
    }
    private val recDrawPath = Path()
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
    private val linkHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeWidth = 3f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFACC15.toInt()
        strokeWidth = 1.5f * dp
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

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        val (sw, sh) = svc.displaySize()
        val w = sw.toFloat(); val h = sh.toFloat()
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val snap = overlay.previewSnapshot()
        if (snap != null) drawSnapshotPreview(canvas, snap, w, h)
        art.drawAll(canvas, overlay.flow, selectedPointId, w, h)
        if (snap != null) drawRelAnchors(canvas, snap, w, h)
        if (overlay.tempSampleActive) {
            val r = overlay.sampleRect
            val l = r.left * w; val t = r.top * h; val rr = r.right * w; val b = r.bottom * h
            canvas.drawRect(l, t, rr, b, frameFill)
            canvas.drawRect(l, t, rr, b, frameHalo)
            canvas.drawRect(l, t, rr, b, framePaint)
            art.drawCornerBrackets(canvas, l, t, rr, b, 18f * dp, 0xFFFB923C.toInt())
            art.drawLabel(
                canvas, "采样",
                (l + 28f * dp).coerceAtMost(w - 28f * dp),
                (t + 16f * dp).coerceAtMost(b - 12f * dp),
                10.5f,
                0xCCFB923C.toInt()
            )
        }
        overlay.activePreviewPath()?.let { rp -> drawRecordedPath(canvas, rp, w, h) }
        if (fwdTracking && fwdMoved && fwdSamples.size >= 2) {
            fwdDrawPath.rewind()
            fwdDrawPath.moveTo(fwdSamples[0].x, fwdSamples[0].y)
            for (k in 1 until fwdSamples.size) {
                fwdDrawPath.lineTo(fwdSamples[k].x, fwdSamples[k].y)
            }
            val isRec = overlay.recordPathMode
            canvas.drawPath(fwdDrawPath, if (isRec) recTrailHalo else fwdTrailHalo)
            canvas.drawPath(fwdDrawPath, if (isRec) recTrailLine else fwdTrailLine)
            val tail = fwdSamples.last()
            canvas.drawCircle(fwdSamples[0].x, fwdSamples[0].y, (if (isRec) 7f else 6f) * dp, fwdDotHalo)
            canvas.drawCircle(fwdSamples[0].x, fwdSamples[0].y, (if (isRec) 5f else 4f) * dp, if (isRec) recStartFill else fwdDotFill)
            canvas.drawCircle(tail.x, tail.y, 10f * dp, fwdDotHalo)
            canvas.drawCircle(tail.x, tail.y, 7.5f * dp, if (isRec) recEndFill else fwdDotFill)
        }
        canvas.restore()
    }

    private fun drawRecordedPath(c: Canvas, rp: RecordedPath, w: Float, h: Float) {
        if (rp.samples.size < 2) return
        recDrawPath.rewind()
        val s0 = rp.samples[0]
        recDrawPath.moveTo(s0.x * w, s0.y * h)
        for (i in 1 until rp.samples.size) {
            val s = rp.samples[i]
            recDrawPath.lineTo(s.x * w, s.y * h)
        }
        c.drawPath(recDrawPath, recTrailHalo)
        c.drawPath(recDrawPath, recTrailLine)
        val end = rp.samples.last()
        c.drawCircle(s0.x * w, s0.y * h, 7f * dp, fwdDotHalo)
        c.drawCircle(s0.x * w, s0.y * h, 5f * dp, recStartFill)
        c.drawCircle(end.x * w, end.y * h, 10f * dp, fwdDotHalo)
        c.drawCircle(end.x * w, end.y * h, 7.5f * dp, recEndFill)
        val label = if (rp.id.isBlank()) "待保存 · ${rp.totalDurationMs()}ms" else "${rp.name} · ${rp.totalDurationMs()}ms"
        art.drawLabel(
            c, label,
            (s0.x * w).coerceIn(56f * dp, (w - 56f * dp).coerceAtLeast(56f * dp)),
            (s0.y * h - 18f * dp).coerceAtLeast(24f * dp),
            10.5f,
            0xEE10B981.toInt()
        )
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

    /** 相对锚点：带暗晕黄连线 + 高对比橙色瞄准镜（短名直接居中画在圈内） */
    private fun drawRelAnchors(c: Canvas, snap: Snapshot, w: Float, h: Float) {
        val cx = (snap.tx + snap.tw / 2f) * w
        val cy = (snap.ty + snap.th / 2f) * h
        for (rp in snap.rels) {
            c.drawLine(cx + rp.dx, cy + rp.dy, cx, cy, linkHalo)
            c.drawLine(cx + rp.dx, cy + rp.dy, cx, cy, linkPaint)
        }
        for (rp in snap.rels) {
            val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
            art.drawAnchorMarker(c, cx + rp.dx, cy + rp.dy, nm, rp.id == selectedRelId, h)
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

    private fun refPx(ref: String, w: Float, h: Float): Pair<Float, Float>? {
        PointRefs.parseAbs(ref)?.let { id ->
            val p = overlay.flow.points.firstOrNull { it.id == id } ?: return null
            return p.x * w to p.y * h
        }
        val rel = PointRefs.parseRel(ref) ?: return null
        val owner = overlay.flow.snapshots.firstOrNull { it.id == rel.first } ?: return null
        val rp = owner.rel(rel.second) ?: return null
        return ((owner.tx + owner.tw / 2f) * w + rp.dx) to ((owner.ty + owner.th / 2f) * h + rp.dy)
    }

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
                    return true
                }
                if (overlay.recordPathMode) {
                    if (selectedPointId != null || selectedRelId != null) {
                        selectedPointId = null
                        selectedRelId = null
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
                val hadSelection = selectedPointId != null || selectedRelId != null
                if (hadSelection) {
                    selectedPointId = null
                    selectedRelId = null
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
                    if (fwdMoved) invalidate()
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
