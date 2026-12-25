package com.clickflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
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
 *  - 画布上只保留「取点」坐标点标记（可拖、点开改名/坐标/删除）；快照不在画布留痕
 *  - 「采样」临时生成一个取景框，调整后点「拍摄」：裁模板、保存快照（默认名为快照N，阈值 0.85，
 *    查找范围默认定死为该框），随后打开快照设置页细调（改名/阈值/查找范围/相对坐标点）
 *  - 「快照」打开快照列表，可重新打开任意快照设置/删除
 */
class EditOverlay(private val svc: ClickFlowService, private val store: FlowStore) {

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(Dispatchers.Main)
    var flow: Flow = Flow()
    private var layer: EditLayerView? = null
    private var showing = false
    private var toolbar: LinearLayout? = null
    private var captureBtn: TextView? = null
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
    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()
    private var dragStartJson: String? = null

    /** 临时采样框（归一化 left,top,right,bottom） */
    var tempSampleActive = false
    var sampleRect = RectF(0.15f, 0.42f, 0.85f, 0.54f)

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
        layerHidden = false
        capturing = false
        tempSampleActive = false
        buildToolbar(anchorX, anchorY, anchorCenterX)
        if (!showing) return
        layer?.visibility = View.VISIBLE
        layer?.selectedPointId = null
        svc.setCanvasPassthrough(false)
        layer?.invalidate()
        refreshToolbar()
    }

    fun hide(restoreMainBar: Boolean = true) {
        closeAllPanels()
        if (showing) save()
        showing = false
        layer?.visibility = View.VISIBLE
        toolbar = null
        captureBtn = null
        undoBtn = null
        redoBtn = null
        layerHidden = false
        capturing = false
        tempSampleActive = false
        undoStack.clear()
        redoStack.clear()
        dragStartJson = null
        svc.exitEditMode()
        if (!restoreMainBar) svc.hideBar()
    }

    fun onSessionClosed() {
        closeAllPanels()
        showing = false
        layer?.visibility = View.VISIBLE
        layer = null
        toolbar = null
        captureBtn = null
        undoBtn = null
        redoBtn = null
        layerHidden = false
        capturing = false
        tempSampleActive = false
        undoStack.clear()
        redoStack.clear()
        dragStartJson = null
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
        btn("+点") { addPoint() }
        btn("采样") { toggleSampling() }
        captureBtn = btn("拍摄") { doCapture() }
        btn("快照") { openSnapshotList() }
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

    private fun refreshToolbar() {
        captureBtn?.let {
            it.alpha = if (tempSampleActive) 1f else 0.35f
        }
    }

    fun toggleLayerHidden() {
        layerHidden = !layerHidden
        svc.setEditEyeIcon(layerHidden)
        layer?.visibility = if (layerHidden) View.INVISIBLE else View.VISIBLE
        svc.setCanvasPassthrough(layerHidden)
        if (!layerHidden) layer?.invalidate()
    }

    private fun toggleSampling() {
        if (tempSampleActive) {
            tempSampleActive = false
        } else {
            closeAllPanels()
            tempSampleActive = true
            sampleRect = RectF(0.15f, 0.42f, 0.85f, 0.54f)
        }
        refreshToolbar()
        layer?.invalidate()
    }

    fun cancelSampling() {
        tempSampleActive = false
        refreshToolbar()
        layer?.invalidate()
    }

    // ---------------- 撤回 / 撤回撤回 ----------------

    private fun snapshotJson(): String = flow.toJson().toString()

    private fun pushUndo() {
        undoStack.addLast(snapshotJson())
        if (undoStack.size > 40) undoStack.removeFirst()
        redoStack.clear()
        updateUndoButtons()
    }

    private fun updateUndoButtons() {
        undoBtn?.setAvailable(undoStack.isNotEmpty())
        redoBtn?.setAvailable(redoStack.isNotEmpty())
    }

    fun beginDragUndo() { dragStartJson = snapshotJson() }

    fun endDragUndo() {
        val before = dragStartJson ?: return
        dragStartJson = null
        if (before != snapshotJson()) {
            undoStack.addLast(before)
            if (undoStack.size > 40) undoStack.removeFirst()
            redoStack.clear()
            updateUndoButtons()
        }
    }

    fun cancelDragUndo() { dragStartJson = null }

    private fun applyJson(json: String) {
        flow = Flow.fromJson(JSONObject(json))
        closeAllPanels()
        layer?.selectedPointId = null
        tempSampleActive = false
        layer?.invalidate()
        refreshToolbar()
        save()
    }

    private fun doUndo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(snapshotJson())
        applyJson(prev)
        updateUndoButtons()
    }

    private fun doRedo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(snapshotJson())
        applyJson(next)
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

    private fun addPoint() {
        val id = store.nextPointId(flow)
        pushUndo()
        val p = Point(id = id, name = store.uniquePointName(flow), x = 0.5f, y = 0.5f)
        flow.points.add(p)
        layer?.selectedPointId = id
        layer?.invalidate()
        save()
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
            var bmp: Bitmap? = null
            try {
                delay(180)
                bmp = svc.capture()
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
                        val snap = Snapshot(
                            id = id,
                            name = store.uniqueSnapshotName(flow),
                            file = file,
                            threshold = 0.85f,
                            roiBound = false,
                            rx = left.toFloat() / fw, ry = top.toFloat() / fh,
                            rw = w.toFloat() / fw, rh = h.toFloat() / fh
                        )
                        pushUndo()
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
                refreshToolbar()
                layer?.invalidate()
                setVisible(true)
            }
            val doneId = okId
            if (doneId != null && showing) {
                layer?.post { if (showing) openSnapshotDetail(doneId) }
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
                    isClickable = true
                    setOnClickListener {
                        removeLib()
                        openSnapshotDetail(s.id)
                    }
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
                row.addView(thumb, LinearLayout.LayoutParams(px(66f), px(48f)))
                val col = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv(s.name.takeIf { it.isNotBlank() } ?: s.id, 13.5f, 0xFF14181F.toInt(), true))
                col.addView(tv(
                    "阈值 ${f2s(s.threshold)} · 相对点 ${s.rels.size} · 查找范围" + (if (s.roiBound) "两点" else "拍时框"),
                    11.5f, 0xFF5C6675.toInt()
                ).apply { setPadding(0, px(3f), 0, 0) })
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = px(10f)
                })
                row.addView(tv("删除", 12f, 0xFFD92D20.toInt(), true).apply {
                    setPadding(px(10f), px(6f), px(10f), px(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = px(8f).toFloat()
                        setColor(0xFFFFE9E7.toInt())
                    }
                    setOnClickListener {
                        pushUndo()
                        flow.snapshots.removeAll { it.id == s.id }
                        Flow.sanitizeReferences(flow)
                        save()
                        layer?.invalidate()
                        removeLib()
                        openSnapshotList()
                    }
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
        val work = orig.copy(rels = orig.rels.map { it.copy() }.toMutableList())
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

        val fixVals = listOf(
            Math.round(work.rx * sw), Math.round(work.ry * sh),
            Math.round(work.rw * sw), Math.round(work.rh * sh)
        ).map { it.toString() }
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

        card.addView(tv("相对坐标点（偏移 = 相对快照匹配落点左上角的 px）", 12.5f, 0xFF374151.toInt(), true).apply {
            setPadding(0, px(12f), 0, px(2f))
        })
        val relList = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        card.addView(relList)

        var rebuildRels: () -> Unit = {}

        fun openRelDialog(editing: RelPoint?) {
            val defName = editing?.name ?: store.nextRelName(work)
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
                        if (editing == null) {
                            work.rels.add(RelPoint(id = store.nextRelId(work), name = nm, dx = dx, dy = dy))
                        } else {
                            editing.name = nm; editing.dx = dx; editing.dy = dy
                        }
                        rebuildRels()
                        true
                    }
                }
            }
        }

        rebuildRels = lbl@{
            relList.removeAllViews()
            if (work.rels.isEmpty()) {
                relList.addView(tv("暂无相对坐标点", 12f, 0xFF98A2B3.toInt()).apply { setPadding(0, px(6f), 0, px(6f)) })
                return@lbl
            }
            for (rp in work.rels.toList()) {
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
                    work.rels.remove(rp)
                    rebuildRels()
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
        foot.addView(tv("取消", 13f, 0xFF1B2430.toInt(), true).apply {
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
                    target.rels = work.rels.toMutableList()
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

    private fun f2s(v: Float): String = String.format(Locale.US, "%.2f", v)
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

    private fun drawLabel(c: Canvas, s: String, cx: Float, cy: Float, sizeSp: Float) {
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

/** 只读布局预览层：显示坐标点 */
class LayoutPreviewView(private val svc: ClickFlowService, private val flow: Flow) : View(svc) {
    private val art = MarkerArt(resources.displayMetrics.density)
    private val loc = IntArray(2)
    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        val (sw, sh) = svc.displaySize()
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        art.drawAll(canvas, flow, null, sw.toFloat(), sh.toFloat())
        canvas.restore()
    }
}

/** 全屏透明画布：拖动坐标点 / 调整临时采样框 */
class EditLayerView(
    private val svc: ClickFlowService,
    private val overlay: EditOverlay
) : View(svc) {

    var selectedPointId: String? = null
    private val dp = resources.displayMetrics.density
    private var mode = 0        // 0无 1移动采样框 2缩放采样框 3拖坐标点
    private var downX = 0f
    private var downY = 0f
    private var sL0 = 0f; private var sT0 = 0f; private var sR0 = 0f; private var sB0 = 0f
    private var pX0 = 0f; private var pY0 = 0f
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
        color = 0xFFFF5C7A.toInt()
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
        color = 0x22FF5C7A
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFF5C7A.toInt()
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
        art.drawAll(canvas, overlay.flow, selectedPointId, w, h)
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

    private data class SampleHit(val mode: Int, val corner: Int)

    private fun sampleHit(x: Float, y: Float, w: Float, h: Float): SampleHit? {
        val r = overlay.sampleRect
        val l = r.left * w; val t = r.top * h; val rr = r.right * w; val b = r.bottom * h
        val cs = listOf(l to t, rr to t, l to b, rr to b)
        for (k in 0..3) if (dist(x, y, cs[k].first, cs[k].second) < 26f * dp) return SampleHit(2, k)
        if (x >= l && x <= rr && y >= t && y <= b) return SampleHit(1, 0)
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
                // 命中坐标点（后添加的在上）
                val comps = overlay.flow.points
                var hit: Point? = null
                for (i in comps.indices.reversed()) {
                    val p = comps[i]
                    if (dist(x, y, p.x * w, p.y * h) < 30f * dp) { hit = p; break }
                }
                if (hit != null) {
                    selectedPointId = hit.id
                    pX0 = hit.x; pY0 = hit.y
                    downX = x; downY = y
                    mode = 3
                    overlay.beginDragUndo()
                    overlay.onSelect()
                    invalidate()
                    return true
                }
                if (selectedPointId != null) {
                    selectedPointId = null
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
                        if (p != null && e.actionMasked == MotionEvent.ACTION_UP) overlay.openPointEditor(p)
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
