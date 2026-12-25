package com.clickflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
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

    /** 正在画布上可视化的快照 id；非空时处于「取消 / 保存」态 */
    private var previewId: String? = null
    private var previewBaseJson: String? = null
    private var previewUndoDepth = 0
    private var previewBmp: Bitmap? = null

    fun previewSnapshot(): Snapshot? = previewId?.let { id -> flow.snapshots.firstOrNull { it.id == id } }
    fun previewBitmap(): Bitmap? = previewBmp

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
        deleteBtn = null
        undoBtn = null
        redoBtn = null
        layerHidden = false
        capturing = false
        tempSampleActive = false
        deleteMode = false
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
        deleteBtn = null
        undoBtn = null
        redoBtn = null
        layerHidden = false
        capturing = false
        tempSampleActive = false
        deleteMode = false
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
            val t = BarUi.textItem(svc, label, hPadDp = 8, vPadDp = 8, onTap = onTap)
            content.addView(t, wwc)
            return t
        }
        btn("+点") { onAddPoint() }
        actionBtn1 = btn("采样") { startSampling() }
        actionBtn2 = btn("快照") { openSnapshotList() }
        deleteBtn = btn("删除") { toggleDeleteMode() }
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
        btn("存档") { saveArchive() }
        btn("流程") {
            save()
            hide(restoreMainBar = false)
            svc.openProgrammingFromEdit(anchorX, anchorY, anchorCenterX)
        }
        btn("返回") { hide() }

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

    /** 中间两个动作键始终只有两个，按状态切换：采样/快照 ↔ 取消/拍摄 ↔ 取消/保存 */
    private fun refreshToolbar() {
        when {
            tempSampleActive -> {
                setAction(actionBtn1, "取消") { cancelSampling() }
                setAction(actionBtn2, "拍摄") { doCapture() }
            }
            previewId != null -> {
                setAction(actionBtn1, "取消") { exitPreview(false) }
                setAction(actionBtn2, "保存") { exitPreview(true) }
            }
            else -> {
                setAction(actionBtn1, "采样") { startSampling() }
                setAction(actionBtn2, "快照") { openSnapshotList() }
            }
        }
        val db = deleteBtn
        if (db != null) {
            if (deleteMode) {
                db.setTextColor(0xFFFF3B30.toInt())
                db.setShadowLayer(8f * svc.resources.displayMetrics.density, 0f, 0f, 0xFFFF3B30.toInt())
            } else {
                db.setTextColor(BarUi.TEXT)
                db.setShadowLayer(0f, 0f, 0f, 0)
            }
        }
    }

    private fun toggleDeleteMode() {
        deleteMode = !deleteMode
        if (deleteMode) tempSampleActive = false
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
        if (snapId == null) return
        val file = flow.snapshots.firstOrNull { it.id == snapId }?.file ?: ""
        previewBmp = if (file.isEmpty()) null else store.loadSnapshot(file)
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
                ActionSpec("删除", 0xFFD92D20.toInt(), 0xFFFFE9E7.toInt()) { _ ->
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
                            threshold = 0.85f,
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
    private fun removeDetail() { removeView(detailPanel); detailPanel = null }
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

    private fun openPointPicker(title: String, excludeSnap: String? = null, onPick: (String) -> Unit) {
        removePicker()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val opts = PointRefs.allPoints(flow).filter { opt ->
            val rel = PointRefs.parseRel(opt.ref)
            excludeSnap == null || rel == null || rel.first != excludeSnap
        }
        val root = FrameLayout(svc).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { removePicker() }
        }
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(16f).toFloat()
                setColor(Color.WHITE)
            }
            setPadding(px(14f), px(12f), px(14f), px(10f))
            isClickable = true
            setOnClickListener { }
        }
        val tv = TextView(svc).apply {
            text = title
            textSize = 15f
            setTextColor(0xFF14181F.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            setPadding(0, 0, 0, px(6f))
        }
        card.addView(tv)
        if (opts.isEmpty()) {
            card.addView(TextView(svc).apply {
                text = "暂无可用坐标点（回编辑层用「取点」创建）"
                textSize = 13f
                setTextColor(0xFF5C6675.toInt())
                setPadding(0, px(8f), 0, px(8f))
            })
        } else {
            val list = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
            for (o in opts) {
                list.addView(TextView(svc).apply {
                    text = o.label
                    textSize = 13.5f
                    setTextColor(0xFF16224A.toInt())
                    setPadding(px(10f), px(10f), px(10f), px(10f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(9f).toFloat()
                        setColor(0xFFE8EEFF.toInt())
                    }
                    setOnClickListener {
                        val cb = pickerCallback
                        removePicker()
                        cb?.invoke(o.ref)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(6f)
                })
            }
            val sc = ScrollView(svc).apply { isFillViewport = false; addView(list) }
            val h = if (opts.size > 6) (svc.displaySize().second * 0.42f).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
            card.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        }
        val cardW = (svc.resources.displayMetrics.widthPixels * 0.86f).toInt()
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = px(96f)
        })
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
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (_, shi) = svc.displaySize()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { removeLib() }
        }
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(Color.WHITE)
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
        }
        head.addView(tv("快照", 16f, 0xFF14181F.toInt(), true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv("✕", 17f, 0xFF5C6675.toInt()).apply {
            setPadding(px(12f), px(4f), px(2f), px(8f))
            setOnClickListener { removeLib() }
        })
        card.addView(head)

        if (flow.snapshots.isEmpty()) {
            card.addView(tv("暂无快照（点「采样」拍一张）", 13f, 0xFF5C6675.toInt()).apply {
                setPadding(0, px(12f), 0, px(12f))
            })
        } else {
            val list = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
            for (s in flow.snapshots.toList()) {
                if (list.childCount > 0) {
                    list.addView(View(svc).apply { setBackgroundColor(0xFFE7EAF0.toInt()) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
                }
                val row = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(9f), 0, px(9f))
                }
                val thumb = ImageView(svc).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = px(6f).toFloat()
                        setColor(0xFFF2F4F7.toInt())
                    }
                    setPadding(px(2f), px(2f), px(2f), px(2f))
                    store.loadSnapshot(s.file)?.let { setImageBitmap(it) }
                }
                row.addView(thumb, LinearLayout.LayoutParams(px(56f), px(40f)))
                row.addView(tv(s.name.takeIf { it.isNotBlank() } ?: s.id, 13.5f, 0xFF14181F.toInt(), true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = px(10f)
                })
                fun pill(label: String, fg: Int, bg: Int, onTap: () -> Unit): TextView =
                    tv(label, 11.5f, fg, true).apply {
                        setPadding(px(9f), px(6f), px(9f), px(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = px(8f).toFloat()
                            setColor(bg)
                        }
                        setOnClickListener { onTap() }
                    }
                row.addView(pill("预览", 0xFF2F6BFF.toInt(), 0xFFE8EEFF.toInt()) {
                    startPreview(s.id)
                })
                row.addView(pill("编辑", 0xFF1B2430.toInt(), 0xFFF2F4F7.toInt()) {
                    removeLib()
                    openSnapshotDetail(s.id)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = px(5f)
                })
                row.addView(pill("删除", 0xFFD92D20.toInt(), 0xFFFFE9E7.toInt()) {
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
            val sc = ScrollView(svc).apply { isFillViewport = false; addView(list) }
            val h = if (flow.snapshots.size > 4) (shi * 0.45f).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
            card.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply {
                topMargin = px(6f)
            })
        }
        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(10f), 0, 0)
        }
        foot.addView(tv("关闭", 13f, 0xFF1B2430.toInt(), true).apply {
            setPadding(px(18f), px(8f), px(18f), px(8f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(0xFFF2F4F7.toInt())
            }
            setOnClickListener { removeLib() }
        })
        card.addView(foot)

        val cardW = (svc.resources.displayMetrics.widthPixels * 0.9f).toInt()
        root.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = px(72f)
        })
        try {
            wm.addView(root, panelLp())
            libPanel = root
        } catch (t: Throwable) {
            svc.toastX("打开快照列表失败: ${t.message}")
        }
    }

    private fun openSnapshotDetail(snapId: String) {
        val orig = flow.snapshots.firstOrNull { it.id == snapId } ?: return
        closeInputDialog()
        removePicker(); removeDetail(); removeLib()
        val work = orig.copy()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (swi, shi) = svc.displaySize()
        val sw = swi.toFloat()
        val sh = shi.toFloat()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
        }
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(Color.WHITE)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        val scroll = ScrollView(svc).apply { isFillViewport = false }
        scroll.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cardW = (svc.resources.displayMetrics.widthPixels * 0.93f).toInt()
        val cardH = (shi * 0.52f).toInt()
        root.addView(scroll, FrameLayout.LayoutParams(cardW, cardH, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = px(28f)
        })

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
            setTextColor(0xFF14181F.toInt())
            inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            background = GradientDrawable().apply {
                cornerRadius = px(8f).toFloat()
                setColor(0xFFF2F4F7.toInt())
                setStroke(px(1f).coerceAtLeast(1), 0xFFDCE1E8.toInt())
            }
            setPadding(px(8f), px(8f), px(8f), px(8f))
        }
        fun row4(labels: List<String>, values: List<String>): List<EditText> {
            val row = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
            val eds = ArrayList<EditText>(4)
            for (k in labels.indices) {
                val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv(labels[k], 10.5f, 0xFF6B7280.toInt()).apply { setPadding(px(2f), 0, 0, px(2f)) })
                val et = makeEdit(values[k], false)
                col.addView(et)
                eds.add(et)
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (k > 0) marginStart = px(6f)
                })
            }
            card.addView(row)
            return eds
        }

        // 标题行
        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv("快照设置", 16f, 0xFF14181F.toInt(), true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv("✕", 17f, 0xFF5C6675.toInt()).apply {
            setPadding(px(12f), px(4f), px(2f), px(8f))
            setOnClickListener { removeDetail() }
        })
        card.addView(head)

        card.addView(tv("名称", 11.5f, 0xFF5C6675.toInt()).apply { setPadding(0, px(10f), 0, px(3f)) })
        val nameEt = EditText(svc).apply {
            setText(work.name)
            textSize = 14f
            setSingleLine(true)
            setTextColor(0xFF14181F.toInt())
            inputType = InputType.TYPE_CLASS_TEXT
            background = GradientDrawable().apply {
                cornerRadius = px(8f).toFloat()
                setColor(0xFFF2F4F7.toInt())
                setStroke(px(1f).coerceAtLeast(1), 0xFFDCE1E8.toInt())
            }
            setPadding(px(10f), px(8f), px(10f), px(8f))
        }
        card.addView(nameEt)

        card.addView(tv("阈值（0.50 ~ 1.00）", 11.5f, 0xFF5C6675.toInt()).apply { setPadding(0, px(8f), 0, px(3f)) })
        val thrEt = makeEdit(String.format(Locale.US, "%.2f", work.threshold), true)
        card.addView(thrEt)

        card.addView(tv("查找范围", 12.5f, 0xFF374151.toInt(), true).apply { setPadding(0, px(12f), 0, px(2f)) })
        val swRoi = Switch(svc).apply {
            text = "绑定两点（关闭 = 定死在拍快照时的框）"
            textSize = 12.5f
            setTextColor(0xFF14181F.toInt())
            isChecked = work.roiBound
            setPadding(0, px(4f), 0, px(2f))
        }
        card.addView(swRoi)

        val fixX = Math.round(work.rx * sw).coerceIn(0, swi - 1)
        val fixY = Math.round(work.ry * sh).coerceIn(0, shi - 1)
        val fixW = Math.round(work.rw * sw).coerceAtMost(swi - fixX)
        val fixH = Math.round(work.rh * sh).coerceAtMost(shi - fixY)
        val fixVals = listOf(fixX, fixY, fixW, fixH).map { it.toString() }
        val eFix = row4(listOf("X", "Y", "宽", "高"), fixVals)

        fun bindText(isA: Boolean): String =
            "点 ${if (isA) "A" else "B"}：" + PointRefs.displayName(flow, if (isA) work.roiA else work.roiB)
        fun selectRow(t: String): TextView = tv(t, 13f, 0xFF16224A.toInt(), true).apply {
            setPadding(px(10f), px(9f), px(10f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(0xFFE8EEFF.toInt())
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
        card.addView(btnA, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(6f)
        })
        card.addView(btnB, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(6f)
        })

        card.addView(tv("相对坐标点（偏移 = 相对快照中心的 px）", 12.5f, 0xFF374151.toInt(), true).apply {
            setPadding(0, px(12f), 0, px(2f))
        })
        val relList = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        card.addView(relList)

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
                relList.addView(tv("暂无相对坐标点", 12f, 0xFF98A2B3.toInt()).apply { setPadding(0, px(6f), 0, px(6f)) })
                return@lbl
            }
            for (rp in orig.rels.toList()) {
                val row = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(7f), 0, px(7f))
                }
                val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv(rp.name.takeIf { it.isNotBlank() } ?: rp.id, 13f, 0xFF14181F.toInt(), true))
                col.addView(tv("偏移 (${fmtNum(rp.dx)}, ${fmtNum(rp.dy)}) px", 11.5f, 0xFF5C6675.toInt()).apply {
                    setPadding(0, px(2f), 0, 0)
                })
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                fun pillBtn(label: String, fg: Int, bg: Int, onTap: () -> Unit): TextView =
                    tv(label, 12f, fg, true).apply {
                        setPadding(px(9f), px(6f), px(9f), px(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = px(8f).toFloat()
                            setColor(bg)
                        }
                        setOnClickListener { onTap() }
                    }
                row.addView(pillBtn("编辑", 0xFF1B2430.toInt(), 0xFFF2F4F7.toInt()) { openRelDialog(rp) })
                row.addView(pillBtn("删除", 0xFFD92D20.toInt(), 0xFFFFE9E7.toInt()) {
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
        card.addView(tv("＋ 添加相对坐标点", 12.5f, 0xFF2F6BFF.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(9f), 0, px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(0xFFE8EEFF.toInt())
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

        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(14f), 0, 0)
        }
        foot.addView(tv("关闭", 13f, 0xFF1B2430.toInt(), true).apply {
            setPadding(px(16f), px(9f), px(16f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(0xFFF2F4F7.toInt())
            }
            setOnClickListener { removeDetail() }
        })
        foot.addView(tv("保存", 13f, Color.WHITE, true).apply {
            setPadding(px(18f), px(9f), px(18f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(BarUi.ACCENT)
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
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()

        val root = FrameLayout(svc).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { closeInputDialog() }
        }
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(Color.WHITE)
            }
            setPadding(px(16f), px(14f), px(16f), px(12f))
            isClickable = true
            setOnClickListener { }
        }
        root.addView(card, FrameLayout.LayoutParams((svc.resources.displayMetrics.widthPixels * 0.9f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = px(64f)
        })

        card.addView(TextView(svc).apply {
            text = title
            textSize = 16f
            setTextColor(0xFF14181F.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        })
        if (!message.isNullOrBlank()) {
            card.addView(TextView(svc).apply {
                text = message
                textSize = 11.5f
                setTextColor(0xFF5C6675.toInt())
                setLineSpacing(px(3f).toFloat(), 1f)
                setPadding(0, px(6f), 0, px(8f))
            })
        }
        if (!previewFile.isNullOrBlank()) {
            val bmp = store.loadSnapshot(previewFile)
            if (bmp != null) {
                card.addView(ImageView(svc).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bmp)
                    background = GradientDrawable().apply {
                        cornerRadius = px(10f).toFloat()
                        setColor(0xFFF2F4F7.toInt())
                    }
                    setPadding(px(4f), px(4f), px(4f), px(4f))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(150f)).apply {
                    topMargin = px(10f)
                })
            }
        }

        val edits = ArrayList<EditText>()
        var i = 0
        while (i < fields.size) {
            val row = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(4f), 0, 0)
            }
            for (col in 0 until columns) {
                if (i >= fields.size) break
                val f = fields[i]
                val colBox = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                colBox.addView(TextView(svc).apply {
                    text = f.label
                    textSize = 11.5f
                    setTextColor(0xFF5C6675.toInt())
                    includeFontPadding = false
                    setPadding(px(2f), 0, 0, px(3f))
                })
                val et = EditText(svc).apply {
                    setText(f.value)
                    textSize = 14f
                    setTextColor(0xFF14181F.toInt())
                    setSingleLine(true)
                    inputType = when {
                        f.decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        f.numeric -> InputType.TYPE_CLASS_NUMBER
                        else -> InputType.TYPE_CLASS_TEXT
                    }
                    background = GradientDrawable().apply {
                        cornerRadius = px(9f).toFloat()
                        setColor(0xFFF2F4F7.toInt())
                        setStroke(px(1f).coerceAtLeast(1), 0xFFDCE1E8.toInt())
                    }
                    setPadding(px(10f), px(9f), px(10f), px(9f))
                    setSelection(text.length)
                }
                edits.add(et)
                colBox.addView(et)
                row.addView(colBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (col > 0) marginStart = px(10f)
                })
                i++
            }
            card.addView(row)
        }

        if (choices.isNotEmpty()) {
            card.addView(TextView(svc).apply {
                text = "或覆盖已有存档"
                textSize = 11.5f
                setTextColor(0xFF5C6675.toInt())
                includeFontPadding = false
                setPadding(px(2f), px(12f), 0, px(4f))
            })
            for ((label, action) in choices) {
                card.addView(TextView(svc).apply {
                    text = label
                    textSize = 13f
                    setTextColor(0xFF16224A.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(px(12f), px(9f), px(12f), px(9f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(10f).toFloat()
                        setColor(0xFFE8EEFF.toInt())
                    }
                    setOnClickListener {
                        if (action()) closeInputDialog()
                    }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(6f)
                })
            }
        }

        val foot = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(14f), 0, 0)
        }
        for ((ai, act) in leadingActions.withIndex()) {
            foot.addView(TextView(svc).apply {
                text = act.label
                textSize = 13f
                setTextColor(act.fg)
                gravity = Gravity.CENTER
                setPadding(px(14f), px(9f), px(14f), px(9f))
                background = GradientDrawable().apply {
                    cornerRadius = px(10f).toFloat()
                    setColor(act.bg)
                }
                setOnClickListener {
                    val vals = edits.map { it.text.toString() }
                    act.onTap(vals)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (ai > 0) marginStart = px(6f)
            })
        }
        foot.addView(TextView(svc).apply {
            text = "取消"
            textSize = 13f
            setTextColor(0xFF1B2430.toInt())
            gravity = Gravity.CENTER
            setPadding(px(16f), px(9f), px(16f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(0xFFF2F4F7.toInt())
            }
            setOnClickListener { closeInputDialog() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (leadingActions.isNotEmpty()) marginStart = px(6f)
        })
        foot.addView(TextView(svc).apply {
            text = "保存"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(18f), px(9f), px(18f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(BarUi.ACCENT)
            }
            setOnClickListener {
                val vals = edits.map { it.text.toString() }
                if (onSave(vals)) closeInputDialog()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(6f)
        })
        card.addView(foot)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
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

/** 坐标点标记绘制（编辑层与只读布局预览共用） */
class MarkerArt(private val dp: Float) {
    private val COL_POINT = 0xFF3BE08E.toInt()
    private val CORE = 1.6f
    private val HALO_EXTRA = 1.6f

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val textStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    fun drawLabel(c: Canvas, s: String, cx: Float, cy: Float, sizeSp: Float) {
        val sz = sizeSp * dp
        textFill.textSize = sz
        textStroke.textSize = sz
        textStroke.color = 0xE60B1118.toInt()
        textStroke.strokeWidth = sz * 0.30f
        textFill.color = Color.WHITE
        val fm = textFill.fontMetrics
        val by = cy - (fm.ascent + fm.descent) / 2f
        c.drawText(s, cx, cy, textStroke)
        c.drawText(s, cx, cy, textFill)
    }

    fun drawAll(c: Canvas, flow: Flow, selectedPointId: String?, w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        for (p in flow.points) {
            val cx = p.x * w
            val cy = p.y * h
            val sel = p.id == selectedPointId
            val r = (if (sel) 13.5f else 11.5f) * dp
            fill.color = withAlpha(COL_POINT, if (sel) 0x55 else 0x24)
            c.drawCircle(cx, cy, r, fill)
            halo.color = 0xCC0B1118.toInt()
            halo.strokeWidth = (CORE + HALO_EXTRA) * dp
            c.drawCircle(cx, cy, r, halo)
            stroke.color = COL_POINT
            stroke.strokeWidth = (if (sel) 2f else CORE) * dp
            c.drawCircle(cx, cy, r, stroke)
            fill.color = COL_POINT
            c.drawCircle(cx, cy, 2.4f * dp, fill)
            val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
            drawLabel(c, nm, cx, (cy + r + 15f * dp).coerceAtMost(h - 8f * dp), 11.5f)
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

    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF000000.toInt()
        strokeWidth = 1f * dp
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 3f * dp), 0f)
    }
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF000000.toInt()
        strokeWidth = 1.8f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val link = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFD400.toInt()
        strokeWidth = 1f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val anchorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFF9500.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val anchorHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val anchorDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFF9500.toInt()
    }
    private val tapFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x55FFD400
    }
    private val tapStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFD400.toInt()
        strokeWidth = 2.5f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val tapDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val foundBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF22C55E.toInt()
        strokeWidth = 2f * dp
        pathEffect = DashPathEffect(floatArrayOf(6f * dp, 4f * dp), 0f)
    }
    private val xHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeWidth = 5f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val xStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFF3B30.toInt()
        strokeWidth = 2.5f * dp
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
            canvas.drawRect(l, t, r, b, dashed)
            val cx = (l + r) / 2f; val cy = (t + b) / 2f
            val arm = 7f * dp
            canvas.drawLine(cx - arm, cy, cx + arm, cy, cross)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, cross)
        }
        art.drawAll(canvas, flow, null, w, h)
        for (s in flow.snapshots) {
            val cx = (s.tx + s.tw / 2f) * w; val cy = (s.ty + s.th / 2f) * h
            for (rp in s.rels) {
                val x = cx + rp.dx; val y = cy + rp.dy
                canvas.drawLine(x, y, cx, cy, link)
                val rad = 10.5f * dp
                val a = rad * 0.35f; val b = rad * 1.35f
                anchorHalo.strokeWidth = 4.2f * dp
                canvas.drawCircle(x, y, rad, anchorHalo)
                canvas.drawLine(x - b, y, x - a, y, anchorHalo)
                canvas.drawLine(x + a, y, x + b, y, anchorHalo)
                canvas.drawLine(x, y - b, x, y - a, anchorHalo)
                canvas.drawLine(x, y + a, x, y + b, anchorHalo)
                anchorStroke.strokeWidth = 1.8f * dp
                canvas.drawCircle(x, y, rad, anchorStroke)
                canvas.drawLine(x - b, y, x - a, y, anchorStroke)
                canvas.drawLine(x + a, y, x + b, y, anchorStroke)
                canvas.drawLine(x, y - b, x, y - a, anchorStroke)
                canvas.drawLine(x, y + a, x, y + b, anchorStroke)
                canvas.drawCircle(x, y, 2.2f * dp, anchorDot)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                art.drawLabel(canvas, nm, x, (y + rad + 15f * dp).coerceAtMost(h - 8f * dp), 11.5f)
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
            canvas.drawCircle(t.x, t.y, 16f * dp, tapFill)
            canvas.drawCircle(t.x, t.y, 16f * dp, tapStroke)
            canvas.drawCircle(t.x, t.y, 3f * dp, tapDot)
        }
        for (e in locList) {
            if (e.found) {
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
                addRect(out, x - 20f * dp, y - 20f * dp, x + 20f * dp, y + 20f * dp)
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
    private val slopPx = ViewConfiguration.get(context).scaledTouchSlop
    private val loc = IntArray(2)
    private val art = MarkerArt(resources.displayMetrics.density)

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFF9500.toInt()
        strokeWidth = 2f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val frameHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeWidth = 3.6f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val frameFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26FF9500
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFF9500.toInt()
    }
    private val previewBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = 140
    }
    private val previewTint = Paint().apply {
        style = Paint.Style.FILL
        color = 0x4D2F6BFF
    }
    private val dashedBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF000000.toInt()
        strokeWidth = 1f * dp
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 3f * dp), 0f)
    }
    private val centerCross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF000000.toInt()
        strokeWidth = 1.8f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFD400.toInt()
        strokeWidth = 1f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val roiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF2F6BFF.toInt()
        strokeWidth = 2.2f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val roiHandleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF2F6BFF.toInt()
    }
    private val anchorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFF9500.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val anchorHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC0B1118.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val anchorDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFF9500.toInt()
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
            for (pt in listOf(l to t, rr to t, l to b, rr to b)) {
                canvas.drawCircle(pt.first, pt.second, 7f * dp, handleFill)
                canvas.drawCircle(pt.first, pt.second, 7f * dp, frameHalo)
            }
            val tx = (l + 8f * dp).coerceAtMost(w - 60f * dp)
            val ty = (t - 12f * dp).coerceAtLeast(28f * dp)
            canvas.drawText("采样", tx, ty, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.WHITE
                textSize = 13f * dp
                setShadowLayer(6f * dp, 0f, 0f, 0xCC000000.toInt())
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
        }
        canvas.restore()
    }

    /** 快照可视化：蓝色半透明画面 + 灰虚线模板框（固定），外加可拖动的蓝色检测范围框 */
    private fun drawSnapshotPreview(c: Canvas, snap: Snapshot, w: Float, h: Float) {
        val l = snap.tx * w; val t = snap.ty * h
        val r = l + snap.tw * w; val b = t + snap.th * h
        val bmp = overlay.previewBitmap()
        if (bmp != null) c.drawBitmap(bmp, null, RectF(l, t, r, b), previewBmpPaint)
        c.drawRect(l, t, r, b, previewTint)
        c.drawRect(l, t, r, b, dashedBorder)
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val arm = 7f * dp
        c.drawLine(cx - arm, cy, cx + arm, cy, centerCross)
        c.drawLine(cx, cy - arm, cx, cy + arm, centerCross)
        val roi = roiRectPx(snap, w, h) ?: return
        val out = 2.5f * dp
        val dr = RectF(roi.left - out, roi.top - out, roi.right + out, roi.bottom + out)
        c.drawRect(dr, roiPaint)
        if (!snap.roiBound) {
            for (pt in listOf(dr.left to dr.top, dr.right to dr.top, dr.left to dr.bottom, dr.right to dr.bottom)) {
                c.drawCircle(pt.first, pt.second, 6f * dp, roiHandleFill)
            }
        }
    }

    /** 相对锚点：橙色圈 + 瞄准镜十字刻线（偏移从快照模板中心算起） */
    private fun drawRelAnchors(c: Canvas, snap: Snapshot, w: Float, h: Float) {
        val cx = (snap.tx + snap.tw / 2f) * w
        val cy = (snap.ty + snap.th / 2f) * h
        for (rp in snap.rels) {
            c.drawLine(cx + rp.dx, cy + rp.dy, cx, cy, linkPaint)
        }
        for (rp in snap.rels) {
            val x = cx + rp.dx
            val y = cy + rp.dy
            val sel = rp.id == selectedRelId
            val rad = (if (sel) 12.5f else 10.5f) * dp
            val a = rad * 0.35f
            val b = rad * 1.35f
            anchorHalo.strokeWidth = 4.2f * dp
            c.drawCircle(x, y, rad, anchorHalo)
            c.drawLine(x - b, y, x - a, y, anchorHalo)
            c.drawLine(x + a, y, x + b, y, anchorHalo)
            c.drawLine(x, y - b, x, y - a, anchorHalo)
            c.drawLine(x, y + a, x, y + b, anchorHalo)
            anchorStroke.strokeWidth = (if (sel) 2.2f else 1.8f) * dp
            c.drawCircle(x, y, rad, anchorStroke)
            c.drawLine(x - b, y, x - a, y, anchorStroke)
            c.drawLine(x + a, y, x + b, y, anchorStroke)
            c.drawLine(x, y - b, x, y - a, anchorStroke)
            c.drawLine(x, y + a, x, y + b, anchorStroke)
            c.drawCircle(x, y, 2.2f * dp, anchorDot)
            val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
            art.drawLabel(c, nm, x, (y + rad + 15f * dp).coerceAtMost(h - 8f * dp), 11.5f)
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
                if (selectedPointId != null || selectedRelId != null) {
                    selectedPointId = null
                    selectedRelId = null
                    invalidate()
                    return true
                }
                fwdTracking = true
                downX = x; downY = y; lastX = x; lastY = y
                downTime = SystemClock.uptimeMillis()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (fwdTracking) { lastX = x; lastY = y; return true }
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
                    fwdTracking = false
                    if (e.actionMasked == MotionEvent.ACTION_UP) {
                        val dur = (SystemClock.uptimeMillis() - downTime).coerceIn(40L, 1500L)
                        svc.dispatchTouch(downX, downY, lastX, lastY, dur)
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
