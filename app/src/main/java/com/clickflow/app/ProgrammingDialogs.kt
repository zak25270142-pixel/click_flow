package com.clickflow.app

import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 编程页新增编辑器（条件选择器、whileClick、DelayUntil+点击、变量/计数组件、事件组件、goto/cursor）
 */
internal data class CondEditState(
    var kind: String = "snap",
    var snapId: String = "",
    var notFound: Boolean = false,
    var thresholdOverride: Float = 0f,
    var varName: String = "",
    var varTargetMode: String = "value",
    var cmpOp: String = "==",
    var cmpValue: Double = 0.0,
    var eventId: String = ""
) {
    fun applyTo(c: Card) {
        c.condKind = kind
        c.snapId = snapId
        c.notFound = notFound
        c.thresholdOverride = thresholdOverride
        c.varName = varName
        c.varTargetMode = varTargetMode
        c.cmpOp = cmpOp
        c.cmpValue = cmpValue
        c.eventId = eventId
    }

    companion object {
        fun from(c: Card) = CondEditState(
            kind = if (c.condKind in listOf("snap", "var", "event")) c.condKind else "snap",
            snapId = c.snapId,
            notFound = c.notFound,
            thresholdOverride = c.thresholdOverride,
            varName = c.varName,
            varTargetMode = if (c.varTargetMode == "runs") "runs" else "value",
            cmpOp = ScriptLogic.normalizeCmpOp(c.cmpOp),
            cmpValue = c.cmpValue,
            eventId = c.eventId
        )
    }
}

/** 扫描当前脚本中所有游标名称（去重保序） */
internal fun ProgrammingActivity.collectCursorLabels(): List<String> {
    val out = LinkedHashSet<String>()
    fun scan(list: List<Card>) {
        for (c in list) {
            if (c.type == "cursor" && c.jumpLabel.isNotBlank()) out.add(c.jumpLabel)
            if (c.body.isNotEmpty()) scan(c.body)
        }
    }
    scan(flow.program)
    return out.toList()
}

/** 条件编辑状态下的前文可用快照白名单（供相对瞄准点校验） */
internal fun ProgrammingActivity.allowedSnapIdsForDraft(card: Card, cond: CondEditState): Set<String> {
    return when (cond.kind) {
        "snap" -> {
            val ov = if (!cond.notFound) cond.snapId else ""
            CardRules.availableDetectedSnapIds(flow, card, overrideSnapId = ov)
        }
        "event" -> {
            val base = LinkedHashSet(CardRules.availableDetectedSnapIds(flow, card, overrideSnapId = ""))
            val ev = flow.events.firstOrNull { it.id == cond.eventId }
            if (ev != null) base.addAll(ev.guaranteedPositiveSnapIds())
            base
        }
        else -> CardRules.availableDetectedSnapIds(flow, card, overrideSnapId = "")
    }
}

internal fun ProgrammingActivity.condDisplayText(c: Card): String {
    return when (c.condKind) {
        "var" -> ScriptLogic.formatVarCondShort(c.varName, c.varTargetMode, c.cmpOp, c.cmpValue)
        "event" -> {
            val ev = flow.events.firstOrNull { it.id == c.eventId }
            if (ev != null) "事件「${ev.name.ifBlank { ev.id }}」"
            else if (c.eventId.isBlank()) "未绑定事件" else "已删除事件"
        }
        else -> {
            if (c.snapId.isBlank()) return "未绑定快照"
            val s = flow.snapshots.firstOrNull { it.id == c.snapId }
            val nm = s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照"
            (if (c.notFound) "未检测到 " else "检测到 ") + "「$nm」"
        }
    }
}

internal fun ProgrammingActivity.buildConditionSection(
    box: LinearLayout,
    accentColor: Int,
    state: CondEditState,
    allowNoneSnap: Boolean,
    onSnapOrCondChanged: (() -> Unit)? = null
): () -> Boolean {
    val kindTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val kSnap = text("快照", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val kVar = text("变量 / 次数", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val kEvent = text("布尔事件", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    kindTray.addView(kSnap, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    kindTray.addView(kVar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    kindTray.addView(kEvent, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    box.addView(kindTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })

    val snapPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val varPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val evPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(snapPanel)
    box.addView(varPanel)
    box.addView(evPanel)

    // --- 1. 快照子面板 ---
    val snapBtn = selectRow("") {}
    fun refreshSnapLabel() {
        snapBtn.text = if (state.snapId.isBlank()) {
            if (allowNoneSnap) "快照：不绑定快照  ›" else "快照：请选择快照  ›"
        } else {
            val s = flow.snapshots.firstOrNull { it.id == state.snapId }
            "快照：" + (s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照") + "  ›"
        }
    }
    refreshSnapLabel()
    snapBtn.setOnClickListener {
        chooseSnapshot("选择要判断的快照", allowNone = allowNoneSnap) { id ->
            state.snapId = id
            refreshSnapLabel()
            onSnapOrCondChanged?.invoke()
        }
    }
    snapPanel.addView(snapBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
    val swNf = switchCard("未检测到（关 = 检测到）", state.notFound) {
        state.notFound = it
        onSnapOrCondChanged?.invoke()
    }
    snapPanel.addView(swNf, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
    val (rThr, thrEt) = fieldRow(
        "阈值覆盖（0.50~1.00，0=用默认）",
        if (state.thresholdOverride > 0f) f2(state.thresholdOverride) else "0",
        decimal = true
    )
    snapPanel.addView(rThr)

    // --- 2. 变量/运行次数子面板 ---
    val varRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val varBtn = selectRow("") {}
    fun refreshVarBtn() {
        varBtn.text = "目标变量：" + (state.varName.ifBlank { "请选择变量" }) + "  ›"
    }
    refreshVarBtn()
    varBtn.setOnClickListener {
        chooseVarPickerDialog { name ->
            state.varName = name
            refreshVarBtn()
        }
    }
    val newVarQuick = text("＋ 管理变量", 12f, ProgrammingActivity.COL_VAR, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(42f)
        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        val bgSoft = if (isDarkTheme) 0xFF1E293B.toInt() else 0xFFF0F9FF.toInt()
        val brd = if (isDarkTheme) 0xFF0369A1.toInt() else 0xFF7DD3FC.toInt()
        background = roundedRipple(bgSoft, 10f, 0x220284C7, brd, 1.1f)
        setOnClickListener {
            openVarManagerDialog {
                if (state.varName.isBlank() && flow.variables.isNotEmpty()) {
                    state.varName = flow.variables[0].name
                }
                refreshVarBtn()
            }
        }
    }
    varRow.addView(varBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    varRow.addView(newVarQuick, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
    varPanel.addView(varRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    val modeTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val mValBtn = text("变量当前值", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val mRunsBtn = text("计数组件运行次数", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    fun refreshVarMode() {
        val isRuns = state.varTargetMode == "runs"
        mValBtn.setTextColor(if (!isRuns) Color.WHITE else colSub)
        mValBtn.background = if (!isRuns) rounded(accentColor, 8f) else rounded(Color.TRANSPARENT, 8f)
        mRunsBtn.setTextColor(if (isRuns) Color.WHITE else colSub)
        mRunsBtn.background = if (isRuns) rounded(accentColor, 8f) else rounded(Color.TRANSPARENT, 8f)
    }
    mValBtn.setOnClickListener { state.varTargetMode = "value"; refreshVarMode() }
    mRunsBtn.setOnClickListener { state.varTargetMode = "runs"; refreshVarMode() }
    modeTray.addView(mValBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    modeTray.addView(mRunsBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    varPanel.addView(modeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
    refreshVarMode()

    varPanel.addView(text("比较运算符", 12f, colSub, true).apply { setPadding(dp(2f), dp(10f), 0, dp(4f)) })
    val opRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val opBtns = ArrayList<Pair<String, TextView>>()
    fun refreshOps() {
        for ((op, tv) in opBtns) {
            val active = state.cmpOp == op
            tv.setTextColor(if (active) Color.WHITE else colText)
            tv.background = if (active) rounded(accentColor, 8f)
            else rounded(colSurfaceMuted, 8f, colBorder, 1f)
        }
    }
    for (op in ScriptLogic.CMP_OPS) {
        val tv = text(op, 13f, colText, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
            setOnClickListener { state.cmpOp = op; refreshOps() }
        }
        opBtns.add(op to tv)
        opRow.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (opRow.childCount > 0) marginStart = dp(4f)
        })
    }
    refreshOps()
    varPanel.addView(opRow)

    val (rCmpVal, cmpValEt) = fieldRow(
        "对比数值",
        ScriptLogic.formatNum(state.cmpValue),
        signed = true,
        decimal = true
    )
    cmpValEt.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
    varPanel.addView(rCmpVal)

    // --- 3. 布尔事件子面板 ---
    val evBtn = selectRow("") {}
    val evSummary = text("", 12f, colSub).apply {
        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        background = rounded(colSurfaceMuted, 9f, colBorder, 1f)
    }
    fun refreshEvPanel() {
        val ev = flow.events.firstOrNull { it.id == state.eventId }
        if (ev == null) {
            evBtn.text = if (state.eventId.isBlank()) "事件：请选择布尔事件  ›" else "事件：已删除事件（点击重选）  ›"
            evSummary.text = "点击上方「选择布尔事件」或下方「管理 / 新建事件」配置与或非组合条件"
        } else {
            evBtn.text = "事件：「${ev.name.ifBlank { ev.id }}」  ›"
            evSummary.text = ScriptLogic.formatEventSummary(flow, ev)
        }
    }
    refreshEvPanel()
    evBtn.setOnClickListener {
        chooseEventPickerDialog { eid ->
            state.eventId = eid
            refreshEvPanel()
            onSnapOrCondChanged?.invoke()
        }
    }
    evPanel.addView(evBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
    evPanel.addView(evSummary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
    val manageEvBtn = text("＋ 管理 / 新建布尔事件", 12.5f, ProgrammingActivity.COL_EVENT, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(42f)
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        val bgSoft = if (isDarkTheme) 0xFF2E1065.toInt() else 0xFFF5F3FF.toInt()
        val brd = if (isDarkTheme) 0xFF7C3AED.toInt() else 0xFFC4B5FD.toInt()
        background = roundedRipple(bgSoft, 10f, 0x227C3AED, brd, 1.1f)
        setOnClickListener {
            openEventManagerDialog { pickedId ->
                state.eventId = pickedId
                refreshEvPanel()
                onSnapOrCondChanged?.invoke()
            }
        }
    }
    evPanel.addView(manageEvBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    fun applyKindUi() {
        kSnap.setTextColor(if (state.kind == "snap") Color.WHITE else colSub)
        kSnap.background = if (state.kind == "snap") rounded(accentColor, 8f) else rounded(Color.TRANSPARENT, 8f)
        kVar.setTextColor(if (state.kind == "var") Color.WHITE else colSub)
        kVar.background = if (state.kind == "var") rounded(ProgrammingActivity.COL_VAR, 8f) else rounded(Color.TRANSPARENT, 8f)
        kEvent.setTextColor(if (state.kind == "event") Color.WHITE else colSub)
        kEvent.background = if (state.kind == "event") rounded(ProgrammingActivity.COL_EVENT, 8f) else rounded(Color.TRANSPARENT, 8f)
        snapPanel.visibility = if (state.kind == "snap") View.VISIBLE else View.GONE
        varPanel.visibility = if (state.kind == "var") View.VISIBLE else View.GONE
        evPanel.visibility = if (state.kind == "event") View.VISIBLE else View.GONE
    }
    kSnap.setOnClickListener { state.kind = "snap"; applyKindUi(); onSnapOrCondChanged?.invoke() }
    kVar.setOnClickListener {
        state.kind = "var"
        if (state.varName.isBlank() && flow.variables.isNotEmpty()) {
            state.varName = flow.variables[0].name
            refreshVarBtn()
        }
        applyKindUi()
        onSnapOrCondChanged?.invoke()
    }
    kEvent.setOnClickListener {
        state.kind = "event"
        if (state.eventId.isBlank() && flow.events.isNotEmpty()) {
            state.eventId = flow.events[0].id
            refreshEvPanel()
        }
        applyKindUi()
        onSnapOrCondChanged?.invoke()
    }
    applyKindUi()

    return {
        when (state.kind) {
            "var" -> {
                val cv = cmpValEt.text.toString().trim().toDoubleOrNull()
                when {
                    state.varName.isBlank() -> { toast("请选择或新建目标变量"); false }
                    cv == null -> { toast("请输入有效的对比数值"); false }
                    else -> {
                        state.cmpValue = cv
                        true
                    }
                }
            }
            "event" -> {
                if (state.eventId.isBlank() || flow.events.none { it.id == state.eventId }) {
                    toast("请选择一个布尔事件")
                    false
                } else true
            }
            else -> {
                val thRaw = thrEt.text.toString().trim()
                val th = if (thRaw.isEmpty()) 0f else thRaw.toFloatOrNull()
                when {
                    !allowNoneSnap && (state.snapId.isBlank() || flow.snapshots.none { it.id == state.snapId }) -> {
                        toast("请先选择要判断的快照"); false
                    }
                    state.snapId.isNotBlank() && flow.snapshots.none { it.id == state.snapId } -> {
                        toast("所选快照不存在"); false
                    }
                    th == null || (th != 0f && (th < 0.5f || th > 1f)) -> {
                        toast("阈值覆盖要在 0.50~1.00 之间（或 0 用默认）"); false
                    }
                    else -> {
                        state.thresholdOverride = th
                        true
                    }
                }
            }
        }
    }
}

internal fun ProgrammingActivity.editDelayUntilWithPostClick(card: Card) {
    val box = formBox()
    val cond = CondEditState.from(card)
    var postClick = card.postClick
    var isDrag = card.dragMode
    var selA = card.ptA
    var selB = card.ptB
    val defs = AppPrefs.getDefaults(this)

    val validateCond = buildConditionSection(box, ProgrammingActivity.COL_UNTIL, cond, allowNoneSnap = false) {
        if (cond.kind == "snap" && cond.snapId.isNotBlank()) {
            val s = flow.snapshots.firstOrNull { it.id == cond.snapId }
            if (selA.isBlank() && s != null && s.rels.isNotEmpty()) {
                selA = PointRefs.rel(s.id, s.rels[0].id)
                if (selB.isBlank()) selB = PointRefs.rel(s.id, (s.rels.getOrNull(1) ?: s.rels[0]).id)
            }
        }
    }

    val (r1, timeEt) = fieldRow("最多等待 ms (0=一直等)", card.maxTimeMs.toString())
    val (r2, ivEt) = fieldRow("轮询间隔 ms (0=100)", card.intervalMs.toString())
    box.addView(pairRow(r1, r2))

    val postPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val swPost = switchCard("命中后立即点击 / 拖动（DelayUntil Click）", postClick) { checked ->
        postClick = checked
        postPanel.visibility = if (checked) View.VISIBLE else View.GONE
    }
    box.addView(swPost, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) })
    box.addView(postPanel)

    val modeTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val tapBtn = text("单击", 13f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val dragBtn = text("拖动", 13f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    modeTray.addView(tapBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    modeTray.addView(dragBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    postPanel.addView(modeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    val btnA = selectRow("") {}
    val btnB = selectRow("") {}
    fun refreshPts() {
        btnA.text = (if (isDrag) "起点：" else "点击点：") + PointRefs.displayName(flow, selA) + "  ›"
        btnB.text = "终点：" + PointRefs.displayName(flow, selB) + "  ›"
    }
    postPanel.addView(btnA, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
    postPanel.addView(btnB, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    val initTapDur = if (!card.dragMode) card.dur else defs.tapDur
    val initDragDur = if (card.dragMode) card.dur else defs.dragDur
    val (rDur, durEt) = fieldRow(
        if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)",
        if (isDrag) initDragDur.toString() else initTapDur.toString()
    )
    val (rJit, jitEt) = fieldRow("随机抖动 px (0=不抖)", card.jitter.toString())
    postPanel.addView(pairRow(rDur, rJit))
    val swBlock = switchCard("阻塞（关=发出后立即执行后续积木）", card.blocking)
    postPanel.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

    fun applyPostModeUi(resetDur: Boolean) {
        tapBtn.setTextColor(if (!isDrag) Color.WHITE else colSub)
        tapBtn.background = if (!isDrag) rounded(ProgrammingActivity.COL_UNTIL, 8f) else rounded(Color.TRANSPARENT, 8f)
        dragBtn.setTextColor(if (isDrag) Color.WHITE else colSub)
        dragBtn.background = if (isDrag) rounded(ProgrammingActivity.COL_UNTIL, 8f) else rounded(Color.TRANSPARENT, 8f)
        btnB.visibility = if (isDrag) View.VISIBLE else View.GONE
        rJit.visibility = if (isDrag) View.GONE else View.VISIBLE
        swBlock.visibility = if (isDrag) View.GONE else View.VISIBLE
        (rDur.getChildAt(0) as? TextView)?.text = if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)"
        if (resetDur) {
            durEt.setText((if (isDrag) initDragDur else initTapDur).toString())
        }
        refreshPts()
    }
    tapBtn.setOnClickListener { if (isDrag) { isDrag = false; applyPostModeUi(true) } }
    dragBtn.setOnClickListener { if (!isDrag) { isDrag = true; if (selB.isBlank()) selB = selA; applyPostModeUi(true) } }
    btnA.setOnClickListener {
        val pref = if (cond.kind == "snap" && !cond.notFound) cond.snapId else ""
        choosePointForSnap(if (isDrag) "选择拖动起点" else "选择命中后点击点", pref, card) { ref ->
            selA = ref; refreshPts()
        }
    }
    btnB.setOnClickListener {
        val pref = if (cond.kind == "snap" && !cond.notFound) cond.snapId else ""
        choosePointForSnap("选择拖动终点", pref, card) { ref ->
            selB = ref; refreshPts()
        }
    }
    applyPostModeUi(false)
    postPanel.visibility = if (postClick) View.VISIBLE else View.GONE

    formDialog("delayUntil 设置", ProgrammingActivity.COL_UNTIL, box, {
        if (!validateCond()) return@formDialog false
        val time = timeEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val iv = ivEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        if (time == null || iv == null || time < 0 || iv < 0) {
            toast("时间/间隔请输入 ≥0 的整数"); return@formDialog false
        }
        if (postClick) {
            val dur = durEt.text.toString().trim().toIntOrNull()
            val jit = jitEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
            val allowed = allowedSnapIdsForDraft(card, cond)
            when {
                selA.isBlank() -> { toast(if (isDrag) "请选择起点" else "请选择点击点"); return@formDialog false }
                isDrag && selB.isBlank() -> { toast("请选择终点"); return@formDialog false }
                !PointRefs.isAllowedInScope(selA, allowed) || (isDrag && !PointRefs.isAllowedInScope(selB, allowed)) -> {
                    toast("所选瞄准点尚未在当前分支或本 wait 条件中检测，请重选"); return@formDialog false
                }
                dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); return@formDialog false }
                !isDrag && (jit == null || jit < 0) -> { toast("抖动请输入 ≥0 的整数 px"); return@formDialog false }
            }
        }
        true
    }) {
        cond.applyTo(card)
        card.maxTimeMs = (timeEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
        card.intervalMs = (ivEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
        card.postClick = postClick
        if (postClick) {
            card.dragMode = isDrag
            card.ptA = selA
            card.ptB = if (isDrag) selB else ""
            card.dur = (durEt.text.toString().trim().toIntOrNull() ?: if (isDrag) 300 else 40).coerceAtLeast(1)
            card.jitter = if (isDrag) 0 else (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.blocking = if (isDrag) true else swBlock.isChecked
        } else {
            card.ptA = ""
            card.ptB = ""
            card.dragMode = false
        }
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.editWhileClick(card: Card) {
    val box = formBox()
    val cond = CondEditState.from(card)
    var isDrag = card.dragMode
    var selA = card.ptA
    var selB = card.ptB
    val defs = AppPrefs.getDefaults(this)

    val validateCond = buildConditionSection(box, ProgrammingActivity.COL_WHILE, cond, allowNoneSnap = false) {
        if (cond.kind == "snap" && cond.snapId.isNotBlank()) {
            val s = flow.snapshots.firstOrNull { it.id == cond.snapId }
            if (s != null && s.rels.isNotEmpty() && PointRefs.parseRel(selA)?.first != cond.snapId) {
                selA = PointRefs.rel(s.id, s.rels[0].id)
                if (selB.isBlank()) selB = PointRefs.rel(s.id, (s.rels.getOrNull(1) ?: s.rels[0]).id)
            }
        }
    }

    val modeTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val tapBtn = text("单击", 13f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val dragBtn = text("拖动", 13f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    modeTray.addView(tapBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    modeTray.addView(dragBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    box.addView(modeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

    val btnA = selectRow("") {}
    val btnB = selectRow("") {}
    fun refreshPts() {
        btnA.text = (if (isDrag) "起点：" else "点击点：") + PointRefs.displayName(flow, selA) + "  ›"
        btnB.text = "终点：" + PointRefs.displayName(flow, selB) + "  ›"
    }
    box.addView(btnA, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
    box.addView(btnB, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    val initTapDur = if (!card.dragMode) card.dur else defs.tapDur
    val initDragDur = if (card.dragMode) card.dur else defs.dragDur
    val (rDur, durEt) = fieldRow(
        if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)",
        if (isDrag) initDragDur.toString() else initTapDur.toString()
    )
    val (rJit, jitEt) = fieldRow("随机抖动 px (0=不抖)", card.jitter.toString())
    box.addView(pairRow(rDur, rJit))
    val swBlock = switchCard("阻塞（关=并发）", card.blocking)
    box.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

    val (rRounds, roundsEt) = fieldRow("次数上限 (0=不限)", card.maxRounds.toString())
    val (rTime, timeEt) = fieldRow("时间上限 ms (0=不限)", card.maxTimeMs.toString())
    val (rIv, ivEt) = fieldRow("每次间隔 ms (0=不等)", card.intervalMs.toString())
    box.addView(pairRow(rRounds, rTime))
    box.addView(rIv)

    fun applyModeUi(resetDur: Boolean) {
        tapBtn.setTextColor(if (!isDrag) Color.WHITE else colSub)
        tapBtn.background = if (!isDrag) rounded(ProgrammingActivity.COL_WHILE, 8f) else rounded(Color.TRANSPARENT, 8f)
        dragBtn.setTextColor(if (isDrag) Color.WHITE else colSub)
        dragBtn.background = if (isDrag) rounded(ProgrammingActivity.COL_WHILE, 8f) else rounded(Color.TRANSPARENT, 8f)
        btnB.visibility = if (isDrag) View.VISIBLE else View.GONE
        rJit.visibility = if (isDrag) View.GONE else View.VISIBLE
        swBlock.visibility = if (isDrag) View.GONE else View.VISIBLE
        (rDur.getChildAt(0) as? TextView)?.text = if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)"
        if (resetDur) durEt.setText((if (isDrag) initDragDur else initTapDur).toString())
        refreshPts()
    }
    tapBtn.setOnClickListener { if (isDrag) { isDrag = false; applyModeUi(true) } }
    dragBtn.setOnClickListener { if (!isDrag) { isDrag = true; if (selB.isBlank()) selB = selA; applyModeUi(true) } }
    btnA.setOnClickListener {
        val pref = if (cond.kind == "snap" && !cond.notFound) cond.snapId else ""
        choosePointForSnap(if (isDrag) "选择拖动起点" else "选择点击坐标点", pref, card) { ref ->
            selA = ref; refreshPts()
        }
    }
    btnB.setOnClickListener {
        val pref = if (cond.kind == "snap" && !cond.notFound) cond.snapId else ""
        choosePointForSnap("选择拖动终点", pref, card) { ref ->
            selB = ref; refreshPts()
        }
    }
    applyModeUi(false)

    formDialog("while click 设置", ProgrammingActivity.COL_WHILE, box, {
        if (!validateCond()) return@formDialog false
        val dur = durEt.text.toString().trim().toIntOrNull()
        val jit = jitEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val rounds = roundsEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val time = timeEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val iv = ivEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val allowed = allowedSnapIdsForDraft(card, cond)
        when {
            selA.isBlank() -> { toast(if (isDrag) "请选择起点" else "请选择点击点"); false }
            isDrag && selB.isBlank() -> { toast("请选择终点"); false }
            !PointRefs.isAllowedInScope(selA, allowed) || (isDrag && !PointRefs.isAllowedInScope(selB, allowed)) -> {
                toast("所选瞄准点不属于当前条件或前文已检测快照"); false
            }
            dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); false }
            !isDrag && (jit == null || jit < 0) -> { toast("抖动请输入 ≥0 的整数 px"); false }
            rounds == null || time == null || iv == null || rounds < 0 || time < 0 || iv < 0 -> {
                toast("次数/时间/间隔请输入 ≥0 的整数"); false
            }
            else -> true
        }
    }) {
        val oldType = card.type
        cond.applyTo(card)
        card.type = oldType
        card.dragMode = isDrag
        card.ptA = selA
        card.ptB = if (isDrag) selB else ""
        card.dur = (durEt.text.toString().trim().toIntOrNull() ?: if (isDrag) 300 else 40).coerceAtLeast(1)
        card.jitter = if (isDrag) 0 else (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
        card.blocking = if (isDrag) true else swBlock.isChecked
        card.maxRounds = (roundsEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
        card.maxTimeMs = (timeEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
        card.intervalMs = (ivEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.editIfGoto(card: Card) {
    val box = formBox()
    var selType = if (card.type == "elifGoto") "elifGoto" else "ifGoto"
    var targetCursor = card.jumpLabel

    val typeTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val typeA = text("if goto（独立）", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val typeB = text("elif goto（接分支）", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    fun refreshType() {
        val isIf = selType == "ifGoto"
        typeA.setTextColor(if (isIf) Color.WHITE else colSub)
        typeA.background = if (isIf) rounded(ProgrammingActivity.COL_GOTO, 8f) else rounded(Color.TRANSPARENT, 8f)
        typeB.setTextColor(if (!isIf) Color.WHITE else colSub)
        typeB.background = if (!isIf) rounded(ProgrammingActivity.COL_GOTO, 8f) else rounded(Color.TRANSPARENT, 8f)
    }
    typeA.setOnClickListener { selType = "ifGoto"; refreshType() }
    typeB.setOnClickListener { selType = "elifGoto"; refreshType() }
    typeTray.addView(typeA, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    typeTray.addView(typeB, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    box.addView(typeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4f) })
    refreshType()

    val cond = CondEditState.from(card)
    val validateCond = buildConditionSection(box, ProgrammingActivity.COL_GOTO, cond, allowNoneSnap = true)

    val cursorBtn = selectRow("") {}
    fun refreshCursorLabel() {
        cursorBtn.text = "跳转到游标：" + (targetCursor.ifBlank { "请选择游标" }) + "  ›"
    }
    refreshCursorLabel()
    cursorBtn.setOnClickListener {
        chooseCursorDialog(targetCursor) { lbl ->
            targetCursor = lbl
            refreshCursorLabel()
        }
    }
    box.addView(cursorBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

    formDialog("$selType 设置", ProgrammingActivity.COL_GOTO, box, {
        if (!validateCond()) return@formDialog false
        if (targetCursor.isBlank()) { toast("请选择要跳转到的游标名称"); return@formDialog false }
        true
    }) {
        val changed = card.type != selType
        card.type = selType
        cond.applyTo(card)
        card.jumpLabel = targetCursor
        if (changed) applySwitchedBranchAttachState(card)
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.editGoto(card: Card) {
    val box = formBox()
    var selType = if (card.type == "elseGoto") "elseGoto" else "goto"
    var targetCursor = card.jumpLabel

    val typeTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val typeA = text("goto（独立）", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val typeB = text("else goto（接分支）", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(38f); setPadding(0, dp(6f), 0, dp(6f))
    }
    fun refreshType() {
        val isElse = selType == "elseGoto"
        typeA.setTextColor(if (!isElse) Color.WHITE else colSub)
        typeA.background = if (!isElse) rounded(ProgrammingActivity.COL_GOTO, 8f) else rounded(Color.TRANSPARENT, 8f)
        typeB.setTextColor(if (isElse) Color.WHITE else colSub)
        typeB.background = if (isElse) rounded(ProgrammingActivity.COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
    }
    typeA.setOnClickListener { selType = "goto"; refreshType() }
    typeB.setOnClickListener { selType = "elseGoto"; refreshType() }
    typeTray.addView(typeA, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    typeTray.addView(typeB, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    box.addView(typeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8f) })
    refreshType()

    val cursorBtn = selectRow("") {}
    fun refreshCursorLabel() {
        cursorBtn.text = "目标游标：" + (targetCursor.ifBlank { "请选择游标" }) + "  ›"
    }
    refreshCursorLabel()
    cursorBtn.setOnClickListener {
        chooseCursorDialog(targetCursor) { lbl ->
            targetCursor = lbl
            refreshCursorLabel()
        }
    }
    box.addView(cursorBtn)

    formDialog("$selType 设置", ProgrammingActivity.COL_GOTO, box, {
        if (targetCursor.isBlank()) { toast("请选择要跳转到的游标名称"); false } else true
    }) {
        val changed = card.type != selType
        card.type = selType
        card.jumpLabel = targetCursor
        if (changed) applySwitchedBranchAttachState(card)
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.editCursor(card: Card) {
    val box = formBox()
    val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    row.addView(text("游标标记名称（goto 可直接跳转到此处）", 12f, colSub, true).apply {
        setPadding(dp(2f), dp(6f), 0, dp(4f))
    })
    val oldLabel = card.jumpLabel
    val et = EditText(this).apply {
        setText(oldLabel)
        hint = "如：主循环、领奖起点"
        textSize = 14.5f
        setTextColor(colText)
        setHintTextColor(colMuted)
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        background = rounded(colSurfaceMuted, 10f, colBorder, 1.2f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        setSelection(text.length)
    }
    row.addView(et)
    box.addView(row)
    val swSync = switchCard("重命名时同步更新引用此游标的 goto", true)
    if (oldLabel.isNotBlank()) {
        box.addView(swSync, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
    }
    formDialog("游标标记设置", ProgrammingActivity.COL_CURSOR, box, {
        val nm = et.text.toString().trim()
        fun hasDuplicateCursor(cards: List<Card>): Boolean {
            for (c in cards) {
                if (c !== card && c.type == "cursor" && c.jumpLabel == nm) return true
                if (c.body.isNotEmpty() && hasDuplicateCursor(c.body)) return true
            }
            return false
        }
        when {
            nm.isEmpty() -> { toast("游标名称不能为空"); false }
            nm.length > 24 -> { toast("游标名称最多 24 字"); false }
            hasDuplicateCursor(flow.program) -> { toast("已有同名游标「$nm」，请换一个名称"); false }
            else -> true
        }
    }) {
        val newName = et.text.toString().trim()
        card.jumpLabel = newName
        if (oldLabel.isNotBlank() && newName != oldLabel && swSync.isChecked) {
            fun syncGotos(list: List<Card>) {
                for (c in list) {
                    if (c.type in listOf("goto", "ifGoto", "elifGoto", "elseGoto") && c.jumpLabel == oldLabel) {
                        c.jumpLabel = newName
                    }
                    if (c.body.isNotEmpty()) syncGotos(c.body)
                }
            }
            syncGotos(flow.program)
        }
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.chooseCursorDialog(current: String, onPick: (String) -> Unit) {
    val labels = collectCursorLabels()
    if (labels.isEmpty()) {
        toast("脚本里还没有「游标」积木，请先在「其他」页签添加游标标记")
        return
    }
    chooseItemDialog("选择目标游标", ProgrammingActivity.COL_GOTO, labels.map {
        if (it == current) "● $it" else it
    }) { idx ->
        onPick(labels[idx])
    }
}

// ---------------- 计数组件：赋值 / 自增自减 / 算式 ----------------

internal fun ProgrammingActivity.editVarSet(card: Card) {
    val box = formBox()
    var selVar = card.varName
    val varRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val varBtn = selectRow("") {}
    fun refreshVar() {
        varBtn.text = "变量：" + (selVar.ifBlank { "请选择变量" }) + "  ›"
    }
    refreshVar()
    varBtn.setOnClickListener {
        chooseVarPickerDialog { nm -> selVar = nm; refreshVar() }
    }
    val addVarBtn = text("＋ 新建", 12.5f, ProgrammingActivity.COL_VAR, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(42f); setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        val bg = if (isDarkTheme) 0xFF1E293B.toInt() else 0xFFF0F9FF.toInt()
        val brd = if (isDarkTheme) 0xFF0369A1.toInt() else 0xFF7DD3FC.toInt()
        background = roundedRipple(bg, 10f, 0x220284C7, brd, 1.1f)
        setOnClickListener {
            promptVarDialog(null) { v -> selVar = v.name; refreshVar() }
        }
    }
    varRow.addView(varBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    varRow.addView(addVarBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
    box.addView(varRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })

    val (rVal, valEt) = fieldRow("赋予数值", ScriptLogic.formatNum(card.varValue), signed = true, decimal = true)
    valEt.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
    box.addView(rVal)

    formDialog("赋值组件设置", ProgrammingActivity.COL_VAR, box, {
        val v = valEt.text.toString().trim().toDoubleOrNull()
        when {
            selVar.isBlank() -> { toast("请先选择或新建变量"); false }
            v == null -> { toast("请输入有效数值"); false }
            else -> true
        }
    }) {
        card.varName = selVar
        card.varValue = valEt.text.toString().trim().toDoubleOrNull() ?: 0.0
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.editVarStep(card: Card) {
    val box = formBox()
    var selVar = card.varName
    val varRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val varBtn = selectRow("") {}
    fun refreshVar() {
        varBtn.text = "计数变量：" + (selVar.ifBlank { "请选择变量" }) + "  ›"
    }
    refreshVar()
    varBtn.setOnClickListener {
        chooseVarPickerDialog { nm -> selVar = nm; refreshVar() }
    }
    val addVarBtn = text("＋ 新建", 12.5f, ProgrammingActivity.COL_VAR, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(42f); setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        val bg = if (isDarkTheme) 0xFF1E293B.toInt() else 0xFFF0F9FF.toInt()
        val brd = if (isDarkTheme) 0xFF0369A1.toInt() else 0xFF7DD3FC.toInt()
        background = roundedRipple(bg, 10f, 0x220284C7, brd, 1.1f)
        setOnClickListener {
            promptVarDialog(null) { v -> selVar = v.name; refreshVar() }
        }
    }
    varRow.addView(varBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    varRow.addView(addVarBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
    box.addView(varRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })

    val (rDelta, deltaEt) = fieldRow("增量步长（正数=自增，负数=自减）", ScriptLogic.formatNum(card.varDelta), signed = true, decimal = true)
    deltaEt.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
    box.addView(rDelta)

    val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for (step in listOf("+1" to "1", "-1" to "-1", "+10" to "10", "-10" to "-10")) {
        val chip = text(step.first, 12.5f, colPrimaryInk, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(36f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            background = roundedRipple(colPrimarySoft, 8f, 0x221D4ED8, colPrimaryBorder, 1f)
            setOnClickListener { deltaEt.setText(step.second); deltaEt.setSelection(step.second.length) }
        }
        quickRow.addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (quickRow.childCount > 0) marginStart = dp(6f)
        })
    }
    box.addView(quickRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    formDialog("自增 / 自减组件设置", ProgrammingActivity.COL_VAR, box, {
        val dv = deltaEt.text.toString().trim().toDoubleOrNull()
        when {
            selVar.isBlank() -> { toast("请先选择或新建变量"); false }
            dv == null -> { toast("请输入有效步长"); false }
            else -> true
        }
    }) {
        card.varName = selVar
        card.varDelta = deltaEt.text.toString().trim().toDoubleOrNull() ?: 1.0
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.editVarExpr(card: Card) {
    val box = formBox()
    var selVar = card.varName
    val varRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val varBtn = selectRow("") {}
    fun refreshVar() {
        varBtn.text = "结果写入变量：" + (selVar.ifBlank { "请选择变量" }) + "  ›"
    }
    refreshVar()
    varBtn.setOnClickListener {
        chooseVarPickerDialog { nm -> selVar = nm; refreshVar() }
    }
    val addVarBtn = text("＋ 新建", 12.5f, ProgrammingActivity.COL_VAR, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(42f); setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        val bg = if (isDarkTheme) 0xFF1E293B.toInt() else 0xFFF0F9FF.toInt()
        val brd = if (isDarkTheme) 0xFF0369A1.toInt() else 0xFF7DD3FC.toInt()
        background = roundedRipple(bg, 10f, 0x220284C7, brd, 1.1f)
        setOnClickListener {
            promptVarDialog(null) { v -> selVar = v.name; refreshVar() }
        }
    }
    varRow.addView(varBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    varRow.addView(addVarBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
    box.addView(varRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })

    box.addView(text("合法运算式（支持 + - * / % ( )、变量名、变量名.次数）", 12f, colSub, true).apply {
        setPadding(dp(2f), dp(10f), 0, dp(4f))
    })
    val exprEt = EditText(this).apply {
        setText(card.expr)
        hint = "例：(次数A + 1) * 2"
        textSize = 14f
        setTextColor(colText)
        setHintTextColor(colMuted)
        inputType = InputType.TYPE_CLASS_TEXT
        background = rounded(colSurfaceMuted, 10f, colBorder, 1.2f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        setSelection(text.length)
    }
    box.addView(exprEt)

    val statusTv = text("", 11.5f, colSub, true).apply {
        setPadding(dp(4f), dp(6f), dp(4f), dp(2f))
    }
    fun refreshExprStatus() {
        val known = flow.variables.map { it.name }.toSet()
        val res = ExprEval.validate(exprEt.text.toString(), known)
        if (res.ok) {
            statusTv.text = "✓ 算式合法"
            statusTv.setTextColor(0xFF16A34A.toInt())
        } else {
            statusTv.text = "✕ ${res.error}"
            statusTv.setTextColor(ProgrammingActivity.COL_BREAK)
        }
    }
    exprEt.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { refreshExprStatus() }
    })
    box.addView(statusTv)
    refreshExprStatus()

    // 快捷插入变量/次数/运算符条
    val tokenRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun insertToken(tok: String) {
        val cur = exprEt.text
        val st = exprEt.selectionStart.coerceAtLeast(0)
        val ed = exprEt.selectionEnd.coerceAtLeast(0)
        cur.replace(minOf(st, ed), maxOf(st, ed), tok)
    }
    for (op in listOf(" + ", " - ", " * ", " / ", " % ", "(", ")")) {
        tokenRow.addView(text(op.trim(), 12.5f, colText, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(34f)
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            background = roundedRipple(colSurfaceMuted, 7f, 0x1A0F172A, colBorder, 1f)
            setOnClickListener { insertToken(op) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(5f) })
    }
    for (v in flow.variables) {
        tokenRow.addView(text(v.name, 12f, ProgrammingActivity.COL_VAR, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(34f)
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            background = roundedRipple(colPrimarySoft, 7f, 0x220284C7, colPrimaryBorder, 1f)
            setOnClickListener { insertToken(v.name) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(5f) })
        tokenRow.addView(text("${v.name}.次数", 12f, ProgrammingActivity.COL_WHILE, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(34f)
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            background = roundedRipple(colPrimarySoft, 7f, 0x227C3AED, colPrimaryBorder, 1f)
            setOnClickListener { insertToken("${v.name}.次数") }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(5f) })
    }
    box.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(tokenRow)
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    formDialog("算式组件设置", ProgrammingActivity.COL_VAR, box, {
        val known = flow.variables.map { it.name }.toSet()
        val res = ExprEval.validate(exprEt.text.toString(), known)
        when {
            selVar.isBlank() -> { toast("请选择结果写入的变量"); false }
            !res.ok -> { toast(res.error); false }
            else -> true
        }
    }) {
        card.varName = selVar
        card.expr = exprEt.text.toString().trim()
        save(); rebuild()
    }
}

internal fun ProgrammingActivity.chooseVarPickerDialog(onPick: (String) -> Unit) {
    if (flow.variables.isEmpty()) {
        promptVarDialog(null) { created -> onPick(created.name) }
        return
    }
    val labels = flow.variables.map { "${it.name}（初值 ${ScriptLogic.formatNum(it.initialValue)}）" }
    chooseItemDialog("选择变量 / 计数器", ProgrammingActivity.COL_VAR, labels) { idx ->
        onPick(flow.variables[idx].name)
    }
}

internal fun ProgrammingActivity.promptVarDialog(existing: VarDef?, onDone: (VarDef) -> Unit) {
    val box = formBox()
    val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    row.addView(text("变量名称（仅支持字母/数字/下划线/中文，不能含空格与运算符）", 12f, colSub, true).apply {
        setPadding(dp(2f), dp(6f), 0, dp(4f))
    })
    val suggested = existing?.name ?: store.uniqueVarName(flow, "计数")
    val nameEt = EditText(this).apply {
        setText(suggested)
        hint = "如：计数1、金币数"
        textSize = 14.5f
        setTextColor(colText)
        setHintTextColor(colMuted)
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        background = rounded(colSurfaceMuted, 10f, colBorder, 1.2f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        setSelection(text.length)
    }
    row.addView(nameEt)
    box.addView(row)

    val (rInit, initEt) = fieldRow(
        "脚本启动时的初始值",
        ScriptLogic.formatNum(existing?.initialValue ?: 0.0),
        signed = true,
        decimal = true
    )
    initEt.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
    box.addView(rInit)

    formDialog(if (existing == null) "新建变量 / 计数器" else "编辑变量", ProgrammingActivity.COL_VAR, box, {
        val nm = nameEt.text.toString().trim()
        val iv = initEt.text.toString().trim().toDoubleOrNull()
        val validName = nm.isNotEmpty() && nm != "runs" && nm != "次数" &&
            nm.all { it == '_' || it == '$' || it.isLetterOrDigit() || it.code >= 0x4E00 } &&
            !(nm[0].isDigit())
        val dup = flow.variables.any { it.id != existing?.id && it.name == nm }
        when {
            !validName -> { toast("变量名请用中文/字母/下划线开头，且勿用 runs/次数 或运算符"); false }
            dup -> { toast("已有同名变量「$nm」"); false }
            iv == null -> { toast("初始值请输入有效数字"); false }
            else -> true
        }
    }) {
        val nm = nameEt.text.toString().trim()
        val iv = initEt.text.toString().trim().toDoubleOrNull() ?: 0.0
        val out = if (existing == null) {
            VarDef(id = store.nextVarId(flow), name = nm, initialValue = iv).also {
                flow.variables.add(it)
            }
        } else {
            val oldName = existing.name
            existing.name = nm
            existing.initialValue = iv
            if (oldName != nm) {
                fun renameRefs(cards: List<Card>) {
                    for (c in cards) {
                        if (c.varName == oldName) c.varName = nm
                        if (c.type == "varExpr" && c.expr.isNotBlank()) {
                            c.expr = ExprEval.replaceVarName(c.expr, oldName, nm)
                        }
                        if (c.body.isNotEmpty()) renameRefs(c.body)
                    }
                }
                renameRefs(flow.program)
                flow.events.forEach { ev ->
                    ev.items.forEach { if (it.kind == "var" && it.varCond.varName == oldName) it.varCond.varName = nm }
                }
            }
            existing
        }
        save(); rebuild()
        onDone(out)
    }
}

internal fun ProgrammingActivity.openVarManagerDialog(onChanged: (() -> Unit)? = null) {
    val (dlg, rootCard) = styledCardDialog("变量与计数器管理", ProgrammingActivity.COL_VAR)
    val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, 0) }
    fun renderVars() {
        listBox.removeAllViews()
        if (flow.variables.isEmpty()) {
            listBox.addView(text("暂无变量\n点击下方「＋ 新建变量」后，即可在赋值、计步、算式和条件判断中使用", 13f, colMuted).apply {
                gravity = Gravity.CENTER; setPadding(dp(8f), dp(18f), dp(8f), dp(18f))
            })
            return
        }
        for (v in flow.variables) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(colSurfaceMuted, 10f, colBorder, 1f)
                setPadding(dp(12f), dp(9f), dp(10f), dp(9f))
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(text(v.name, 14f, colText, true))
            info.addView(text("初始值：${ScriptLogic.formatNum(v.initialValue)}", 11.5f, colSub))
            row.addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(text("编辑", 12f, ProgrammingActivity.COL_VAR, true).apply {
                setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                background = roundedRipple(colSurface, 8f, 0x1A0284C7, colBorder, 1f)
                setOnClickListener {
                    promptVarDialog(v) { renderVars(); onChanged?.invoke() }
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6f) })
            row.addView(text("删除", 12f, ProgrammingActivity.COL_BREAK, true).apply {
                setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                background = roundedRipple(colSurface, 8f, 0x1ADC2626, colBorder, 1f)
                setOnClickListener {
                    val deletedName = v.name
                    flow.variables.removeAll { it.id == v.id }
                    fun clearVarRefs(cards: List<Card>) {
                        for (c in cards) {
                            if (c.varName == deletedName) c.varName = ""
                            if (c.body.isNotEmpty()) clearVarRefs(c.body)
                        }
                    }
                    clearVarRefs(flow.program)
                    flow.events.forEach { ev ->
                        ev.items.forEach {
                            if (it.kind == "var" && it.varCond.varName == deletedName) {
                                it.varCond.varName = ""
                            }
                        }
                    }
                    save(); rebuild(); renderVars(); onChanged?.invoke()
                }
            })
            listBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        }
    }
    renderVars()
    val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(listBox) }
    val h = if (flow.variables.size > 4) (resources.displayMetrics.heightPixels * 0.42f).toInt() else WRAP_CONTENT
    rootCard.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, h))

    val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12f), 0, 0) }
    foot.addView(text("＋ 新建变量", 13.5f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        background = roundedRipple(ProgrammingActivity.COL_VAR, 10f, 0x33FFFFFF, 0xFF0369A1.toInt(), 1.1f)
        setOnClickListener {
            promptVarDialog(null) { renderVars(); onChanged?.invoke() }
        }
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    foot.addView(text("完成", 13.5f, colText, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
        background = roundedRipple(if (isDarkTheme) colSurfaceMuted else colSurface, 10f, 0x1A0F172A, colBorder, 1.1f)
        setOnClickListener { dlg.dismiss() }
    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
    rootCard.addView(foot)
    dlg.show()
}

// ---------------- 布尔事件组件管理器 & 编辑器 ----------------

internal fun ProgrammingActivity.chooseEventPickerDialog(onPick: (String) -> Unit) {
    if (flow.events.isEmpty()) {
        openEventEditorDialog(null) { created -> onPick(created.id) }
        return
    }
    val labels = flow.events.map { "${it.name.ifBlank { it.id }}（${ScriptLogic.formatEventSummary(flow, it)}）" }
    chooseItemDialog("选择布尔事件", ProgrammingActivity.COL_EVENT, labels) { idx ->
        onPick(flow.events[idx].id)
    }
}

internal fun ProgrammingActivity.openEventManagerDialog(onPicked: ((String) -> Unit)? = null) {
    val (dlg, rootCard) = styledCardDialog("布尔事件管理（与/或/非组合）", ProgrammingActivity.COL_EVENT)
    val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, 0) }
    fun renderEvents() {
        listBox.removeAllViews()
        if (flow.events.isEmpty()) {
            listBox.addView(text("暂无布尔事件\n可把多个「快照检测」和「计数/变量」组合成一个布尔事件用于 if / while / delayUntil / if goto", 12.5f, colMuted).apply {
                gravity = Gravity.CENTER; setPadding(dp(8f), dp(18f), dp(8f), dp(18f))
            })
            return
        }
        for (ev in flow.events) {
            val cardWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(colSurfaceMuted, 10f, colBorder, 1f)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            }
            cardWrap.addView(text(ev.name.ifBlank { ev.id }, 14f, colText, true))
            cardWrap.addView(text(ScriptLogic.formatEventSummary(flow, ev), 11.5f, colSub).apply {
                setPadding(0, dp(3f), 0, dp(8f))
            })
            val ops = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (onPicked != null) {
                ops.addView(text("选用", 12f, Color.WHITE, true).apply {
                    setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                    background = roundedRipple(ProgrammingActivity.COL_EVENT, 8f)
                    setOnClickListener { dlg.dismiss(); onPicked(ev.id) }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6f) })
            }
            ops.addView(text("编辑", 12f, ProgrammingActivity.COL_EVENT, true).apply {
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                background = roundedRipple(colSurface, 8f, 0x1A7C3AED, colBorder, 1f)
                setOnClickListener {
                    openEventEditorDialog(ev) { renderEvents() }
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6f) })
            ops.addView(text("删除", 12f, ProgrammingActivity.COL_BREAK, true).apply {
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                background = roundedRipple(colSurface, 8f, 0x1ADC2626, colBorder, 1f)
                setOnClickListener {
                    flow.events.removeAll { it.id == ev.id }
                    Flow.sanitizeReferences(flow)
                    save(); rebuild(); renderEvents()
                }
            })
            cardWrap.addView(ops)
            listBox.addView(cardWrap, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7f) })
        }
    }
    renderEvents()
    val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(listBox) }
    val h = if (flow.events.size > 3) (resources.displayMetrics.heightPixels * 0.44f).toInt() else WRAP_CONTENT
    rootCard.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, h))

    val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12f), 0, 0) }
    foot.addView(text("＋ 新建事件", 13.5f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        background = roundedRipple(ProgrammingActivity.COL_EVENT, 10f, 0x33FFFFFF, 0xFF5B21B6.toInt(), 1.1f)
        setOnClickListener {
            openEventEditorDialog(null) { renderEvents() }
        }
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    foot.addView(text("完成", 13.5f, colText, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
        background = roundedRipple(if (isDarkTheme) colSurfaceMuted else colSurface, 10f, 0x1A0F172A, colBorder, 1.1f)
        setOnClickListener { dlg.dismiss() }
    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
    rootCard.addView(foot)
    dlg.show()
}

internal fun ProgrammingActivity.openEventEditorDialog(existing: EventDef?, onSaved: (EventDef) -> Unit) {
    val box = formBox()
    val items = existing?.items?.map {
        it.copy(varCond = it.varCond.copy())
    }?.toMutableList() ?: mutableListOf()
    var logic = if (existing?.logic == "OR") "OR" else "AND"
    var globalNegate = existing?.negate ?: false

    box.addView(text("事件名称", 12f, colSub, true).apply { setPadding(dp(2f), dp(6f), 0, dp(4f)) })
    val nameEt = EditText(this).apply {
        setText(existing?.name ?: store.uniqueEventName(flow, "事件"))
        textSize = 14.5f
        setTextColor(colText)
        setHintTextColor(colMuted)
        setSingleLine(true)
        background = rounded(colSurfaceMuted, 10f, colBorder, 1.2f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
    }
    box.addView(nameEt)

    val logicTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val andBtn = text("全部满足 (与 AND)", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    val orBtn = text("任一满足 (或 OR)", 12.5f, colSub, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(36f); setPadding(0, dp(6f), 0, dp(6f))
    }
    fun refreshLogic() {
        val isAnd = logic != "OR"
        andBtn.setTextColor(if (isAnd) Color.WHITE else colSub)
        andBtn.background = if (isAnd) rounded(ProgrammingActivity.COL_EVENT, 8f) else rounded(Color.TRANSPARENT, 8f)
        orBtn.setTextColor(if (!isAnd) Color.WHITE else colSub)
        orBtn.background = if (!isAnd) rounded(ProgrammingActivity.COL_EVENT, 8f) else rounded(Color.TRANSPARENT, 8f)
    }
    andBtn.setOnClickListener { logic = "AND"; refreshLogic() }
    orBtn.setOnClickListener { logic = "OR"; refreshLogic() }
    logicTray.addView(andBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    logicTray.addView(orBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    box.addView(logicTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
    refreshLogic()

    val swGlobalNot = switchCard("对事件结果整体取反（非 NOT）", globalNegate) { globalNegate = it }
    box.addView(swGlobalNot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    val itemsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun itemLabel(it: EventItem): String {
        val prefix = if (it.negate) "非 " else ""
        return when (it.kind) {
            "var" -> prefix + ScriptLogic.formatVarCondShort(it.varCond.varName, it.varCond.targetMode, it.varCond.cmpOp, it.varCond.cmpValue)
            else -> {
                val nm = flow.snapshots.firstOrNull { s -> s.id == it.snapId }?.name?.ifBlank { null } ?: "未选快照"
                prefix + "检测到「$nm」"
            }
        }
    }

    fun renderItems() {
        itemsBox.removeAllViews()
        if (items.isEmpty()) {
            itemsBox.addView(text("还没有事件子条件，请点击下方按钮添加快照或计数条件", 12f, colMuted).apply {
                gravity = Gravity.CENTER; setPadding(dp(8f), dp(14f), dp(8f), dp(14f))
                background = rounded(colSurfaceMuted, 9f, colBorder, 1f)
            })
            return
        }
        items.forEachIndexed { idx, it ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(colSurfaceMuted, 9f, colBorder, 1f)
                setPadding(dp(10f), dp(8f), dp(8f), dp(8f))
            }
            row.addView(text(itemLabel(it), 12.5f, colText, true).apply {
                setOnClickListener { _ ->
                    if (it.kind == "snap") {
                        chooseSnapshot("更换快照", allowNone = false) { sid -> it.snapId = sid; renderItems() }
                    } else {
                        promptEventVarItemDialog(it.varCond) { vc -> it.varCond = vc; renderItems() }
                    }
                }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(text(if (it.negate) "NOT ✓" else "NOT", 11.5f, if (it.negate) Color.WHITE else colSub, true).apply {
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = rounded(if (it.negate) ProgrammingActivity.COL_BREAK else colSurface, 7f, colBorder, 1f)
                setOnClickListener { _ -> it.negate = !it.negate; renderItems() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6f) })
            row.addView(text("✕", 12f, ProgrammingActivity.COL_BREAK, true).apply {
                setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
                setOnClickListener { items.removeAt(idx); renderItems() }
            })
            itemsBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        }
    }
    box.addView(itemsBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
    renderItems()

    val addRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    addRow.addView(text("＋ 快照条件", 12.5f, ProgrammingActivity.COL_BRANCH, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(40f); setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        val bg = if (isDarkTheme) 0xFF3F1D0E.toInt() else 0xFFFFF7ED.toInt()
        background = roundedRipple(bg, 9f, 0x22EA580C, 0xFFFB923C.toInt(), 1.1f)
        setOnClickListener {
            chooseSnapshot("添加到事件的快照", allowNone = false) { sid ->
                items.add(EventItem(kind = "snap", snapId = sid))
                renderItems()
            }
        }
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    addRow.addView(text("＋ 变量 / 次数条件", 12.5f, ProgrammingActivity.COL_VAR, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(40f); setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        val bg = if (isDarkTheme) 0xFF1E293B.toInt() else 0xFFF0F9FF.toInt()
        background = roundedRipple(bg, 9f, 0x220284C7, 0xFF38BDF8.toInt(), 1.1f)
        setOnClickListener {
            promptEventVarItemDialog(null) { vc ->
                items.add(EventItem(kind = "var", varCond = vc))
                renderItems()
            }
        }
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
    box.addView(addRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

    formDialog(if (existing == null) "新建布尔事件" else "编辑布尔事件", ProgrammingActivity.COL_EVENT, box, {
        val nm = nameEt.text.toString().trim()
        when {
            nm.isEmpty() -> { toast("事件名称不能为空"); false }
            items.isEmpty() -> { toast("请至少添加 1 条子条件"); false }
            else -> true
        }
    }) {
        val nm = nameEt.text.toString().trim()
        val out = if (existing == null) {
            EventDef(id = store.nextEventId(flow), name = nm, logic = logic, negate = globalNegate, items = items).also {
                flow.events.add(it)
            }
        } else {
            existing.name = nm
            existing.logic = logic
            existing.negate = globalNegate
            existing.items = items
            existing
        }
        save(); rebuild()
        onSaved(out)
    }
}

private fun ProgrammingActivity.promptEventVarItemDialog(existing: VarCond?, onSaved: (VarCond) -> Unit) {
    val box = formBox()
    var selVar = existing?.varName ?: flow.variables.firstOrNull()?.name ?: ""
    var mode = existing?.targetMode ?: "value"
    var op = ScriptLogic.normalizeCmpOp(existing?.cmpOp ?: "==")

    val varBtn = selectRow("变量：" + (selVar.ifBlank { "请选择" }) + "  ›") {}
    varBtn.setOnClickListener {
        chooseVarPickerDialog { nm ->
            selVar = nm
            varBtn.text = "变量：$nm  ›"
        }
    }
    box.addView(varBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })

    val modeTray = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(colPanel, 10f, colBorder, 1f)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
    }
    val mVal = text("变量值", 12.5f, colSub, true).apply { gravity = Gravity.CENTER; minHeight = dp(36f) }
    val mRuns = text("运行次数 (.次数)", 12.5f, colSub, true).apply { gravity = Gravity.CENTER; minHeight = dp(36f) }
    fun refreshMode() {
        val r = mode == "runs"
        mVal.setTextColor(if (!r) Color.WHITE else colSub)
        mVal.background = if (!r) rounded(ProgrammingActivity.COL_VAR, 8f) else rounded(Color.TRANSPARENT, 8f)
        mRuns.setTextColor(if (r) Color.WHITE else colSub)
        mRuns.background = if (r) rounded(ProgrammingActivity.COL_VAR, 8f) else rounded(Color.TRANSPARENT, 8f)
    }
    mVal.setOnClickListener { mode = "value"; refreshMode() }
    mRuns.setOnClickListener { mode = "runs"; refreshMode() }
    modeTray.addView(mVal, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    modeTray.addView(mRuns, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
    box.addView(modeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
    refreshMode()

    val opRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val btns = ArrayList<Pair<String, TextView>>()
    fun refreshOps() {
        for ((k, tv) in btns) {
            val act = op == k
            tv.setTextColor(if (act) Color.WHITE else colText)
            tv.background = if (act) rounded(ProgrammingActivity.COL_VAR, 8f) else rounded(colSurfaceMuted, 8f, colBorder, 1f)
        }
    }
    for (k in ScriptLogic.CMP_OPS) {
        val tv = text(k, 13f, colText, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(36f)
            setOnClickListener { op = k; refreshOps() }
        }
        btns.add(k to tv)
        opRow.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (opRow.childCount > 0) marginStart = dp(4f)
        })
    }
    refreshOps()
    box.addView(opRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

    val (rVal, valEt) = fieldRow("比较值", ScriptLogic.formatNum(existing?.cmpValue ?: 0.0), signed = true, decimal = true)
    valEt.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
    box.addView(rVal)

    formDialog("事件变量/次数条件", ProgrammingActivity.COL_VAR, box, {
        val v = valEt.text.toString().trim().toDoubleOrNull()
        when {
            selVar.isBlank() -> { toast("请选择变量"); false }
            v == null -> { toast("请输入有效数值"); false }
            else -> true
        }
    }) {
        onSaved(VarCond(selVar, mode, op, valEt.text.toString().trim().toDoubleOrNull() ?: 0.0))
    }
}
