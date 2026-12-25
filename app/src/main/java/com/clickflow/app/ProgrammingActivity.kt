package com.clickflow.app

import android.content.ClipData
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.IdentityHashMap
import java.util.Locale

/**
 * 编程页（坐标点 + 快照识别模型）：
 *  - 顶部三个页签：基础（Delay / 点击 / 拖动）、分支（if / elif / else / DelayUntil）、循环（while / break / continue）
 *  - 页签下方是样板区：从样板区往下拖入脚本区域即复制出一份积木实例（初始默认值，点击实例可个性化设置）
 *  - 分支积木 if / elif / else 各只有 1 个卡槽；elif 只能接在 if 下方，else 只能接在 if / elif 下方（同层连续成链）
 *  - 积木可在列表内排序、拖入容器卡槽、拖出成同层；删除用 ✕
 */
class ProgrammingActivity : AppCompatActivity() {

    private lateinit var store: FlowStore
    private lateinit var flow: Flow
    private var root: LinearLayout? = null
    private lateinit var scriptList: LinearLayout
    private var scriptScroll: ScrollView? = null
    private var currentTab = 0
    private var loadGen = 0

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float): Int = (v * d + 0.5f).toInt()
    private val slopPx by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    private companion object {
        val COL_BG = 0xFFF2F4F7.toInt()
        val COL_SURFACE = 0xFFFFFFFF.toInt()
        val COL_TEXT = 0xFF14181F.toInt()
        val COL_SUB = 0xFF5C6675.toInt()
        val COL_MUTED = 0xFF98A2B3.toInt()
        val COL_BORDER = 0xFFE7EAF0.toInt()
        val COL_PRIMARY = 0xFF2F6BFF.toInt()
        val COL_PANEL = 0xFFF2F4F7.toInt()

        val COL_DELAY = 0xFF64748B.toInt()
        val COL_TAP = 0xFF3B82F6.toInt()
        val COL_DRAG = 0xFF10B981.toInt()
        val COL_BRANCH = 0xFFEAB308.toInt()
        val COL_ELSE = 0xFFB45309.toInt()
        val COL_UNTIL = 0xFF14B8A6.toInt()
        val COL_WHILE = 0xFFF97316.toInt()
        val COL_BREAK = 0xFFEF4444.toInt()
        val COL_CONTINUE = 0xFF06B6D4.toInt()

        const val DRAG_LABEL = "cfcard"
    }

    private data class Sample(val type: String, val label: String)

    private data class BlockRef(val list: MutableList<Card>, val index: Int)

    private val blockRefs = IdentityHashMap<Card, BlockRef>()
    private val listToPanel = IdentityHashMap<MutableList<Card>, LinearLayout>()
    private val panelToList = IdentityHashMap<LinearLayout, MutableList<Card>>()

    private var dragCard: Card? = null
    private var dragNew = false
    private var dragView: View? = null
    private var dragSrcList: MutableList<Card>? = null
    private var dragSrcIdx = -1
    private var indicator: View? = null
    private var dropList: MutableList<Card>? = null
    private var dropIndex = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = FlowStore(this)
        loadGen = FlowStore.generation
        flow = store.load()
        if (flow.program.isEmpty()) flow.program.add(Card(type = "while"))
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        ClickFlowService.instance?.onOwnUi(this, true)
        if (loadGen != FlowStore.generation) {
            loadGen = FlowStore.generation
            flow = store.load()
            if (flow.program.isEmpty()) flow.program.add(Card(type = "while"))
            rebuild()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ClickFlowService.instance?.onOwnUi(this, true)
    }

    override fun onPause() {
        save()
        ClickFlowService.instance?.onOwnUi(this, false)
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        ClickFlowService.instance?.onProgrammingClosed()
    }

    private fun save() {
        try { store.save(flow) } catch (_: Throwable) {}
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------------- 样式工具 ----------------

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun rounded(color: Int, radiusDp: Float, strokeColor: Int? = null, strokeDp: Float = 0f, dashDp: Float = 0f, gapDp: Float = 0f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null && strokeDp > 0f) {
                setStroke(dp(strokeDp), strokeColor, dp(dashDp).toFloat(), dp(gapDp).toFloat())
            }
        }

    private fun margins(top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            this.topMargin = dp(top.toFloat())
            this.bottomMargin = dp(bottom.toFloat())
            this.marginStart = dp(start.toFloat())
            this.marginEnd = dp(end.toFloat())
        }

    private fun onColor(bg: Int): Int {
        val r = (bg shr 16) and 0xFF
        val g = (bg shr 8) and 0xFF
        val b = bg and 0xFF
        val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return if (lum > 0.6) 0xFF2A1D00.toInt() else Color.WHITE
    }

    private fun blockColor(type: String): Int = when (type) {
        "delay" -> COL_DELAY
        "tap" -> COL_TAP
        "drag" -> COL_DRAG
        "if", "elif" -> COL_BRANCH
        "else" -> COL_ELSE
        "delayUntil" -> COL_UNTIL
        "while" -> COL_WHILE
        "break" -> COL_BREAK
        "continue" -> COL_CONTINUE
        else -> COL_DELAY
    }

    private fun isContainer(type: String): Boolean =
        type == "if" || type == "elif" || type == "else" || type == "while"

    private fun isBranchHead(type: String) = type == "if" || type == "elif"
    private fun isBranchTail(type: String) = type == "elif" || type == "else"

    // ---------------- 页面构建 ----------------

    private fun rebuild() {
        val oldScroll = scriptScroll?.scrollY ?: 0
        blockRefs.clear()
        listToPanel.clear()
        panelToList.clear()
        indicator = null
        dropList = null
        dropIndex = -1
        clearDrag()

        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COL_BG)
            setPadding(dp(10f), dp(12f), dp(10f), dp(8f))
            setOnDragListener(overallDragListener)
        }
        root = r

        // 页签
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabs = listOf("基础", "分支", "循环")
        for (i in tabs.indices) {
            val t = text(tabs[i], 14.5f, if (i == currentTab) Color.WHITE else COL_SUB, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9f), 0, dp(9f))
                background = rounded(if (i == currentTab) COL_PRIMARY else COL_SURFACE, 10f, COL_BORDER, 1f)
                setOnClickListener {
                    if (currentTab != i) {
                        currentTab = i
                        rebuild()
                    }
                }
            }
            tabRow.addView(t, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(6f)
            })
        }
        r.addView(tabRow, margins(bottom = 8))

        // 样板区（顶部拖出即复制）
        r.addView(buildPalette(), margins(bottom = 8))

        // 脚本区
        scriptList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(280f)
            setPadding(dp(2f), dp(4f), dp(2f), dp(24f))
        }
        registerPanel(scriptList, flow.program)
        renderCards(flow.program, scriptList)
        val sv = ScrollView(this).apply {
            isFillViewport = true
            addView(scriptList, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        scriptScroll = sv
        r.addView(sv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val done = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = "完成，返回"
            textSize = 15f
            isAllCaps = false
            setOnClickListener { finish() }
        }
        r.addView(done, margins(top = 8))

        setContentView(r)
        sv.post { sv.scrollY = oldScroll }
    }

    private fun sampleList(tab: Int): List<Sample> = when (tab) {
        0 -> listOf(Sample("delay", "Delay"), Sample("tap", "点击"), Sample("drag", "拖动"))
        1 -> listOf(Sample("if", "if"), Sample("elif", "elif"), Sample("else", "else"), Sample("delayUntil", "DelayUntil"))
        else -> listOf(Sample("while", "while"), Sample("break", "break"), Sample("continue", "continue"))
    }

    private fun buildPalette(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        for (s in sampleList(currentTab)) {
            val color = blockColor(s.type)
            val on = onColor(color)
            val chip = text(s.label, 13f, on, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                background = rounded(color, 10f)
                minimumHeight = dp(42f)
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = ev.rawX; startY = ev.rawY; dragging = false
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (!dragging && Math.hypot((ev.rawX - startX).toDouble(), (ev.rawY - startY).toDouble()) > slopPx) {
                                dragging = true
                                startPaletteDrag(v, s.type)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                        else -> false
                    }
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (row.childCount > 0) marginStart = dp(8f)
            })
        }
        // 说明：样板区宽度不足时可横向滚动，但触摸用于拖拽；数量少时均可直接按到
        val sc = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        sc.setBackgroundColor(Color.TRANSPARENT)
        return sc
    }

    private var startX = 0f
    private var startY = 0f
    private var dragging = false

    private fun defaultCard(type: String): Card = CardRules.defaultCard(type, flow)

    private fun registerPanel(panel: LinearLayout, list: MutableList<Card>) {
        listToPanel[list] = panel
        panelToList[panel] = list
        panel.setOnDragListener(panelDragListener)
    }

    private fun placeholder(textStr: String): TextView = text(textStr, 11.5f, COL_MUTED).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
    }

    private fun renderCards(cards: MutableList<Card>, parent: LinearLayout) {
        for (i in cards.indices) renderBlock(cards, i, parent)
    }

    private fun renderBlock(siblings: MutableList<Card>, idx: Int, parent: LinearLayout) {
        val card = siblings[idx]
        blockRefs[card] = BlockRef(siblings, idx)
        val v = if (isContainer(card.type)) buildContainerBlock(card, siblings, idx) else buildSimpleBlock(card, siblings, idx)
        attachBlockDnD(v, card)
        val linked = (card.type == "if" || card.type == "elif") &&
            siblings.getOrNull(idx + 1)?.type in listOf("elif", "else")
        parent.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(if (linked) 2f else 6f)
        })
    }

    private fun deleteBtn(on: Int, siblings: MutableList<Card>, idx: Int): TextView =
        TextView(this).apply {
            text = "✕"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor((on and 0x00FFFFFF) or 0xB3000000.toInt())
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            setOnClickListener {
                if (idx !in siblings.indices) return@setOnClickListener
                val card = siblings[idx]
                if (!removalOk(siblings, idx)) {
                    toast("前面的 elif/else 依赖这个积木，先处理后面的分支")
                    return@setOnClickListener
                }
                siblings.removeAt(idx)
                Flow.sanitizeReferences(flow)
                save(); rebuild()
            }
        }

    private fun buildSimpleBlock(card: Card, siblings: MutableList<Card>, idx: Int): View {
        val color = blockColor(card.type)
        val on = onColor(color)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(color, 10f)
            setPadding(dp(12f), 0, dp(2f), 0)
            minimumHeight = dp(42f)
            isClickable = true
            setOnClickListener { editCard(card) }
        }
        row.addView(text(blockTitle(card), 13.5f, on, true).apply {
            setPadding(0, dp(10f), 0, dp(10f))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(deleteBtn(on, siblings, idx))
        return row
    }

    private fun buildContainerBlock(card: Card, siblings: MutableList<Card>, idx: Int): View {
        val color = blockColor(card.type)
        val on = onColor(color)
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(color, 10f)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(2f), 0)
            isClickable = true
            setOnClickListener { editCard(card) }
        }
        header.addView(text(blockTitle(card), 13.5f, on, true).apply {
            setPadding(0, dp(11f), 0, dp(11f))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(deleteBtn(on, siblings, idx))
        outer.addView(header)
        outer.addView(buildPanel(card.body))
        return outer
    }

    private fun buildPanel(list: MutableList<Card>): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(COL_SURFACE, 8f)
            setPadding(dp(5f), dp(5f), dp(5f), dp(3f))
            minimumHeight = dp(40f)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                marginStart = dp(8f); marginEnd = dp(8f); bottomMargin = dp(8f)
            }
        }
        registerPanel(panel, list)
        if (list.isNotEmpty()) renderCards(list, panel)
        return panel
    }

    private fun condText(c: Card): String {
        if (c.snapId.isBlank()) return "未绑定快照"
        val s = flow.snapshots.firstOrNull { it.id == c.snapId }
        val nm = s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照"
        return (if (c.notFound) "未检测到" else "检测到") + "［$nm］"
    }

    private fun fmtMs(ms: Int): String = if (ms % 1000 == 0 && ms > 0) "${ms / 1000}s" else "${ms}ms"

    private fun whileTitle(c: Card): String {
        val parts = ArrayList<String>()
        if (c.snapId.isNotBlank()) parts.add(condText(c))
        if (c.maxRounds > 0) parts.add("循环次数<${c.maxRounds}")
        if (c.maxTimeMs > 0) parts.add("运行时间<${fmtMs(c.maxTimeMs)}")
        if (c.intervalMs > 0) parts.add("每轮间隔≥${fmtMs(c.intervalMs)}")
        return if (parts.isEmpty()) "1" else parts.joinToString(" 且 ")
    }

    private fun blockTitle(c: Card): String = when (c.type) {
        "delay" -> "延时 ${c.ms}ms"
        "tap" -> buildString {
            append("点击［${PointRefs.displayName(flow, c.ptA)}］")
            if (c.dur != 40) append(" · ${c.dur}ms")
            if (c.jitter > 0) append(" · 抖动 ${c.jitter}px")
            if (!c.blocking) append(" · 不阻塞")
        }
        "drag" -> buildString {
            append("拖动［${PointRefs.displayName(flow, c.ptA)}］->［${PointRefs.displayName(flow, c.ptB)}］")
            if (c.dur != 300) append(" · ${c.dur}ms")
        }
        "if" -> "if ${condText(c)}" + thresholdTag(c)
        "elif" -> "elif ${condText(c)}" + thresholdTag(c)
        "else" -> "else"
        "while" -> "while ${whileTitle(c)}"
        "delayUntil" -> buildString {
            append("DelayUntil ${condText(c)}")
            if (c.maxTimeMs > 0) append(" · 超时 ${fmtMs(c.maxTimeMs)}")
            if (c.intervalMs > 0) append(" · 间隔 ${fmtMs(c.intervalMs)}")
        }
        "break" -> "break"
        "continue" -> "continue"
        else -> c.type
    }

    private fun thresholdTag(c: Card): String =
        if (c.thresholdOverride > 0f) " · 阈值 ${f2(c.thresholdOverride)}" else ""

    // ---------------- 拖拽（积木移动 + 样板复制） ----------------

    private fun attachBlockDnD(v: View, card: Card) {
        v.setOnLongClickListener {
            startBlockDrag(v, card)
            true
        }
        v.setOnDragListener { target, ev ->
            when (ev.action) {
                DragEvent.ACTION_DRAG_STARTED ->
                    dragCard != null && ev.clipDescription?.label == DRAG_LABEL
                DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                    val dc = dragCard
                    val ref = blockRefs[card]
                    if (dc == null || ref == null) removeIndicator()
                    else {
                        val before = ev.y < target.height / 2f
                        showIndicator(ref.list, ref.index + if (before) 0 else 1)
                    }
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val dc = dragCard
                    val ref = blockRefs[card]
                    if (dc != null && ref != null) {
                        val before = ev.y < target.height / 2f
                        performDrop(ref.list, ref.index + if (before) 0 else 1)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> { clearDrag(); true }
                else -> true
            }
        }
    }

    private val overallDragListener = View.OnDragListener { _, ev ->
        when (ev.action) {
            DragEvent.ACTION_DRAG_STARTED -> dragCard != null && ev.clipDescription?.label == DRAG_LABEL
            DragEvent.ACTION_DRAG_ENDED -> { clearDrag(); true }
            else -> false
        }
    }

    private val panelDragListener = View.OnDragListener { v, ev ->
        val panel = v as? LinearLayout ?: return@OnDragListener false
        when (ev.action) {
            DragEvent.ACTION_DRAG_STARTED ->
                dragCard != null && ev.clipDescription?.label == DRAG_LABEL
            DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                val list = panelToList[panel]
                if (dragCard != null && list != null) showIndicator(list, panelIndexAt(panel, ev.y))
                else removeIndicator()
                true
            }
            DragEvent.ACTION_DROP -> {
                val list = panelToList[panel]
                if (dragCard != null && list != null) performDrop(list, panelIndexAt(panel, ev.y))
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> { clearDrag(); true }
            else -> true
        }
    }

    private fun panelIndexAt(panel: LinearLayout, y: Float): Int {
        var idx = 0
        for (i in 0 until panel.childCount) {
            val ch = panel.getChildAt(i)
            if (ch === indicator) continue
            if (y < ch.top + ch.height / 2f) return idx
            idx++
        }
        return idx
    }

    private fun startBlockDrag(v: View, card: Card) {
        dragNew = false
        dragCard = card
        dragView = v
        dragSrcList = blockRefs[card]?.list
        dragSrcIdx = blockRefs[card]?.index ?: -1
        v.alpha = 0.35f
        val data = ClipData.newPlainText(DRAG_LABEL, "move:${card.type}")
        try {
            v.startDragAndDrop(data, View.DragShadowBuilder(v), null, 0)
        } catch (t: Throwable) {
            clearDrag()
            toast("开始拖动失败: ${t.message}")
        }
    }

    private fun startPaletteDrag(v: View, type: String) {
        dragNew = true
        dragCard = defaultCard(type)
        dragView = v
        dragSrcList = null
        dragSrcIdx = -1
        v.alpha = 0.4f
        val data = ClipData.newPlainText(DRAG_LABEL, "palette:$type")
        try {
            v.startDragAndDrop(data, View.DragShadowBuilder(v), null, 0)
        } catch (t: Throwable) {
            clearDrag()
            toast("开始拖动失败: ${t.message}")
        }
    }

    private fun removalOk(list: MutableList<Card>, idx: Int): Boolean = CardRules.removalOk(list, idx)

    private fun insertOk(list: MutableList<Card>, index: Int, card: Card): Boolean = CardRules.insertOk(list, index, card)

    private fun showIndicator(list: MutableList<Card>, index: Int) {
        val panel = listToPanel[list] ?: return
        if (dropList === list && dropIndex == index && indicator != null) return
        removeIndicator()
        val ind = View(this).apply {
            background = rounded(COL_PRIMARY, 2f)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(3f)).apply {
                topMargin = dp(1f); bottomMargin = dp(3f)
            }
        }
        val pos = index.coerceIn(0, panel.childCount)
        try { panel.addView(ind, pos) } catch (_: Throwable) { panel.addView(ind) }
        indicator = ind
        dropList = list
        dropIndex = index
    }

    private fun removeIndicator() {
        indicator?.let { (it.parent as? ViewGroup)?.removeView(it) }
        indicator = null
        dropList = null
        dropIndex = -1
    }

    private fun clearDrag() {
        removeIndicator()
        dragView?.let { if (it.parent != null || it is View) it.alpha = 1f }
        dragView = null
        dragCard = null
        dragNew = false
        dragSrcList = null
        dragSrcIdx = -1
    }

    private fun performDrop(targetList: MutableList<Card>, index: Int) {
        val dc = dragCard ?: run { clearDrag(); return }
        val isNew = dragNew
        val card = if (isNew) dc.fresh() else dc
        removeIndicator()

        val srcList = dragSrcList
        val srcIdx = dragSrcIdx
        if (!isNew) {
            if (srcList == null || srcIdx !in srcList.indices) { clearDrag(); return }
            if (!removalOk(srcList, srcIdx)) {
                toast("后面的 elif/else 依赖这个积木，先处理后面的分支")
                clearDrag(); return
            }
        }

        // 计算移除后的插入位置
        var ins = index.coerceIn(0, targetList.size)
        if (!isNew && srcList === targetList && srcIdx < ins) ins -= 1
        ins = ins.coerceIn(0, targetList.size)

        // 用模拟列表校验（同列表先去掉被拖的卡）
        val sim = ArrayList<Card>(targetList.size + 1)
        if (!isNew && srcList === targetList) {
            for (i in targetList.indices) if (i != srcIdx) sim.add(targetList[i])
        } else {
            sim.addAll(targetList)
        }
        if (!insertOk(sim, ins, card)) {
            val msg = when (card.type) {
                "elif" -> "elif 只能接在 if 下方"
                "else" -> "else 只能接在 if / elif 下方，且后面不能再跟 elif/else"
                else -> "不能插进 if 与 elif/else 之间"
            }
            toast(msg)
            clearDrag(); return
        }
        if (!isNew && srcList === targetList && srcIdx == ins) { clearDrag(); return }

        if (!isNew) srcList!!.removeAt(srcIdx)
        targetList.add(ins.coerceIn(0, targetList.size), card)
        clearDrag()
        save()
        rebuild()
    }

    // ---------------- 积木设置 ----------------

    private fun choosePoint(title: String, onPick: (String) -> Unit) {
        val opts = PointRefs.allPoints(flow)
        if (opts.isEmpty()) {
            toast("还没有坐标点，请回编辑层用「取点」创建")
            return
        }
        MaterialAlertDialogBuilder(this).setTitle(title)
            .setItems(opts.map { it.label }.toTypedArray()) { _, i -> onPick(opts[i].ref) }
            .setNegativeButton("取消", null).show()
    }

    private fun chooseSnapshot(title: String, allowNone: Boolean, onPick: (String) -> Unit) {
        val list = ArrayList<Pair<String, String>>()
        if (allowNone) list.add("" to "未绑定快照")
        for (s in flow.snapshots) {
            list.add(s.id to ((s.name.takeIf { it.isNotBlank() } ?: s.id) + "（阈值 ${f2(s.threshold)}）"))
        }
        if (list.isEmpty()) {
            toast("还没有快照，请回编辑层用「采样」创建")
            return
        }
        MaterialAlertDialogBuilder(this).setTitle(title)
            .setItems(list.map { it.second }.toTypedArray()) { _, i -> onPick(list[i].first) }
            .setNegativeButton("取消", null).show()
    }

    /** 构造一个表单对话框：validate 返回 false 则保持打开 */
    private fun formDialog(title: String, box: LinearLayout, validate: () -> Boolean, onSaved: () -> Unit) {
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (validate()) {
                    onSaved()
                    dlg.dismiss()
                }
            }
        }
        dlg.show()
    }

    private fun fieldRow(label: String, value: String, signed: Boolean = true, decimal: Boolean = false): Pair<LinearLayout, EditText> {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(text(label, 11.5f, COL_SUB).apply { setPadding(dp(2f), dp(6f), 0, dp(2f)) })
        val et = EditText(this).apply {
            setText(value)
            textSize = 14f
            setSingleLine(true)
            inputType = when {
                decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                signed -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                else -> InputType.TYPE_CLASS_NUMBER
            }
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        }
        row.addView(et)
        return row to et
    }

    private fun formBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(6f), dp(20f), dp(4f))
    }

    private fun editCard(card: Card) {
        when (card.type) {
            "delay" -> {
                val box = formBox()
                val (r, et) = fieldRow("延时（毫秒）", card.ms.toString(), signed = true)
                box.addView(r)
                formDialog("延时", box, { et.text.toString().trim().toIntOrNull()?.let { it >= 0 } == true }) {
                    card.ms = (et.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
                    save(); rebuild()
                }
            }
            "tap" -> editTap(card)
            "drag" -> editDrag(card)
            "if", "elif" -> editBranch(card)
            "while" -> editWhile(card)
            "delayUntil" -> editDelayUntil(card)
            "else" -> {}
            "break", "continue" -> {}
            else -> {}
        }
    }

    private fun selectRow(label: String, onTap: () -> Unit): TextView =
        text(label, 13.5f, 0xFF16224A.toInt(), true).apply {
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = rounded(0xFFE8EEFF.toInt(), 9f)
            setOnClickListener { onTap() }
        }

    private fun editTap(card: Card) {
        val box = formBox()
        var sel = card.ptA
        val ptBtn = selectRow("坐标点：" + PointRefs.displayName(flow, sel)) { }
        ptBtn.setOnClickListener {
            choosePoint("选择点击的坐标点") { ref ->
                sel = ref
                ptBtn.text = "坐标点：" + PointRefs.displayName(flow, ref)
            }
        }
        box.addView(ptBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4f) })
        val (r1, durEt) = fieldRow("持续时间 ms（按住时长，至少 1）", card.dur.toString())
        val (r2, jitEt) = fieldRow("随机抖动半径 px（0 = 不抖）", card.jitter.toString())
        box.addView(r1); box.addView(r2)
        val swBlock = Switch(this).apply {
            text = "阻塞（关闭=发出后立即继续，相邻不阻塞点击同时点）"
            textSize = 13f
            isChecked = card.blocking
        }
        box.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        formDialog("点击设置", box, {
            val dur = durEt.text.toString().trim().toIntOrNull()
            val jit = jitEt.text.toString().trim().toIntOrNull() ?: 0
            when {
                sel.isBlank() -> { toast("请选择坐标点"); false }
                dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); false }
                jit < 0 -> { toast("抖动不能为负"); false }
                else -> true
            }
        }) {
            val dur = (durEt.text.toString().trim().toIntOrNull() ?: 40).coerceAtLeast(1)
            val jit = (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.ptA = sel; card.dur = dur; card.jitter = jit; card.blocking = swBlock.isChecked
            save(); rebuild()
        }
    }

    private fun editDrag(card: Card) {
        val box = formBox()
        var selA = card.ptA
        var selB = card.ptB
        val btnA = selectRow("起点：" + PointRefs.displayName(flow, selA)) { }
        val btnB = selectRow("终点：" + PointRefs.displayName(flow, selB)) { }
        btnA.setOnClickListener {
            choosePoint("选择拖动起点") { ref -> selA = ref; btnA.text = "起点：" + PointRefs.displayName(flow, ref) }
        }
        btnB.setOnClickListener {
            choosePoint("选择拖动终点") { ref -> selB = ref; btnB.text = "终点：" + PointRefs.displayName(flow, ref) }
        }
        box.addView(btnA, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4f) })
        box.addView(btnB, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4f) })
        val (r1, durEt) = fieldRow("持续时间 ms（滑动时长，至少 1）", card.dur.toString())
        box.addView(r1)
        formDialog("拖动设置", box, {
            val dur = durEt.text.toString().trim().toIntOrNull()
            when {
                selA.isBlank() || selB.isBlank() -> { toast("请选择起点和终点坐标点"); false }
                dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); false }
                else -> true
            }
        }) {
            val dur = (durEt.text.toString().trim().toIntOrNull() ?: 300).coerceAtLeast(1)
            card.ptA = selA; card.ptB = selB; card.dur = dur
            save(); rebuild()
        }
    }

    private fun editBranch(card: Card) {
        val box = formBox()
        var sel = card.snapId
        var nf = card.notFound
        val snapBtn = selectRow("") { }
        fun snapLabel(): String {
            if (sel.isBlank()) return "快照：未绑定快照"
            val s = flow.snapshots.firstOrNull { it.id == sel }
            return "快照：" + (s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照")
        }
        snapBtn.text = snapLabel()
        snapBtn.setOnClickListener {
            chooseSnapshot("选择要比较的快照", allowNone = true) { id ->
                sel = id
                snapBtn.text = snapLabel()
            }
        }
        box.addView(snapBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
        val sw = Switch(this).apply {
            text = "未检测到（关闭 = 检测到）"
            textSize = 13f
            isChecked = nf
            setOnCheckedChangeListener { _, checked -> nf = checked }
        }
        box.addView(sw)
        val (r1, thrEt) = fieldRow("该处阈值覆盖（0.50~1.00，0=用快照阈值）", if (card.thresholdOverride > 0f) f2(card.thresholdOverride) else "0", decimal = true)
        box.addView(r1)
        formDialog("${card.type} 条件", box, {
            val th = thrEt.text.toString().trim().toFloatOrNull() ?: 0f
            when {
                sel.isNotBlank() && flow.snapshots.none { it.id == sel } -> { toast("快照不存在"); false }
                th != 0f && (th < 0.5f || th > 1f) -> { toast("阈值覆盖要在 0.50~1.00 之间（或 0 用默认）"); false }
                else -> true
            }
        }) {
            card.snapId = sel
            card.notFound = nf
            card.thresholdOverride = (thrEt.text.toString().trim().toFloatOrNull() ?: 0f)
            save(); rebuild()
        }
    }

    private fun editWhile(card: Card) {
        val box = formBox()
        var sel = card.snapId
        var nf = card.notFound
        val snapBtn = selectRow("") { }
        fun snapLabel(): String {
            if (sel.isBlank()) return "快照条件：不绑定"
            val s = flow.snapshots.firstOrNull { it.id == sel }
            return "快照条件：" + (s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照")
        }
        snapBtn.text = snapLabel()
        snapBtn.setOnClickListener {
            chooseSnapshot("选择循环快照条件", allowNone = true) { id ->
                sel = id
                snapBtn.text = snapLabel()
            }
        }
        box.addView(snapBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
        val sw = Switch(this).apply {
            text = "未检测到（关闭 = 检测到）"
            textSize = 13f
            isChecked = nf
            setOnCheckedChangeListener { _, checked -> nf = checked }
        }
        box.addView(sw)
        val (r0, thrEt) = fieldRow("该处阈值覆盖（0.50~1.00，0=用快照阈值）", if (card.thresholdOverride > 0f) f2(card.thresholdOverride) else "0", decimal = true)
        val (r1, roundsEt) = fieldRow("循环次数上限（0=不限）", card.maxRounds.toString())
        val (r2, timeEt) = fieldRow("运行时间上限 ms（0=不限）", card.maxTimeMs.toString())
        val (r3, ivEt) = fieldRow("每轮最少间隔 ms（0=不等）", card.intervalMs.toString())
        box.addView(r0); box.addView(r1); box.addView(r2); box.addView(r3)
        formDialog("while 设置（全部留空/0 = while 1）", box, {
            val th = thrEt.text.toString().trim().toFloatOrNull() ?: 0f
            val rounds = roundsEt.text.toString().trim().toIntOrNull() ?: 0
            val time = timeEt.text.toString().trim().toIntOrNull() ?: 0
            val iv = ivEt.text.toString().trim().toIntOrNull() ?: 0
            when {
                th != 0f && (th < 0.5f || th > 1f) -> { toast("阈值覆盖要在 0.50~1.00 之间（或 0 用默认）"); false }
                rounds < 0 || time < 0 || iv < 0 -> { toast("次数/时间/间隔不能为负"); false }
                else -> true
            }
        }) {
            card.snapId = sel
            card.notFound = nf
            card.thresholdOverride = (thrEt.text.toString().trim().toFloatOrNull() ?: 0f)
            card.maxRounds = (roundsEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.maxTimeMs = (timeEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.intervalMs = (ivEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            save(); rebuild()
        }
    }

    private fun editDelayUntil(card: Card) {
        val box = formBox()
        var sel = card.snapId
        var nf = card.notFound
        val snapBtn = selectRow("") { }
        fun snapLabel(): String {
            if (sel.isBlank()) return "等待条件：未选择快照"
            val s = flow.snapshots.firstOrNull { it.id == sel }
            return "等待条件：" + (s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照")
        }
        snapBtn.text = snapLabel()
        snapBtn.setOnClickListener {
            chooseSnapshot("选择等待条件的快照", allowNone = false) { id ->
                sel = id
                snapBtn.text = snapLabel()
            }
        }
        box.addView(snapBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
        val sw = Switch(this).apply {
            text = "未检测到（关闭 = 检测到）"
            textSize = 13f
            isChecked = nf
            setOnCheckedChangeListener { _, checked -> nf = checked }
        }
        box.addView(sw)
        val (r0, thrEt) = fieldRow("该处阈值覆盖（0.50~1.00，0=用快照阈值）", if (card.thresholdOverride > 0f) f2(card.thresholdOverride) else "0", decimal = true)
        val (r1, timeEt) = fieldRow("最多等待 ms（0=一直等）", card.maxTimeMs.toString())
        val (r2, ivEt) = fieldRow("轮询间隔 ms（0=默认 100）", card.intervalMs.toString())
        box.addView(r0); box.addView(r1); box.addView(r2)
        formDialog("DelayUntil 设置", box, {
            val th = thrEt.text.toString().trim().toFloatOrNull() ?: 0f
            val time = timeEt.text.toString().trim().toIntOrNull() ?: 0
            val iv = ivEt.text.toString().trim().toIntOrNull() ?: 0
            when {
                sel.isBlank() -> { toast("请先选择等待条件的快照"); false }
                th != 0f && (th < 0.5f || th > 1f) -> { toast("阈值覆盖要在 0.50~1.00 之间（或 0 用默认）"); false }
                time < 0 || iv < 0 -> { toast("时间不能为负"); false }
                else -> true
            }
        }) {
            card.snapId = sel
            card.notFound = nf
            card.thresholdOverride = (thrEt.text.toString().trim().toFloatOrNull() ?: 0f)
            card.maxTimeMs = (timeEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.intervalMs = (ivEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            save(); rebuild()
        }
    }

    private fun f2(v: Float) = String.format(Locale.US, "%.2f", v)
}
