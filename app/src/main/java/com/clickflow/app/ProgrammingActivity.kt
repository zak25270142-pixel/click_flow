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

    internal lateinit var store: FlowStore
    internal lateinit var flow: Flow
    private var root: LinearLayout? = null
    private lateinit var scriptList: LinearLayout
    private var scriptScroll: ScrollView? = null
    private var currentTab = 0
    private var loadGen = 0

    internal val d by lazy { resources.displayMetrics.density }
    internal fun dp(v: Float): Int = (v * d + 0.5f).toInt()
    private val slopPx by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    private val colBg get() = getColor(R.color.cf_bg)
    internal val colSurface get() = getColor(R.color.cf_surface)
    internal val colSurfaceMuted get() = getColor(R.color.cf_surface_muted)
    internal val colText get() = getColor(R.color.cf_text)
    internal val colSub get() = getColor(R.color.cf_text_secondary)
    internal val colMuted get() = getColor(R.color.cf_text_muted)
    internal val colBorder get() = getColor(R.color.cf_divider)
    private val colDividerSoft get() = getColor(R.color.cf_divider_soft)
    private val colOutlineStroke get() = getColor(R.color.cf_btn_outline_stroke)
    internal val colPrimary get() = getColor(R.color.cf_primary)
    internal val colPrimaryDark get() = getColor(R.color.cf_primary_dark)
    internal val colPrimarySoft get() = getColor(R.color.cf_primary_soft)
    internal val colPrimaryInk get() = getColor(R.color.cf_primary_ink)
    internal val colPrimaryBorder get() = getColor(R.color.cf_primary_border)
    internal val colPanel get() = getColor(R.color.cf_panel)
    internal val isDarkTheme get() = AppPrefs.isDark(this)

    private var editingFuncId: String? = null
    private val activeFuncId: String? get() = editingFuncId ?: store.editingFuncId

    companion object {
        const val EXTRA_FUNC_ID = "func_id"

        // 经典高对比 Scratch 语义配色
        val COL_DELAY = 0xFF64748B.toInt()
        val COL_TAP = 0xFF3B82F6.toInt()
        val COL_DRAG = 0xFF059669.toInt()
        val COL_BRANCH = 0xFFEA580C.toInt()
        val COL_UNTIL = 0xFF0D9488.toInt()
        val COL_WHILE = 0xFF7C3AED.toInt()
        val COL_FUNC = 0xFFDB2777.toInt()
        val COL_BREAK = 0xFFDC2626.toInt()
        val COL_CONTINUE = 0xFF0284C7.toInt()
        val COL_VAR = 0xFF0284C7.toInt()
        val COL_EVENT = 0xFF6D28D9.toInt()
        val COL_CURSOR = 0xFF0F766E.toInt()
        val COL_GOTO = 0xFFD97706.toInt()

        const val DRAG_LABEL = "cfcard"
    }

    private data class BlockTheme(
        val fill: Int,
        val stroke: Int,
        val pillFg: Int,
        val tag: String,
        val isCap: Boolean = false
    )

    private fun blockTheme(type: String): BlockTheme = when (type) {
        "delay" -> BlockTheme(COL_DELAY, 0xFF475569.toInt(), 0xFF1E293B.toInt(), "delay")
        "tap" -> BlockTheme(COL_TAP, 0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt(), "点击")
        "drag" -> BlockTheme(COL_DRAG, 0xFF047857.toInt(), 0xFF065F46.toInt(), "拖动")
        "path" -> BlockTheme(COL_DRAG, 0xFF047857.toInt(), 0xFF065F46.toInt(), "拖动")
        "func" -> BlockTheme(COL_FUNC, 0xFF9D174D.toInt(), 0xFF831843.toInt(), "func")
        "if" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "if")
        "elif" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "elif")
        "else" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "else")
        "clickIf" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "click if")
        "elseClickIf" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "else click if")
        "elseClick" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "else click")
        "delayUntil" -> BlockTheme(COL_UNTIL, 0xFF115E59.toInt(), 0xFF115E59.toInt(), "delayUntil")
        "while" -> BlockTheme(COL_WHILE, 0xFF5B21B6.toInt(), 0xFF4C1D95.toInt(), "while")
        "whileClick" -> BlockTheme(COL_WHILE, 0xFF5B21B6.toInt(), 0xFF4C1D95.toInt(), "while click")
        "multiTap" -> BlockTheme(COL_WHILE, 0xFF5B21B6.toInt(), 0xFF4C1D95.toInt(), "连点")
        "varSet" -> BlockTheme(COL_VAR, 0xFF0369A1.toInt(), 0xFF075985.toInt(), "赋值")
        "varStep" -> BlockTheme(COL_VAR, 0xFF0369A1.toInt(), 0xFF075985.toInt(), "计步")
        "varExpr" -> BlockTheme(COL_VAR, 0xFF0369A1.toInt(), 0xFF075985.toInt(), "算式")
        "cursor" -> BlockTheme(COL_CURSOR, 0xFF115E59.toInt(), 0xFF134E4A.toInt(), "游标")
        "goto" -> BlockTheme(COL_GOTO, 0xFFB45309.toInt(), 0xFF78350F.toInt(), "goto", isCap = true)
        "ifGoto" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "if goto")
        "elifGoto" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "elif goto")
        "elseGoto" -> BlockTheme(COL_BRANCH, 0xFFC2410C.toInt(), 0xFF7C2D12.toInt(), "else goto")
        "break" -> BlockTheme(COL_BREAK, 0xFF991B1B.toInt(), 0xFF991B1B.toInt(), "break", isCap = true)
        "continue" -> BlockTheme(COL_CONTINUE, 0xFF075985.toInt(), 0xFF075985.toInt(), "continue", isCap = true)
        else -> BlockTheme(COL_DELAY, 0xFF475569.toInt(), 0xFF1E293B.toInt(), type)
    }

    private data class Sample(val type: String, val label: String, val funcId: String = "")

    private data class BlockRef(val list: MutableList<Card>, val index: Int)

    private val blockRefs = IdentityHashMap<Card, BlockRef>()
    private val listToPanel = IdentityHashMap<MutableList<Card>, LinearLayout>()
    private val panelToList = IdentityHashMap<LinearLayout, MutableList<Card>>()
    /** 记录 panel 内每个子 View 对应的列表起始索引，便于合并式 if-elif-else 精准定位拖拽指示条 */
    private val viewStartIdx = IdentityHashMap<View, Int>()
    private val cardViews = IdentityHashMap<Card, Pair<ScratchInteractiveBlock, Int>>()

    private var activeEditCard: Card? = null
    private var activeChainDropView: ScratchBranchChainLayout? = null
    private var lastPaletteTapKey: String = ""
    private var lastPaletteTapMs: Long = 0L
    private val dragScrollHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoScrollVel = 0
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            val sv = scriptScroll
            val vel = autoScrollVel
            if (sv != null && vel != 0 && dragCard != null) {
                sv.scrollBy(0, vel)
                dragScrollHandler.postDelayed(this, 16L)
            }
        }
    }

    private var dragCard: Card? = null
    private var dragNew = false
    private var dragView: View? = null
    private var dragSrcList: MutableList<Card>? = null
    private var dragSrcIdx = -1
    private var dragCount = 1
    private var dragSingleArm = false
    private var indicator: View? = null
    private var dropList: MutableList<Card>? = null
    private var dropIndex = -1

    private var initialFlowJson: String = ""
    private var completedExplicitly = false
    private var discardingChanges = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = FlowStore(this)
        editingFuncId = intent.getStringExtra(EXTRA_FUNC_ID)?.takeIf { it.isNotBlank() }
        loadFlowFromStore()
        initialFlowJson = snapshotFlowJson()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackNavigation()
            }
        })
        rebuild()
    }

    private fun snapshotFlowJson(): String = try {
        flow.toJson().toString()
    } catch (_: Throwable) {
        ""
    }

    private fun isDirty(): Boolean {
        if (initialFlowJson.isEmpty()) return false
        return snapshotFlowJson() != initialFlowJson
    }

    private fun handleBackNavigation() {
        if (!completedExplicitly && isDirty()) {
            showUnsavedBackDialog()
            return
        }
        completedExplicitly = true
        save()
        finish()
    }

    private fun showUnsavedBackDialog() {
        val (dlg, card) = styledCardDialog("是否保存修改？", colPrimary)
        card.addView(text("当前编程页有未点「完成」的修改，返回前要如何处理？", 13.5f, colSub).apply {
            setPadding(0, dp(12f), 0, dp(6f))
            setLineSpacing(dp(2f).toFloat(), 1.15f)
        })
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14f), 0, 0)
        }
        val discardInk = if (isDarkTheme) 0xFFFCA5A5.toInt() else 0xFFB91C1C.toInt()
        val discardBg = if (isDarkTheme) 0xFF3B1A1D.toInt() else 0xFFFEF2F2.toInt()
        val discardBorder = if (isDarkTheme) 0xFF7F1D1D.toInt() else 0xFFFECACA.toInt()
        foot.addView(text("放弃修改", 12.5f, discardInk, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(11f), dp(9f), dp(11f), dp(9f))
            background = roundedRipple(discardBg, 10f, 0x22EF4444, discardBorder, 1.2f)
            setOnClickListener {
                dlg.dismiss()
                discardingChanges = true
                completedExplicitly = true
                if (initialFlowJson.isNotEmpty()) {
                    try {
                        flow = Flow.fromJson(org.json.JSONObject(initialFlowJson))
                        save()
                    } catch (_: Throwable) {}
                }
                finish()
            }
        })
        foot.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val cancelBg = if (isDarkTheme) colSurfaceMuted else colSurface
        foot.addView(text("继续编辑", 12.5f, colText, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(11f), dp(9f), dp(11f), dp(9f))
            background = roundedRipple(cancelBg, 10f, 0x1A0F172A, colOutlineStroke, 1.2f)
            setOnClickListener { dlg.dismiss() }
        })
        foot.addView(text("保存退出", 12.5f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = roundedRipple(colPrimary, 10f, 0x33FFFFFF, colPrimaryDark, 1.2f)
            setOnClickListener {
                dlg.dismiss()
                completedExplicitly = true
                save()
                finish()
            }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(6f)
        })
        card.addView(foot)
        dlg.show()
    }

    private fun loadFlowFromStore() {
        loadGen = FlowStore.generation
        val fid = editingFuncId
        if (fid != null) {
            flow = store.loadFunc(fid) ?: Flow(name = "已删除 func")
        } else {
            flow = store.load()
            if (store.editingFuncId == null && flow.program.isEmpty()) {
                flow.program.add(Card(type = "while"))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ClickFlowService.instance?.onOwnUi(this, true)
        val fid = editingFuncId
        if (fid != null) {
            flow = store.loadFunc(fid) ?: flow
            rebuild()
        } else if (loadGen != FlowStore.generation) {
            loadFlowFromStore()
            initialFlowJson = snapshotFlowJson()
            rebuild()
        } else {
            rebuild()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ClickFlowService.instance?.onOwnUi(this, true)
    }

    override fun onPause() {
        stopDragAutoScroll()
        activeEditCard = null
        if (!discardingChanges) save()
        ClickFlowService.instance?.onOwnUi(this, false)
        super.onPause()
    }

    override fun onDestroy() {
        stopDragAutoScroll()
        super.onDestroy()
        if (isFinishing && editingFuncId == null) {
            ClickFlowService.instance?.onProgrammingClosed()
        }
    }

    internal fun save() {
        try {
            val fid = editingFuncId
            if (fid != null) store.saveFunc(fid, flow) else store.save(flow)
        } catch (_: Throwable) {}
    }

    internal fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------------- 样式工具 ----------------

    internal fun text(s: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    internal fun rounded(color: Int, radiusDp: Float, strokeColor: Int? = null, strokeDp: Float = 0f, dashDp: Float = 0f, gapDp: Float = 0f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null && strokeDp > 0f) {
                setStroke(dp(strokeDp), strokeColor, dp(dashDp).toFloat(), dp(gapDp).toFloat())
            }
        }

    internal fun roundedRipple(color: Int, radiusDp: Float, rippleColor: Int = 0x33FFFFFF, strokeColor: Int? = null, strokeDp: Float = 0f): android.graphics.drawable.RippleDrawable {
        val base = rounded(color, radiusDp, strokeColor, strokeDp)
        val mask = rounded(Color.WHITE, radiusDp)
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(rippleColor),
            base,
            mask
        )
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

    internal fun blockColor(type: String): Int = when (type) {
        "delay" -> COL_DELAY
        "tap" -> COL_TAP
        "drag", "path" -> COL_DRAG
        "if", "elif", "else", "clickIf", "elseClickIf", "elseClick", "ifGoto", "elifGoto", "elseGoto" -> COL_BRANCH
        "delayUntil" -> COL_UNTIL
        "while", "whileClick", "multiTap" -> COL_WHILE
        "varSet", "varStep", "varExpr" -> COL_VAR
        "cursor" -> COL_CURSOR
        "goto" -> COL_GOTO
        "func" -> COL_FUNC
        "break" -> COL_BREAK
        "continue" -> COL_CONTINUE
        else -> COL_DELAY
    }

    private fun isContainer(type: String): Boolean =
        type == "if" || type == "elif" || type == "else" || type == "while"

    private fun isBranchStarter(type: String) = CardRules.isBranchStarter(type)
    private fun isBranchMiddle(type: String) = CardRules.isBranchMiddle(type)
    private fun isBranchEnd(type: String) = CardRules.isBranchEnd(type)
    private fun isBranchHead(type: String) = CardRules.isBranchHead(type)
    private fun isBranchTail(type: String) = CardRules.isBranchTail(type)

    /** 返回从分支头（if / clickIf）开始的连续分支链 [start, endExclusive) */
    private fun branchChainEnd(list: List<Card>, start: Int): Int = CardRules.chainEnd(list, start)

    // ---------------- 页面构建 ----------------

    internal fun rebuild(scrollToBottom: Boolean = false) {
        val oldScroll = scriptScroll?.scrollY ?: 0
        blockRefs.clear()
        listToPanel.clear()
        panelToList.clear()
        viewStartIdx.clear()
        cardViews.clear()
        indicator = null
        dropList = null
        dropIndex = -1
        activeChainDropView = null
        clearDrag()

        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
            setPadding(dp(10f), dp(12f), dp(10f), dp(8f))
            setOnDragListener(overallDragListener)
        }
        root = r

        // 若正在编辑全局 func，顶部给出醒目标识条
        if (activeFuncId != null) {
            val fnBanner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val fnBg = if (isDarkTheme) 0xFF33182B.toInt() else 0xFFFDF2F8.toInt()
                val fnStroke = if (isDarkTheme) 0xFF9D174D.toInt() else 0xFFFBCFE8.toInt()
                val fnFg = if (isDarkTheme) 0xFFF9A8D4.toInt() else 0xFF9D174D.toInt()
                background = rounded(fnBg, 10f, fnStroke, 1.1f)
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                addView(View(this@ProgrammingActivity).apply {
                    background = rounded(COL_FUNC, 2f)
                }, LinearLayout.LayoutParams(dp(4f), dp(16f)).apply { marginEnd = dp(8f) })
                addView(
                    text("全局 func：「${flow.name}」（所有脚本共用）", 12.5f, fnFg, true),
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                )
            }
            r.addView(fnBanner, margins(bottom = 8))
        }

        // 分段式页签托盘（操作 / 分支 / 循环 / func / 其他）
        val tabTray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colPanel, 12f, colBorder, 1f)
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        val tabs = listOf("操作", "分支", "循环", "func", "其他")
        val tabTags = listOf("tab_ops", "tab_branch", "tab_loop", "tab_func", "tab_other")
        val rippleTint = if (isDarkTheme) 0x26FFFFFF else 0x1A0F172A
        for (i in tabs.indices) {
            val active = i == currentTab
            val t = text(tabs[i], 13f, if (active) Color.WHITE else colSub, true).apply {
                tag = tabTags[i]
                gravity = Gravity.CENTER
                minHeight = dp(38f)
                setPadding(0, dp(8f), 0, dp(8f))
                background = if (active) rounded(if (i == 3) COL_FUNC else colPrimary, 9f)
                else roundedRipple(Color.TRANSPARENT, 9f, rippleTint)
                setOnClickListener {
                    if (currentTab != i) {
                        currentTab = i
                        rebuild()
                    }
                }
            }
            tabTray.addView(t, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(2f)
            })
        }
        r.addView(tabTray, margins(bottom = 8))

        // 样板区（顶部拖出即复制，双击追加末尾）
        val paletteWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colSurface, 12f, colBorder, 1f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            addView(buildPalette())
        }
        r.addView(paletteWrap, margins(bottom = 8))

        // 脚本区（允许凸榫和凹槽平滑重叠咬合，底部留充足空白 padding 便于滚到底部并拖放追加）
        scriptList = LinearLayout(this).apply {
            tag = "script_root_list"
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(280f)
            clipChildren = false
            clipToPadding = false
            setPadding(dp(2f), dp(6f), dp(2f), dp(180f))
        }
        registerPanel(scriptList, flow.program)
        renderCards(flow.program, scriptList)
        val sv = ScrollView(this).apply {
            isFillViewport = true
            clipChildren = false
            clipToPadding = false
            setOnDragListener(scrollAutoDragListener)
            addView(scriptList, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        scriptScroll = sv
        r.addView(sv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val fnSoft = if (isDarkTheme) 0xFF33182B.toInt() else 0xFFFDF2F8.toInt()
        val fnBorder = if (isDarkTheme) 0xFF9D174D.toInt() else 0xFFF9A8D4.toInt()
        val fnInk = if (isDarkTheme) 0xFFF9A8D4.toInt() else 0xFF9D174D.toInt()
        val fnRipple = if (isDarkTheme) 0x33F472B6 else 0x22DB2777
        val saveAsFuncBtn = text("新建为 func", 14f, fnInk, true).apply {
            tag = "save_as_func_btn"
            gravity = Gravity.CENTER
            minHeight = dp(50f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedRipple(fnSoft, 14f, fnRipple, fnBorder, 1.3f)
            setOnClickListener { openSaveScriptAsFuncDialog() }
        }
        val done = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = "完成"
            textSize = 15f
            isAllCaps = false
            cornerRadius = dp(14f)
            minimumHeight = dp(50f)
            setTextColor(Color.WHITE)
            setBackgroundColor(colPrimary)
            setOnClickListener {
                completedExplicitly = true
                save()
                finish()
            }
        }
        bottomRow.addView(saveAsFuncBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8f)
        })
        bottomRow.addView(done, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.15f))
        r.addView(bottomRow, margins(top = 8))

        setContentView(r)
        refreshEditHighlight()
        sv.post {
            if (scrollToBottom) sv.fullScroll(View.FOCUS_DOWN)
            else sv.scrollY = oldScroll
        }
    }

    private fun sampleList(tab: Int): List<Sample> = when (tab) {
        0 -> listOf(
            Sample("tap", "点击"),
            Sample("drag", "拖动"),
            Sample("multiTap", "连点"),
            Sample("whileClick", "while click")
        )
        1 -> listOf(
            Sample("if", "if"),
            Sample("elif", "elif"),
            Sample("else", "else"),
            Sample("clickIf", "click if"),
            Sample("elseClickIf", "else click if"),
            Sample("elseClick", "else click"),
            Sample("ifGoto", "if goto"),
            Sample("elifGoto", "elif goto"),
            Sample("elseGoto", "else goto")
        )
        2 -> listOf(
            Sample("while", "while"),
            Sample("whileClick", "while click"),
            Sample("delayUntil", "delayUntil"),
            Sample("break", "break"),
            Sample("continue", "continue")
        )
        3 -> {
            val curFn = activeFuncId
            val avail = store.listFuncs().filter { curFn == null || !store.wouldCreateFuncCycle(curFn, it.id) }
            if (avail.isEmpty()) listOf(Sample("func", "func"))
            else avail.map { fn -> Sample("func", fn.name, funcId = fn.id) }
        }
        else -> listOf(
            Sample("delay", "delay"),
            Sample("varSet", "赋值"),
            Sample("varStep", "计步"),
            Sample("varExpr", "算式"),
            Sample("cursor", "游标"),
            Sample("goto", "goto")
        )
    }

    private fun buildPalette(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        for (s in sampleList(currentTab)) {
            val th = blockTheme(s.type)
            val chipTag = if (s.funcId.isNotEmpty()) "palette_chip_func_${s.funcId}" else "palette_chip_${s.type}"
            val tapKey = "${s.type}:${s.funcId}"
            val chip = LinearLayout(this).apply {
                tag = chipTag
                contentDescription = "${s.label}，拖动插入或双击追加到末尾"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val topPad = dp(7f + 3f)
                val botPad = dp(7f + if (th.isCap) 0f else 4f)
                setPadding(dp(13f), topPad, dp(13f), botPad)
                background = ScratchStackDrawable(
                    dp = d,
                    fillColor = th.fill,
                    strokeColor = th.stroke,
                    hasTopNotch = true,
                    hasBottomTab = !th.isCap
                )
                minimumHeight = dp(42f)
                addView(text(s.label, 13f, Color.WHITE, true))
                setOnHoverListener { v, ev ->
                    val hov = ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                        ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                    (v.background as? ScratchStackDrawable)?.setHoverState(hov)
                    false
                }
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = ev.rawX; startY = ev.rawY; dragging = false
                            v.isPressed = true
                            v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(70L).start()
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (!dragging && Math.hypot((ev.rawX - startX).toDouble(), (ev.rawY - startY).toDouble()) > slopPx) {
                                dragging = true
                                lastPaletteTapKey = ""
                                lastPaletteTapMs = 0L
                                v.isPressed = false
                                v.animate().scaleX(1f).scaleY(1f).setDuration(70L).start()
                                startPaletteDrag(v, s.type, s.funcId)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            v.isPressed = false
                            v.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                            if (!dragging) {
                                val now = android.os.SystemClock.uptimeMillis()
                                val doubleTapTimeout = android.view.ViewConfiguration.getDoubleTapTimeout().toLong().coerceAtLeast(350L)
                                if (lastPaletteTapKey == tapKey && now - lastPaletteTapMs in 0..doubleTapTimeout) {
                                    lastPaletteTapKey = ""
                                    lastPaletteTapMs = 0L
                                    quickAppendFromPalette(s.type, s.funcId)
                                } else {
                                    lastPaletteTapKey = tapKey
                                    lastPaletteTapMs = now
                                }
                            }
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            v.isPressed = false
                            v.animate().scaleX(1f).scaleY(1f).setDuration(70L).start()
                            true
                        }
                        else -> false
                    }
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (row.childCount > 0) marginStart = dp(8f)
            })
        }
        if (currentTab == 3) {
            val fnCount = store.listFuncs().size
            val ripple = if (isDarkTheme) 0x26F472B6 else 0x22DB2777
            val fnSoft = if (isDarkTheme) 0xFF33182B.toInt() else 0xFFFDF2F8.toInt()
            val fnBorder = if (isDarkTheme) 0xFF9D174D.toInt() else 0xFFF9A8D4.toInt()
            val fnInk = if (isDarkTheme) 0xFFF9A8D4.toInt() else 0xFF9D174D.toInt()
            val manageBtn = text("管理 / 新建 func（$fnCount）", 12.5f, fnInk, true).apply {
                tag = "manage_func_btn"
                gravity = Gravity.CENTER
                minHeight = dp(38f)
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                background = roundedRipple(fnSoft, 10f, ripple, fnBorder, 1.2f)
                setOnClickListener { openFuncManagerDialog() }
            }
            row.addView(manageBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = dp(10f)
            })
        } else if (currentTab == 4) {
            val varSoft = if (isDarkTheme) 0xFF1E293B.toInt() else 0xFFF0F9FF.toInt()
            val varBrd = if (isDarkTheme) 0xFF0369A1.toInt() else 0xFF7DD3FC.toInt()
            val varBtn = text("变量 (${flow.variables.size})", 12f, COL_VAR, true).apply {
                tag = "manage_var_btn"
                gravity = Gravity.CENTER
                minHeight = dp(38f)
                setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
                background = roundedRipple(varSoft, 10f, 0x220284C7, varBrd, 1.1f)
                setOnClickListener { openVarManagerDialog() }
            }
            val evSoft = if (isDarkTheme) 0xFF2E1065.toInt() else 0xFFF5F3FF.toInt()
            val evBrd = if (isDarkTheme) 0xFF7C3AED.toInt() else 0xFFC4B5FD.toInt()
            val evBtn = text("事件 (${flow.events.size})", 12f, COL_EVENT, true).apply {
                tag = "manage_event_btn"
                gravity = Gravity.CENTER
                minHeight = dp(38f)
                setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
                background = roundedRipple(evSoft, 10f, 0x227C3AED, evBrd, 1.1f)
                setOnClickListener { openEventManagerDialog() }
            }
            row.addView(varBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10f) })
            row.addView(evBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6f) })
        }
        val sc = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(row)
        }
        sc.setBackgroundColor(Color.TRANSPARENT)
        return sc
    }

    /** 双击样板积木即可快速追加到最外层脚本末尾；elif/else/else click if/else click 自动合并进末尾最近的分支链 */
    private fun quickAppendFromPalette(type: String, presetFuncId: String = "") {
        val baseList = flow.program
        if (isBranchTail(type)) {
            var insIdx = -1
            for (i in baseList.indices.reversed()) {
                if (isBranchStarter(baseList[i].type)) {
                    val end = branchChainEnd(baseList, i)
                    val lastType = baseList[end - 1].type
                    if (isBranchMiddle(type)) {
                        insIdx = if (isBranchEnd(lastType)) end - 1 else end
                        break
                    } else if (!isBranchEnd(lastType)) {
                        insIdx = end
                        break
                    }
                }
            }
            if (insIdx >= 0) {
                val allowed = CardRules.availableDetectedSnapIdsForList(flow, baseList, insIdx)
                val card = defaultCard(type, allowed, presetFuncId)
                if (insertOk(baseList, insIdx, card)) {
                    baseList.add(insIdx, card)
                    save()
                    rebuild(scrollToBottom = true)
                    return
                }
            }
            val msg = if (isBranchMiddle(type)) "没有可合并的 if / click if / if goto 分支" else "没有可挂载分支尾（或末尾已有 else）"
            toast(msg)
            return
        }
        val allowed = CardRules.availableDetectedSnapIdsForList(flow, baseList, baseList.size)
        val card = defaultCard(type, allowed, presetFuncId)
        if (!insertOk(baseList, baseList.size, card)) {
            toast("当前位置无法插入该积木")
            return
        }
        baseList.add(card)
        save()
        rebuild(scrollToBottom = true)
    }

    private var startX = 0f
    private var startY = 0f
    private var dragging = false

    private fun defaultCard(type: String, allowedSnapIds: Set<String> = emptySet(), presetFuncId: String = ""): Card {
        val c = CardRules.defaultCard(type, flow, this, allowedSnapIds)
        if (type == "func") {
            if (presetFuncId.isNotBlank()) {
                c.funcId = presetFuncId
            } else {
                val curFn = activeFuncId
                val candidate = store.listFuncs().firstOrNull {
                    curFn == null || !store.wouldCreateFuncCycle(curFn, it.id)
                }
                if (candidate != null) c.funcId = candidate.id
            }
        }
        return c
    }

    private fun registerPanel(panel: LinearLayout, list: MutableList<Card>) {
        listToPanel[list] = panel
        panelToList[panel] = list
        panel.setOnDragListener(panelDragListener)
    }

    private fun placeholder(textStr: String): TextView {
        val hintFill = if (isDarkTheme) 0xD916202E.toInt() else 0xD9FFFFFF.toInt()
        return text(textStr, 11.5f, colMuted, true).apply {
            tag = "empty_hint"
            gravity = Gravity.CENTER
            background = rounded(hintFill, 8f, colBorder, 1.1f, dashDp = 4f, gapDp = 3f)
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
        }
    }

    private fun renderCards(cards: MutableList<Card>, parent: LinearLayout) {
        var i = 0
        while (i < cards.size) {
            if (isBranchStarter(cards[i].type)) {
                val end = branchChainEnd(cards, i)
                if (end - i > 1) {
                    renderBranchChain(cards, i, end, parent)
                    i = end
                    continue
                }
            }
            renderBlock(cards, i, parent)
            i++
        }
    }

    private fun renderBlock(siblings: MutableList<Card>, idx: Int, parent: LinearLayout) {
        val card = siblings[idx]
        val th = blockTheme(card.type)
        blockRefs[card] = BlockRef(siblings, idx)
        val v = if (isContainer(card.type)) buildContainerBlock(card, siblings, idx) else buildSimpleBlock(card, siblings, idx)
        viewStartIdx[v] = idx
        attachBlockDnD(v, siblings, idx, count = 1, leadCard = card)
        val hasNext = idx < siblings.lastIndex
        val overlap = if (hasNext && !th.isCap) -dp(ScratchGeom.NOTCH_DEPTH_DP) else 0
        val extraGap = if (hasNext && th.isCap) dp(6f) else 0
        val rootGap = if (parent === scriptList && !hasNext) dp(6f) else 0
        parent.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = overlap + extraGap + rootGap
        })
    }

    private fun blockActionIcon(
        kind: ScratchActionIconView.Kind,
        desc: String,
        onClick: () -> Unit
    ): ScratchActionIconView = ScratchActionIconView(
        context = this,
        dp = d,
        kind = kind,
        iconColor = Color.WHITE,
        bgNormal = 0x26FFFFFF,
        bgHover = 0x3DFFFFFF,
        bgPressed = 0x57FFFFFF,
        strokeNormal = 0x55FFFFFF,
        strokeActive = Color.WHITE
    ).apply {
        contentDescription = desc
        setOnClickListener { onClick() }
    }

    /** 把连续分支链（支持 if/elif/else 与 clickIf/elseClickIf/elseClick 任意混排）合并为一体橙色积木 */
    private fun renderBranchChain(siblings: MutableList<Card>, start: Int, end: Int, parent: LinearLayout) {
        val count = end - start
        val leadCard = siblings[start]
        val th = blockTheme("if")
        val lastIsContainer = isContainer(siblings[end - 1].type)
        val outer = ScratchBranchChainLayout(
            context = this,
            dp = d,
            fillColor = th.fill,
            strokeColor = th.stroke,
            hasTopNotch = true,
            hasBottomTab = true
        ).apply {
            setPadding(0, 0, 0, dp(if (lastIsContainer) ScratchGeom.JAW_H_DP else ScratchGeom.NOTCH_DEPTH_DP))
        }

        for (idx in start until end) {
            val armIdx = idx - start
            val card = siblings[idx]
            val armTh = blockTheme(card.type)
            val isFirst = idx == start
            val isArmContainer = isContainer(card.type)
            blockRefs[card] = BlockRef(siblings, idx)
            cardViews[card] = outer to armIdx

            val startPad = if (!isFirst && !isArmContainer) dp(18f) else dp(12f)
            val topPad = when {
                isFirst && isArmContainer -> dp(7f + ScratchGeom.NOTCH_DEPTH_DP)
                isFirst -> dp(8f + ScratchGeom.NOTCH_DEPTH_DP)
                isArmContainer -> dp(7f)
                else -> dp(8f)
            }
            val botPad = dp(if (isArmContainer) 7f else 8f)
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(startPad, topPad, dp(8f), botPad)
                minimumHeight = dp(if (isFirst || !isArmContainer) 44f else 38f)
                isClickable = true
                setOnClickListener { editCard(card) }
                setOnHoverListener { _, ev ->
                    val hov = ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                        ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                    outer.setArmHover(if (hov) armIdx else -1)
                    false
                }
                setOnTouchListener { _, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> outer.setArmPressed(armIdx)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> outer.setArmPressed(-1)
                    }
                    false
                }
                addView(buildBlockLabelRow(card, armTh), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6f)
                })
                addView(detachArmBtn(siblings, idx, start, end, this), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = dp(5f)
                })
                addView(deleteArmBtn(siblings, idx, start, end))
            }
            header.setOnLongClickListener {
                outer.setArmPressed(-1)
                startBlockDrag(outer, siblings, start, count, leadCard)
                true
            }
            val bodyPanel = if (isArmContainer) buildPanel(card.body, extraBottomForMidArm = idx < end - 1) else null
            val panelLp = if (bodyPanel != null) {
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    marginStart = dp(ScratchGeom.SPINE_W_DP)
                }
            } else null
            outer.addArm(header, bodyPanel, panelLp)
        }

        viewStartIdx[outer] = start
        attachChainDnD(outer, siblings, start, end, leadCard)
        val hasNext = end < siblings.size
        val overlap = if (hasNext) -dp(ScratchGeom.NOTCH_DEPTH_DP) else 0
        val rootGap = if (parent === scriptList && !hasNext) dp(6f) else 0
        parent.addView(outer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = overlap + rootGap
        })
    }

    /** 合并分支链每一层的「拆出」按钮：按住直接拖出该单层分支（落点不在分支内自动退化为独立 if / click if / 点击）；轻点则直接弹出到链后 */
    private fun detachArmBtn(
        siblings: MutableList<Card>,
        idx: Int,
        start: Int,
        chainEnd: Int,
        dragShadowHost: View
    ): ScratchActionIconView {
        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startedDrag = false
        return blockActionIcon(ScratchActionIconView.Kind.DETACH, "拆出或拖出该分支") {
            if (idx !in siblings.indices) return@blockActionIcon
            val arm = siblings.removeAt(idx)
            // 若移除了顶部头，自动将下一层已接入分支升格为新头
            if (idx == start && idx < siblings.size && CardRules.isAttachedBranchTail(siblings[idx])) {
                siblings[idx].type = CardRules.promoteToStandalone(siblings[idx].type)
                siblings[idx].detached = false
            }
            promoteDetachedCard(arm)
            val dest = (chainEnd - 1).coerceIn(0, siblings.size)
            siblings.add(dest, arm)
            Flow.sanitizeReferences(flow)
            save()
            rebuild()
            toast("已拆出为「${blockTheme(arm.type).tag}」（也可按住直接拖出）")
        }.apply {
            tag = "detach_arm_btn"
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.x
                        downY = ev.y
                        startedDrag = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!startedDrag && idx in siblings.indices) {
                            val dx = ev.x - downX
                            val dy = ev.y - downY
                            if (dx * dx + dy * dy > touchSlop * touchSlop) {
                                startedDrag = true
                                parent?.requestDisallowInterceptTouchEvent(true)
                                startArmDetachDrag(dragShadowHost, siblings, idx, siblings[idx])
                                return@setOnTouchListener true
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                        if (startedDrag) {
                            startedDrag = false
                            return@setOnTouchListener true
                        }
                    }
                }
                false
            }
        }
    }

    /** 把拆出的分支尾卡片转为可独立执行的积木 */
    private fun promoteDetachedCard(card: Card) {
        if (card.type == "elseClick" && card.dragMode) {
            card.type = "drag"
            val pts = listOf(card.ptA, card.ptB).filter { it.isNotBlank() }
            card.ptPath = ArrayList(pts)
            card.segDurs = if (pts.size >= 2) mutableListOf(card.dur.coerceAtLeast(1)) else mutableListOf()
            card.syncDragSummary()
        } else {
            card.type = CardRules.promoteToStandalone(card.type)
        }
        card.detached = false
    }

    /** 合并分支链顶部右侧的「拼接」按钮：当 if / clickIf 上方紧挨着 if / elif / clickIf / elseClickIf 时显示 */
    private fun joinPrevBtn(siblings: MutableList<Card>, idx: Int): ScratchActionIconView =
        blockActionIcon(ScratchActionIconView.Kind.JOIN, "拼接到上方分支") {
            if (!CardRules.joinWithPreviousBranch(siblings, idx)) return@blockActionIcon
            val upgraded = siblings[idx].type
            Flow.sanitizeReferences(flow)
            save()
            rebuild()
            toast("已拼接为 ${blockTheme(upgraded).tag}")
        }.apply {
            tag = "join_branch_btn"
        }

    /** 合并分支链的关闭按钮：删中间/末尾直接删该层；删顶部头可选「仅删顶部（下一层自动升为 if）」或「删除整个组件」 */
    private fun deleteArmBtn(siblings: MutableList<Card>, idx: Int, start: Int, end: Int): ScratchActionIconView =
        blockActionIcon(ScratchActionIconView.Kind.CLOSE, "删除") {
            if (idx !in siblings.indices) return@blockActionIcon
            if (idx == start && end - start > 1) {
                val armCount = end - start
                val leadTag = blockTheme(siblings[start].type).tag
                val nextCard = siblings.getOrNull(start + 1)
                val nextTag = nextCard?.let { blockTheme(it.type).tag } ?: "下一层"
                val promotedTag = nextCard?.let {
                    if (it.type == "elseClick" && it.dragMode) "拖动"
                    else blockTheme(CardRules.promoteToStandalone(it.type)).tag
                } ?: "if"

                val (dlg, card) = styledCardDialog("删除顶部 $leadTag", COL_BRANCH)
                card.addView(text("当前分支组共 $armCount 层，请选择删除方式：", 13f, colSub).apply {
                    setPadding(dp(2f), dp(10f), dp(2f), dp(10f))
                })
                val topRipple = if (isDarkTheme) 0x26F59E0B else 0x1FD97706
                val topBg = if (isDarkTheme) 0xFF451A03.toInt() else 0xFFFFFBEB.toInt()
                val topStroke = if (isDarkTheme) 0xFFD97706.toInt() else 0xFFFCD34D.toInt()
                val topFg = if (isDarkTheme) 0xFFFCD34D.toInt() else 0xFFB45309.toInt()
                card.addView(text("仅删除顶部 $leadTag（$nextTag → $promotedTag）", 13.5f, topFg, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(44f)
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    background = roundedRipple(topBg, 10f, topRipple, topStroke, 1.2f)
                    setOnClickListener {
                        dlg.dismiss()
                        if (start in siblings.indices) {
                            val nextRef = siblings.getOrNull(start + 1)
                            siblings.removeAt(start)
                            if (nextRef != null && start < siblings.size && siblings[start] === nextRef && CardRules.isAttachedBranchTail(nextRef)) {
                                promoteDetachedCard(nextRef)
                            }
                            Flow.sanitizeReferences(flow)
                            save(); rebuild()
                            toast("已删除顶部 $leadTag，$nextTag 已升为 $promotedTag")
                        }
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

                val delRipple = if (isDarkTheme) 0x26EF4444 else 0x1FDC2626
                val delBg = if (isDarkTheme) 0xFF450A0A.toInt() else 0xFFFEF2F2.toInt()
                val delStroke = if (isDarkTheme) 0xFFDC2626.toInt() else 0xFFFCA5A5.toInt()
                val delFg = if (isDarkTheme) 0xFFFCA5A5.toInt() else 0xFFB91C1C.toInt()
                card.addView(text("删除整个组件（共 $armCount 层）", 13.5f, delFg, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(44f)
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    background = roundedRipple(delBg, 10f, delRipple, delStroke, 1.2f)
                    setOnClickListener {
                        dlg.dismiss()
                        for (k in end - 1 downTo start) {
                            if (k in siblings.indices) siblings.removeAt(k)
                        }
                        Flow.sanitizeReferences(flow)
                        save(); rebuild()
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

                card.addView(text("取消", 13f, colSub, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(40f)
                    setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                    setOnClickListener { dlg.dismiss() }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
                dlg.show()
            } else {
                siblings.removeAt(idx)
                Flow.sanitizeReferences(flow)
                save(); rebuild()
            }
        }

    private fun deleteBtn(siblings: MutableList<Card>, idx: Int): ScratchActionIconView =
        blockActionIcon(ScratchActionIconView.Kind.CLOSE, "删除") {
            if (idx !in siblings.indices) return@blockActionIcon
            if (!removalOk(siblings, idx)) {
                toast("后面的分支（elif / else / else click）依赖这个积木，先处理后面的分支")
                return@blockActionIcon
            }
            siblings.removeAt(idx)
            Flow.sanitizeReferences(flow)
            save(); rebuild()
        }

    /** Scratch 风格白底圆角参数胶囊：高对比显示坐标点、快照名、数值 */
    private fun reporterPill(label: String, fgColor: Int = colText): TextView =
        text(label, 12f, fgColor, true).apply {
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(185f)
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = rounded(0xFFF8FAFC.toInt(), 12f, 0x26000000, 0.8f)
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = dp(5f)
                topMargin = dp(1f)
                bottomMargin = dp(1f)
            }
        }

    /** 自适应折行布局：宽屏保持单行（如 click [A] if 检测到 [xxx]），窄屏自动换行对齐 */
    private inner class WrapRowLayout : ViewGroup(this@ProgrammingActivity) {
        private val lineGap = dp(4f)

        override fun generateDefaultLayoutParams(): LayoutParams =
            MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

        override fun generateLayoutParams(p: LayoutParams): LayoutParams =
            if (p is MarginLayoutParams) p else MarginLayoutParams(p)

        override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val wMode = MeasureSpec.getMode(widthMeasureSpec)
            val maxW = if (wMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(1)

            var lineW = 0
            var lineH = 0
            var maxLineW = 0
            var totalH = 0
            var lineHasChild = false

            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                if (ch.visibility == View.GONE) continue
                val lp = ch.layoutParams as MarginLayoutParams
                val cwSpec = if (maxW == Int.MAX_VALUE) {
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                } else {
                    val avail = (maxW - lp.marginStart - lp.marginEnd).coerceAtLeast(1)
                    MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST)
                }
                ch.measure(cwSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val cw = ch.measuredWidth + lp.marginStart + lp.marginEnd
                val chH = ch.measuredHeight + lp.topMargin + lp.bottomMargin

                if (lineHasChild && lineW + cw > maxW) {
                    maxLineW = maxOf(maxLineW, lineW)
                    totalH += lineH + lineGap
                    lineW = cw
                    lineH = chH
                } else {
                    lineW += cw
                    lineH = maxOf(lineH, chH)
                    lineHasChild = true
                }
            }
            if (lineHasChild) {
                maxLineW = maxOf(maxLineW, lineW)
                totalH += lineH
            }
            setMeasuredDimension(
                resolveSize(maxLineW + paddingLeft + paddingRight, widthMeasureSpec),
                resolveSize(totalH + paddingTop + paddingBottom, heightMeasureSpec)
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            val lines = ArrayList<Pair<MutableList<View>, Int>>()
            var curLine = ArrayList<View>()
            var lineW = 0
            var lineH = 0

            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                if (ch.visibility == View.GONE) continue
                val lp = ch.layoutParams as MarginLayoutParams
                val cw = ch.measuredWidth + lp.marginStart + lp.marginEnd
                val chH = ch.measuredHeight + lp.topMargin + lp.bottomMargin
                if (curLine.isNotEmpty() && lineW + cw > maxW) {
                    lines.add(curLine to lineH)
                    curLine = ArrayList()
                    lineW = cw
                    lineH = chH
                } else {
                    lineW += cw
                    lineH = maxOf(lineH, chH)
                }
                curLine.add(ch)
            }
            if (curLine.isNotEmpty()) lines.add(curLine to lineH)

            var y = paddingTop
            for ((idx, pair) in lines.withIndex()) {
                val (row, rowH) = pair
                var x = paddingLeft
                for (ch in row) {
                    val lp = ch.layoutParams as MarginLayoutParams
                    val chTop = y + ((rowH - (ch.measuredHeight + lp.topMargin + lp.bottomMargin)) / 2) + lp.topMargin
                    val chLeft = x + lp.marginStart
                    ch.layout(chLeft, chTop, chLeft + ch.measuredWidth, chTop + ch.measuredHeight)
                    x += lp.marginStart + ch.measuredWidth + lp.marginEnd
                }
                y += rowH + if (idx < lines.lastIndex) lineGap else 0
            }
        }
    }

    /** 可换行参数流式行（保证小屏不截断） */
    private fun buildBlockLabelRow(card: Card, th: BlockTheme): LinearLayout {
        val (primary, meta) = blockParts(card)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val mainRow = WrapRowLayout()
        when (card.type) {
            "delay" -> {
                mainRow.addView(text("delay", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                mainRow.addView(reporterPill("${card.ms} ms", th.pillFg))
            }
            "tap" -> {
                mainRow.addView(text("点击", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptA), th.pillFg))
            }
            "drag", "path" -> {
                mainRow.addView(text("拖动", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                if (card.recPathId.isNotBlank()) {
                    val rp = flow.recordedPaths.firstOrNull { it.id == card.recPathId }
                    val label = if (rp != null) "录轨·${rp.name}" else "已删除轨迹"
                    mainRow.addView(reporterPill(label, th.pillFg))
                } else {
                    val pts = card.effectiveDragPoints()
                    if (pts.isEmpty()) {
                        mainRow.addView(reporterPill("未设置点", th.pillFg))
                    } else if (pts.size <= 3) {
                        pts.forEachIndexed { idx, ref ->
                            if (idx > 0) {
                                mainRow.addView(text("→", 12f, 0xEEFFFFFF.toInt(), true).apply {
                                    setPadding(0, 0, dp(5f), 0)
                                })
                            }
                            mainRow.addView(reporterPill(PointRefs.displayName(flow, ref), th.pillFg))
                        }
                    } else {
                        mainRow.addView(reporterPill(PointRefs.displayName(flow, pts.first()), th.pillFg))
                        mainRow.addView(text("→ … →", 12f, 0xEEFFFFFF.toInt(), true).apply {
                            setPadding(0, 0, dp(5f), 0)
                        })
                        mainRow.addView(reporterPill(PointRefs.displayName(flow, pts.last()), th.pillFg))
                    }
                }
            }
            "func" -> {
                mainRow.addView(text("func", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                val fn = if (card.funcId.isNotEmpty()) store.funcInfo(card.funcId) else null
                val pillText = when {
                    fn != null -> fn.name
                    card.funcId.isEmpty() -> "未选择 func"
                    else -> "已删除 func"
                }
                mainRow.addView(reporterPill(pillText, th.pillFg))
            }
            "multiTap" -> {
                mainRow.addView(text("连点", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptA), th.pillFg))
                mainRow.addView(reporterPill("×${card.repeatCount}", th.pillFg))
            }
            "clickIf", "elseClickIf" -> {
                val headWord = if (card.type == "elseClickIf") {
                    if (card.dragMode) "else drag" else "else click"
                } else {
                    if (card.dragMode) "drag" else "click"
                }
                mainRow.addView(text(headWord, 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptA), th.pillFg))
                if (card.dragMode) {
                    mainRow.addView(text("→", 12.5f, 0xEEFFFFFF.toInt(), true).apply {
                        setPadding(0, 0, dp(5f), 0)
                    })
                    mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptB), th.pillFg))
                }
                mainRow.addView(text("if 检测到", 13.5f, Color.WHITE, true).apply {
                    setPadding(dp(1f), 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(snapNameLabel(card.snapId), th.pillFg))
            }
            "elseClick" -> {
                mainRow.addView(text(if (card.dragMode) "else drag" else "else click", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptA), th.pillFg))
                if (card.dragMode) {
                    mainRow.addView(text("→", 12.5f, 0xEEFFFFFF.toInt(), true).apply {
                        setPadding(0, 0, dp(5f), 0)
                    })
                    mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptB), th.pillFg))
                }
            }
            "if", "elif" -> {
                mainRow.addView(text(th.tag, 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                mainRow.addView(reporterPill(primary, th.pillFg))
            }
            "else" -> {
                mainRow.addView(text("else", 13.5f, Color.WHITE, true))
            }
            "while" -> {
                mainRow.addView(text("while", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                mainRow.addView(reporterPill(primary, th.pillFg))
            }
            "delayUntil" -> {
                mainRow.addView(text("delayUntil", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(6f), 0)
                })
                mainRow.addView(reporterPill(condDisplayText(card), th.pillFg))
                if (card.postClick) {
                    mainRow.addView(text(if (card.dragMode) "后拖动" else "后点击", 12.5f, Color.WHITE, true).apply {
                        setPadding(dp(2f), 0, dp(5f), 0)
                    })
                    mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptA), th.pillFg))
                    if (card.dragMode) {
                        mainRow.addView(text("→", 12.5f, 0xEEFFFFFF.toInt(), true).apply {
                            setPadding(0, 0, dp(5f), 0)
                        })
                        mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptB), th.pillFg))
                    }
                }
            }
            "whileClick" -> {
                mainRow.addView(text("while", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(condDisplayText(card), th.pillFg))
                mainRow.addView(text(if (card.dragMode) "drag" else "click", 13f, Color.WHITE, true).apply {
                    setPadding(dp(1f), 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptA), th.pillFg))
                if (card.dragMode) {
                    mainRow.addView(text("→", 12.5f, 0xEEFFFFFF.toInt(), true).apply {
                        setPadding(0, 0, dp(5f), 0)
                    })
                    mainRow.addView(reporterPill(PointRefs.displayName(flow, card.ptB), th.pillFg))
                }
            }
            "varSet" -> {
                mainRow.addView(text("赋值", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.varName.ifBlank { "未选变量" }, th.pillFg))
                mainRow.addView(text("=", 13f, 0xEEFFFFFF.toInt(), true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(ScriptLogic.formatNum(card.varValue), th.pillFg))
            }
            "varStep" -> {
                mainRow.addView(text("计步", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.varName.ifBlank { "未选变量" }, th.pillFg))
                val signStr = if (card.varDelta >= 0) "+${ScriptLogic.formatNum(card.varDelta)}" else ScriptLogic.formatNum(card.varDelta)
                mainRow.addView(reporterPill(signStr, th.pillFg))
            }
            "varExpr" -> {
                mainRow.addView(text("算式", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.varName.ifBlank { "未选变量" }, th.pillFg))
                mainRow.addView(text("=", 13f, 0xEEFFFFFF.toInt(), true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.expr.ifBlank { "0" }, th.pillFg))
            }
            "cursor" -> {
                mainRow.addView(text("游标", 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.jumpLabel.ifBlank { "未命名" }, th.pillFg))
            }
            "goto", "elseGoto" -> {
                mainRow.addView(text(th.tag, 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(text("→", 12.5f, 0xEEFFFFFF.toInt(), true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.jumpLabel.ifBlank { "未选游标" }, th.pillFg))
            }
            "ifGoto", "elifGoto" -> {
                mainRow.addView(text(th.tag, 13.5f, Color.WHITE, true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(condDisplayText(card), th.pillFg))
                mainRow.addView(text("→", 12.5f, 0xEEFFFFFF.toInt(), true).apply {
                    setPadding(0, 0, dp(5f), 0)
                })
                mainRow.addView(reporterPill(card.jumpLabel.ifBlank { "未选游标" }, th.pillFg))
            }
            "break" -> {
                mainRow.addView(text("break", 13.5f, Color.WHITE, true))
            }
            "continue" -> {
                mainRow.addView(text("continue", 13.5f, Color.WHITE, true))
            }
            else -> {
                mainRow.addView(text(primary, 13.5f, Color.WHITE, true))
            }
        }
        if (card.detached) {
            mainRow.addView(text("已拆出·可拖入分支链", 10.5f, 0xFF7C2D12.toInt(), true).apply {
                setSingleLine(true)
                setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
                background = rounded(0xFFFEF3C7.toInt(), 10f, 0xFFF59E0B.toInt(), 0.9f)
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginStart = dp(2f)
                    topMargin = dp(1f)
                    bottomMargin = dp(1f)
                }
            })
        }
        col.addView(mainRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (meta.isNotEmpty()) {
            col.addView(text(meta, 11f, 0xE6FFFFFF.toInt(), false).apply {
                setPadding(dp(1f), dp(3f), 0, 0)
            })
        }
        return col
    }

    private fun buildSimpleBlock(card: Card, siblings: MutableList<Card>, idx: Int): View {
        val th = blockTheme(card.type)
        val hasTab = !th.isCap
        val bg = ScratchStackDrawable(
            dp = d,
            fillColor = th.fill,
            strokeColor = th.stroke,
            hasTopNotch = true,
            hasBottomTab = hasTab,
            isDetached = card.detached
        )
        val block = object : LinearLayout(this), ScratchInteractiveBlock {
            override fun setSelectedHighlight(selected: Boolean) = bg.setSelectedHighlight(selected)
            override fun setDropHighlight(active: Boolean) = bg.setDropHighlight(active)
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(
                dp(12f),
                dp(8f + ScratchGeom.NOTCH_DEPTH_DP),
                dp(8f),
                dp(8f + if (hasTab) ScratchGeom.NOTCH_DEPTH_DP else 0f)
            )
            minimumHeight = dp(48f)
            isClickable = true
            setOnClickListener { editCard(card) }
            setOnHoverListener { _, ev ->
                val hov = ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                    ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                bg.setHoverState(hov)
                false
            }
            addView(buildBlockLabelRow(card, th), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            })
            if (CardRules.canJoinPreviousBranch(siblings, idx)) {
                addView(joinPrevBtn(siblings, idx), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = dp(5f)
                })
            }
            addView(deleteBtn(siblings, idx))
        }
        cardViews[card] = block to -1
        return block
    }

    private fun buildContainerBlock(card: Card, siblings: MutableList<Card>, idx: Int): View {
        val th = blockTheme(card.type)
        val isMiddle = isBranchTail(card.type)
        val outer = ScratchCBlockLayout(
            context = this,
            dp = d,
            fillColor = th.fill,
            strokeColor = th.stroke,
            hasTopNotch = true,
            hasBottomTab = true,
            isMiddleBranch = isMiddle,
            isDetached = card.detached
        ).apply {
            // 底部预留 JAW_H_DP 给闭合下颚；槽内最后一块积木的凸榫恰好嵌入下颚凹槽
            setPadding(0, 0, 0, dp(ScratchGeom.JAW_H_DP))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(12f),
                dp(7f + ScratchGeom.NOTCH_DEPTH_DP),
                dp(8f),
                dp(7f)
            )
            minimumHeight = dp(44f)
            isClickable = true
            setOnClickListener { editCard(card) }
            setOnHoverListener { _, ev ->
                val hov = ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                    ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                outer.setHoverState(hov)
                false
            }
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> outer.setPressState(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> outer.setPressState(false)
                }
                false
            }
            addView(buildBlockLabelRow(card, th), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            })
            if (CardRules.canJoinPreviousBranch(siblings, idx)) {
                addView(joinPrevBtn(siblings, idx), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = dp(5f)
                })
            }
            addView(deleteBtn(siblings, idx))
        }
        header.setOnLongClickListener {
            outer.setPressState(false)
            startBlockDrag(outer, siblings, idx, 1, card)
            true
        }
        outer.addView(header)

        // Scratch 开放式右卡口：左偏移脊柱宽度，右侧直接贴边无多余嵌套边框
        val bodyPanel = buildPanel(card.body)
        outer.addView(bodyPanel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(ScratchGeom.SPINE_W_DP)
        })
        cardViews[card] = outer to -1
        return outer
    }

    private fun buildPanel(list: MutableList<Card>, extraBottomForMidArm: Boolean = false): LinearLayout {
        val empty = list.isEmpty()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            if (empty) {
                gravity = Gravity.CENTER
                val botPad = dp(if (extraBottomForMidArm) 10f + ScratchGeom.NOTCH_DEPTH_DP else 10f)
                setPadding(dp(8f), dp(12f), dp(10f), botPad)
                minimumHeight = dp(48f)
            } else {
                setPadding(0, 0, 0, 0)
                minimumHeight = dp(12f)
            }
        }
        registerPanel(panel, list)
        if (!empty) {
            renderCards(list, panel)
        } else {
            panel.addView(placeholder("拖入积木"))
        }
        return panel
    }

    private fun condText(c: Card): String = condDisplayText(c)

    internal fun fmtMs(ms: Int): String = if (ms % 1000 == 0 && ms > 0) "${ms / 1000}s" else "${ms}ms"

    private fun whileParts(c: Card): Pair<String, String> {
        val hasBoundCond = when (c.condKind) {
            "var" -> c.varName.isNotBlank()
            "event" -> c.eventId.isNotBlank()
            else -> c.snapId.isNotBlank()
        }
        val cond = when {
            hasBoundCond -> condDisplayText(c)
            c.maxRounds > 0 || c.maxTimeMs > 0 -> "条件"
            else -> "1"
        }
        val meta = ArrayList<String>()
        if (c.maxRounds > 0) meta.add("≤${c.maxRounds}轮")
        if (c.maxTimeMs > 0) meta.add("限时 ${fmtMs(c.maxTimeMs)}")
        if (c.intervalMs > 0) meta.add("间隔 ≥${fmtMs(c.intervalMs)}")
        if (c.condKind == "snap" && c.snapId.isNotBlank() && c.thresholdOverride > 0f) meta.add("阈值 ${f2(c.thresholdOverride)}")
        return cond to meta.joinToString(" · ")
    }

    /** 拆分主标题与次要参数行，让积木信息一目了然、不挤成一坨 */
    private fun blockParts(c: Card): Pair<String, String> {
        val outScopeWarn = if (CardRules.outOfScopeRelSnapIds(flow, c).isNotEmpty()) {
            "⚠ 瞄准点未在前文检测，运行时无法解析"
        } else null
        fun joinMeta(items: MutableList<String>): String {
            if (outScopeWarn != null) items.add(outScopeWarn)
            return items.joinToString(" · ")
        }
        return when (c.type) {
            "delay" -> "${c.ms}ms" to ""
            "tap" -> {
                val meta = ArrayList<String>()
                if (c.dur != 40) meta.add("按住 ${c.dur}ms")
                if (c.jitter > 0) meta.add("抖动 ${c.jitter}px")
                if (!c.blocking) meta.add("不阻塞")
                "「${PointRefs.displayName(flow, c.ptA)}」" to joinMeta(meta)
            }
            "drag", "path" -> {
                if (c.recPathId.isNotBlank()) {
                    val rp = flow.recordedPaths.firstOrNull { it.id == c.recPathId }
                    if (rp != null) {
                        "录轨「${rp.name}」" to "${rp.samples.size} 点 · 总耗时 ${fmtMs(rp.totalDurationMs())}"
                    } else {
                        "已删除轨迹" to "点击重新绑定录轨或坐标点"
                    }
                } else {
                    val pts = c.effectiveDragPoints()
                    val durs = c.effectiveSegDurs(pts.size)
                    val total = durs.sum()
                    val ptsStr = pts.joinToString(" → ") { PointRefs.displayName(flow, it) }
                    val meta = mutableListOf("${pts.size} 点", "总耗时 ${fmtMs(total)}")
                    if (durs.size >= 2 && durs.distinct().size > 1 && durs.size <= 4) {
                        meta.add(durs.joinToString("+") + "ms")
                    }
                    ptsStr to joinMeta(meta)
                }
            }
            "func" -> {
                val fn = if (c.funcId.isNotEmpty()) store.funcInfo(c.funcId) else null
                val nm = fn?.name ?: if (c.funcId.isEmpty()) "未选择 func" else "已删除 func"
                val meta = if (fn != null) "${fn.components} 素材 · ${fn.cards} 积木" else "点击选择或新建全局 func"
                nm to meta
            }
            "multiTap" -> {
                val meta = ArrayList<String>()
                meta.add("间隔 ${fmtMs(c.intervalMs)}")
                if (c.dur != 40) meta.add("按住 ${c.dur}ms")
                if (c.jitter > 0) meta.add("抖动 ${c.jitter}px")
                if (!c.blocking) meta.add("不阻塞")
                "「${PointRefs.displayName(flow, c.ptA)}」 ×${c.repeatCount}" to joinMeta(meta)
            }
            "clickIf", "elseClickIf" -> {
                val meta = ArrayList<String>()
                if (c.thresholdOverride > 0f) meta.add("阈值 ${f2(c.thresholdOverride)}")
                if (c.dragMode) {
                    if (c.dur != 300) meta.add("耗时 ${c.dur}ms")
                } else {
                    if (c.dur != 40) meta.add("按住 ${c.dur}ms")
                    if (c.jitter > 0) meta.add("抖动 ${c.jitter}px")
                    if (!c.blocking) meta.add("不阻塞")
                }
                snapNameLabel(c.snapId) to joinMeta(meta)
            }
            "elseClick" -> {
                val meta = ArrayList<String>()
                if (c.dragMode) {
                    if (c.dur != 300) meta.add("耗时 ${c.dur}ms")
                } else {
                    if (c.dur != 40) meta.add("按住 ${c.dur}ms")
                    if (c.jitter > 0) meta.add("抖动 ${c.jitter}px")
                    if (!c.blocking) meta.add("不阻塞")
                }
                "「${PointRefs.displayName(flow, c.ptA)}」" to joinMeta(meta)
            }
            "if", "elif" -> condText(c) to if (c.condKind == "snap") thresholdMeta(c) else ""
            "else" -> "否则" to ""
            "while" -> whileParts(c)
            "whileClick" -> {
                val meta = ArrayList<String>()
                if (c.maxRounds > 0) meta.add("≤${c.maxRounds}轮")
                if (c.maxTimeMs > 0) meta.add("限时 ${fmtMs(c.maxTimeMs)}")
                if (c.intervalMs > 0) meta.add("间隔 ${fmtMs(c.intervalMs)}")
                if (c.condKind == "snap" && c.thresholdOverride > 0f) meta.add("阈值 ${f2(c.thresholdOverride)}")
                condText(c) to joinMeta(meta)
            }
            "delayUntil" -> {
                val meta = ArrayList<String>()
                if (c.condKind == "snap" && c.thresholdOverride > 0f) meta.add("阈值 ${f2(c.thresholdOverride)}")
                if (c.maxTimeMs > 0) meta.add("超时 ${fmtMs(c.maxTimeMs)}")
                if (c.intervalMs > 0) meta.add("间隔 ${fmtMs(c.intervalMs)}")
                if (c.postClick && !c.dragMode && !c.blocking) meta.add("不阻塞")
                condText(c) to joinMeta(meta)
            }
            "varSet" -> "${c.varName} = ${ScriptLogic.formatNum(c.varValue)}" to ""
            "varStep" -> "${c.varName} += ${ScriptLogic.formatNum(c.varDelta)}" to ""
            "varExpr" -> "${c.varName} = ${c.expr}" to ""
            "cursor" -> "游标 ${c.jumpLabel}" to "供 goto 跳转定位"
            "goto", "elseGoto" -> "→ ${c.jumpLabel}" to ""
            "ifGoto", "elifGoto" -> "${condText(c)} → ${c.jumpLabel}" to if (c.condKind == "snap") thresholdMeta(c) else ""
            "break" -> "跳出循环" to ""
            "continue" -> "下一轮" to ""
            else -> c.type to ""
        }
    }

    private fun snapNameLabel(snapId: String): String {
        if (snapId.isBlank()) return "未绑定快照"
        val s = flow.snapshots.firstOrNull { it.id == snapId }
        return s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照"
    }

    private fun thresholdMeta(c: Card): String =
        if (c.thresholdOverride > 0f) "阈值 ${f2(c.thresholdOverride)}" else ""

    // ---------------- 拖拽（积木移动 + 样板复制） ----------------

    private fun refreshEditHighlight() {
        val sel = activeEditCard
        for ((card, pair) in cardViews) {
            val (view, armIdx) = pair
            val isSel = sel != null && card === sel
            if (armIdx >= 0 && view is ScratchBranchChainLayout) {
                if (isSel) view.setArmSelected(armIdx)
            } else {
                view.setSelectedHighlight(isSel)
            }
        }
    }

    private fun clearEditHighlight(card: Card?) {
        val pair = if (card != null) cardViews[card] else null
        if (pair != null) {
            val (view, armIdx) = pair
            if (armIdx >= 0 && view is ScratchBranchChainLayout) {
                view.setArmSelected(-1)
            } else {
                view.setSelectedHighlight(false)
            }
        }
        if (activeEditCard === card) activeEditCard = null
    }

    private fun updateDragAutoScroll(target: View, ev: DragEvent) {
        val sv = scriptScroll ?: return
        val svLoc = IntArray(2)
        val tLoc = IntArray(2)
        sv.getLocationOnScreen(svLoc)
        target.getLocationOnScreen(tLoc)
        val screenY = tLoc[1] + ev.y
        val svTop = svLoc[1].toFloat()
        val svBot = svTop + sv.height
        val hotTop = dp(72f).toFloat()
        val hotBot = dp(96f).toFloat()
        val minV = dp(6f).toFloat()
        val maxV = dp(18f).toFloat()
        val nextVel = when {
            screenY in (svTop - dp(40f))..(svTop + hotTop) -> {
                val ratio = ((svTop + hotTop - screenY) / hotTop).coerceIn(0f, 1f)
                -(minV + (maxV - minV) * ratio).toInt()
            }
            screenY in (svBot - hotBot)..(svBot + dp(40f)) -> {
                val ratio = ((screenY - (svBot - hotBot)) / hotBot).coerceIn(0f, 1f)
                (minV + (maxV - minV) * ratio).toInt()
            }
            else -> 0
        }
        val wasStopped = autoScrollVel == 0
        autoScrollVel = nextVel
        if (nextVel != 0 && wasStopped) {
            dragScrollHandler.removeCallbacks(autoScrollRunnable)
            dragScrollHandler.post(autoScrollRunnable)
        } else if (nextVel == 0) {
            dragScrollHandler.removeCallbacks(autoScrollRunnable)
        }
    }

    private fun stopDragAutoScroll() {
        autoScrollVel = 0
        dragScrollHandler.removeCallbacks(autoScrollRunnable)
    }

    private fun clearChainDropIndicator() {
        activeChainDropView?.setDropIndicatorY(null)
        activeChainDropView?.setDropHighlight(false)
        activeChainDropView = null
    }

    private fun attachBlockDnD(v: View, siblings: MutableList<Card>, startIdx: Int, count: Int, leadCard: Card) {
        v.setOnLongClickListener {
            startBlockDrag(v, siblings, startIdx, count, leadCard)
            true
        }
        v.setOnDragListener { target, ev ->
            when (ev.action) {
                DragEvent.ACTION_DRAG_STARTED ->
                    dragCard != null && ev.clipDescription?.label == DRAG_LABEL
                DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                    updateDragAutoScroll(target, ev)
                    val dc = dragCard
                    clearChainDropIndicator()
                    if (dc == null) {
                        removeIndicator()
                        (target as? ScratchInteractiveBlock)?.setDropHighlight(false)
                    } else if ((isBranchTail(dc.type) || (dragSingleArm && isBranchHead(dc.type))) && isBranchStarter(leadCard.type)) {
                        // 允许把 else / elif / elseClickIf / elseClick（或拆出的单个 if / clickIf）拖到单独的 if/clickIf 下方合并
                        val before = ev.y < target.height / 2f
                        (target as? ScratchInteractiveBlock)?.setDropHighlight(!before)
                        showIndicator(siblings, if (before) startIdx else startIdx + count)
                    } else {
                        (target as? ScratchInteractiveBlock)?.setDropHighlight(false)
                        val before = ev.y < target.height / 2f
                        showIndicator(siblings, if (before) startIdx else startIdx + count)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    (target as? ScratchInteractiveBlock)?.setDropHighlight(false)
                    true
                }
                DragEvent.ACTION_DROP -> {
                    (target as? ScratchInteractiveBlock)?.setDropHighlight(false)
                    if (dragCard != null) {
                        val before = ev.y < target.height / 2f
                        performDrop(siblings, if (before) startIdx else startIdx + count)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    (target as? ScratchInteractiveBlock)?.setDropHighlight(false)
                    clearDrag()
                    true
                }
                else -> true
            }
        }
    }

    /** 合并分支链专属拖拽监听：支持把 else 系列拖进 if - elif - elif 中间无缝重组 */
    private fun attachChainDnD(
        chainView: ScratchBranchChainLayout,
        siblings: MutableList<Card>,
        startIdx: Int,
        endIdx: Int,
        leadCard: Card
    ) {
        val count = endIdx - startIdx
        chainView.setOnLongClickListener {
            startBlockDrag(chainView, siblings, startIdx, count, leadCard)
            true
        }
        chainView.setOnDragListener { target, ev ->
            val cv = target as ScratchBranchChainLayout
            when (ev.action) {
                DragEvent.ACTION_DRAG_STARTED ->
                    dragCard != null && ev.clipDescription?.label == DRAG_LABEL
                DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                    updateDragAutoScroll(target, ev)
                    val dc = dragCard
                    if (dc == null) {
                        removeIndicator()
                        clearChainDropIndicator()
                    } else if (isBranchTail(dc.type) || (dragSingleArm && isBranchHead(dc.type))) {
                        val offset = cv.intraArmInsertOffset(ev.y).coerceIn(0, cv.arms.size)
                        if (offset == 0) {
                            clearChainDropIndicator()
                            showIndicator(siblings, startIdx)
                        } else {
                            removeIndicator()
                            if (activeChainDropView !== cv) clearChainDropIndicator()
                            activeChainDropView = cv
                            cv.setDropHighlight(true)
                            cv.setDropIndicatorY(cv.intraArmSeamY(offset))
                        }
                    } else {
                        clearChainDropIndicator()
                        val before = ev.y < target.height / 2f
                        showIndicator(siblings, if (before) startIdx else endIdx)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    if (activeChainDropView === cv) clearChainDropIndicator()
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val dc = dragCard
                    clearChainDropIndicator()
                    if (dc != null) {
                        if (isBranchTail(dc.type) || (dragSingleArm && isBranchHead(dc.type))) {
                            val offset = cv.intraArmInsertOffset(ev.y).coerceIn(0, cv.arms.size)
                            performDrop(siblings, startIdx + offset)
                        } else {
                            val before = ev.y < target.height / 2f
                            performDrop(siblings, if (before) startIdx else endIdx)
                        }
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    clearChainDropIndicator()
                    clearDrag()
                    true
                }
                else -> true
            }
        }
    }

    private val scrollAutoDragListener = View.OnDragListener { v, ev ->
        when (ev.action) {
            DragEvent.ACTION_DRAG_STARTED -> dragCard != null && ev.clipDescription?.label == DRAG_LABEL
            DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                updateDragAutoScroll(v, ev)
                true
            }
            DragEvent.ACTION_DROP -> {
                if (dragCard != null) {
                    val sv = v as? ScrollView
                    if (sv != null && ev.y >= sv.height - dp(120f)) {
                        performDrop(flow.program, flow.program.size)
                    }
                }
                stopDragAutoScroll()
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> { clearDrag(); true }
            else -> true
        }
    }

    private val overallDragListener = View.OnDragListener { v, ev ->
        when (ev.action) {
            DragEvent.ACTION_DRAG_STARTED -> dragCard != null && ev.clipDescription?.label == DRAG_LABEL
            DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                updateDragAutoScroll(v, ev)
                true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                stopDragAutoScroll()
                false
            }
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
                updateDragAutoScroll(v, ev)
                clearChainDropIndicator()
                val list = panelToList[panel]
                if (dragCard != null && list != null) showIndicator(list, panelIndexAt(panel, list, ev.y))
                else removeIndicator()
                true
            }
            DragEvent.ACTION_DROP -> {
                val list = panelToList[panel]
                if (dragCard != null && list != null) performDrop(list, panelIndexAt(panel, list, ev.y))
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> { clearDrag(); true }
            else -> true
        }
    }

    private fun panelIndexAt(panel: LinearLayout, list: MutableList<Card>, y: Float): Int {
        var lastEnd = 0
        for (i in 0 until panel.childCount) {
            val ch = panel.getChildAt(i)
            if (ch === indicator || ch.tag == "empty_hint") continue
            val start = viewStartIdx[ch] ?: lastEnd
            val end = if (start in list.indices && isBranchStarter(list[start].type)) branchChainEnd(list, start) else start + 1
            if (y < ch.top + ch.height / 2f) return start
            lastEnd = end
        }
        return list.size
    }

    private fun startBlockDrag(v: View, srcList: MutableList<Card>, srcIdx: Int, count: Int, leadCard: Card) {
        dragNew = false
        dragSingleArm = false
        dragCard = leadCard
        dragView = v
        dragSrcList = srcList
        dragSrcIdx = srcIdx
        dragCount = count
        v.alpha = 0.35f
        val data = ClipData.newPlainText(DRAG_LABEL, "move:${leadCard.type}")
        try {
            v.startDragAndDrop(data, View.DragShadowBuilder(v), null, 0)
        } catch (t: Throwable) {
            clearDrag()
            toast("开始拖动失败: ${t.message}")
        }
    }

    /** 从合并分支链中通过「拆出」按钮直接拖出单层分支（落点不在分支内自动退化为独立积木） */
    private fun startArmDetachDrag(shadowHost: View, srcList: MutableList<Card>, srcIdx: Int, armCard: Card) {
        dragNew = false
        dragSingleArm = true
        dragCard = armCard
        dragView = shadowHost
        dragSrcList = srcList
        dragSrcIdx = srcIdx
        dragCount = 1
        shadowHost.alpha = 0.35f
        val data = ClipData.newPlainText(DRAG_LABEL, "detach:${armCard.type}")
        try {
            shadowHost.startDragAndDrop(data, View.DragShadowBuilder(shadowHost), null, 0)
        } catch (t: Throwable) {
            clearDrag()
            toast("开始拖出失败: ${t.message}")
        }
    }

    private fun startPaletteDrag(v: View, type: String, presetFuncId: String = "") {
        dragNew = true
        dragCard = defaultCard(type, presetFuncId = presetFuncId)
        dragView = v
        dragSrcList = null
        dragSrcIdx = -1
        dragCount = 1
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

    private fun containsList(rootCards: List<Card>, target: List<Card>): Boolean {
        for (c in rootCards) {
            if (c.body === target || containsList(c.body, target)) return true
        }
        return false
    }

    private fun showIndicator(list: MutableList<Card>, index: Int) {
        val panel = listToPanel[list] ?: return
        if (dropList === list && dropIndex == index && indicator != null) return
        removeIndicator()
        val ind = View(this).apply {
            background = rounded(ScratchGeom.ACTIVE_GLOW_COLOR, 3f, Color.WHITE, 1f)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(5f)).apply {
                topMargin = dp(1f); bottomMargin = dp(2f)
            }
        }
        // 把逻辑 list 索引映射到合并视图的 child index
        var childPos = panel.childCount
        for (i in 0 until panel.childCount) {
            val ch = panel.getChildAt(i)
            val s = viewStartIdx[ch] ?: continue
            if (index <= s) {
                childPos = i
                break
            }
        }
        try { panel.addView(ind, childPos.coerceIn(0, panel.childCount)) } catch (_: Throwable) { panel.addView(ind) }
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
        stopDragAutoScroll()
        removeIndicator()
        clearChainDropIndicator()
        dragView?.alpha = 1f
        dragView = null
        dragCard = null
        dragNew = false
        dragSrcList = null
        dragSrcIdx = -1
        dragCount = 1
        dragSingleArm = false
    }

    private fun performDrop(targetList: MutableList<Card>, index: Int) {
        val dc = dragCard ?: run { clearDrag(); return }
        val isNew = dragNew
        val isSingleArm = dragSingleArm
        val count = if (isNew) 1 else dragCount.coerceAtLeast(1)
        removeIndicator()
        clearChainDropIndicator()

        val srcList = dragSrcList
        val srcIdx = dragSrcIdx
        if (!isNew) {
            if (srcList == null || srcIdx < 0 || srcIdx + count > srcList.size) { clearDrag(); return }
            if (!isSingleArm && !CardRules.chainRemovalOk(srcList, srcIdx, count)) {
                toast("后面的分支（elif / else / else click）依赖这个积木，先处理后面的分支")
                clearDrag(); return
            }
        }
        // 计算移除后的插入位置
        var ins = index.coerceIn(0, targetList.size)
        if (!isNew && srcList === targetList) {
            if (ins in srcIdx..(srcIdx + count)) { clearDrag(); return }
            if (srcIdx + count <= ins) ins -= count
        }

        // 用模拟列表校验首块插入是否合法（单层拆出拖放时，模拟原链头部被移走后第二层升格）
        val sim = ArrayList<Card>(targetList.size + count)
        if (!isNew && srcList === targetList) {
            for (i in targetList.indices) if (i !in srcIdx until (srcIdx + count)) sim.add(targetList[i])
            if (isSingleArm && srcIdx < sim.size && srcIdx + 1 < targetList.size && CardRules.isAttachedBranchTail(targetList[srcIdx + 1])) {
                val prevSim = sim.getOrNull(srcIdx - 1)
                if (prevSim == null || !isBranchHead(prevSim.type) || prevSim.detached) {
                    val copyNext = sim[srcIdx].copy(type = CardRules.promoteToStandalone(sim[srcIdx].type), detached = false)
                    sim[srcIdx] = copyNext
                }
            }
        } else {
            sim.addAll(targetList)
        }
        ins = ins.coerceIn(0, sim.size)
        val movingCards: List<Card> = if (isNew) {
            val allowed = CardRules.availableDetectedSnapIdsForList(flow, sim, ins)
            listOf(defaultCard(dc.type, allowed, dc.funcId))
        } else {
            srcList!!.subList(srcIdx, srcIdx + count).toList()
        }
        val lead = movingCards.first()
        // 禁止把容器或分支链拖进自己的内部卡槽
        if (!isNew && containsList(movingCards, targetList)) {
            toast("不能把积木拖进它自己的内部")
            clearDrag(); return
        }

        val origType = lead.type
        val wasDetached = lead.detached
        var autoPromoted = false
        var rejoinChain = false
        var finalIns = ins
        var adjustedToChainEnd = false

        if (isSingleArm) {
            // 单层分支拆出拖放：
            //  - 落点在分支链内：并入该链（if → elif / clickIf → elseClickIf）
            //  - 落点在分支链外：自动退化为独立积木（elif / else → if，elseClickIf → clickIf，elseClick → tap/drag）
            val probeChain = CardRules.findChainStartForDrop(sim, ins)
            if (probeChain >= 0) {
                if (isBranchStarter(lead.type)) {
                    lead.type = CardRules.upgradeToBranchTail(lead.type)
                }
                val (normIns, adj) = CardRules.normalizeBranchDropIndex(sim, ins, lead)
                finalIns = normIns
                adjustedToChainEnd = adj
                val chainEndIdx = CardRules.chainEnd(sim, probeChain)
                val hasExistingEnd = chainEndIdx > probeChain + 1 &&
                    isBranchEnd(sim[chainEndIdx - 1].type) &&
                    !sim[chainEndIdx - 1].detached
                if (isBranchEnd(lead.type) && hasExistingEnd) {
                    lead.type = origType
                    toast("该分支链末尾已有 else / else click，无法重复并入")
                    clearDrag(); return
                }
                lead.detached = false
                rejoinChain = true
            } else {
                promoteDetachedCard(lead)
                autoPromoted = lead.type != origType || wasDetached
            }
        } else {
            // 普通拖放：若把 else / elif / elseClickIf / elseClick 拖进分支链中间，自动归一化插入槽位
            val (normIns, adj) = CardRules.normalizeBranchDropIndex(sim, ins, lead)
            finalIns = normIns
            adjustedToChainEnd = adj
            val targetChainStart = if (isBranchTail(lead.type)) CardRules.findChainStartForDrop(sim, finalIns) else -1
            if (targetChainStart >= 0 && isBranchTail(lead.type)) {
                val chainEndIdx = CardRules.chainEnd(sim, targetChainStart)
                val hasExistingEnd = chainEndIdx > targetChainStart + 1 &&
                    isBranchEnd(sim[chainEndIdx - 1].type) &&
                    !sim[chainEndIdx - 1].detached
                if (isBranchEnd(lead.type) && hasExistingEnd) {
                    toast("该分支链末尾已有 else / else click，无法重复并入")
                    clearDrag(); return
                }
                rejoinChain = true
            }
            if (rejoinChain) lead.detached = false
        }

        if (!insertOk(sim, finalIns, lead)) {
            lead.type = origType
            lead.detached = wasDetached
            val msg = when (lead.type) {
                "elif", "elseClickIf" -> "${blockTheme(lead.type).tag} 只能接在 if / click if / elif / else click if 下方"
                "else", "elseClick" -> "${blockTheme(lead.type).tag} 只能接在 if / click if / elif / else click if 下方，且后面不能再接分支"
                else -> "不能插进分支链中间"
            }
            toast(msg)
            clearDrag(); return
        }
        if (!isNew && srcList === targetList && srcIdx == finalIns && lead.detached == wasDetached && lead.type == origType) {
            clearDrag(); return
        }

        if (!isNew) {
            val nextAfterSrc = if (isSingleArm && srcIdx + 1 < srcList!!.size) srcList[srcIdx + 1] else null
            for (k in (srcIdx + count - 1) downTo srcIdx) srcList!!.removeAt(k)
            // 若单层拆出的是原分支头，自动把紧跟的第二个已接入分支升格为新头
            if (isSingleArm && nextAfterSrc != null && srcIdx < srcList!!.size && srcList[srcIdx] === nextAfterSrc && CardRules.isAttachedBranchTail(nextAfterSrc)) {
                val prevSrc = srcList.getOrNull(srcIdx - 1)
                if (prevSrc == null || !isBranchHead(prevSrc.type) || prevSrc.detached) {
                    promoteDetachedCard(nextAfterSrc)
                }
            }
        }
        targetList.addAll(finalIns.coerceIn(0, targetList.size), movingCards)
        clearDrag()
        save()
        rebuild()
        when {
            autoPromoted -> toast("已拆出为独立「${blockTheme(lead.type).tag}」")
            rejoinChain && (wasDetached || isSingleArm) -> toast("已并入分支链")
            adjustedToChainEnd && isBranchEnd(lead.type) -> toast("已自动并入分支链末尾")
        }
    }

    // ---------------- 弹窗卡片（统一高对比风格 + 积木主题色条） ----------------

    internal fun styledCardDialog(title: String, accentColor: Int): Pair<androidx.appcompat.app.AlertDialog, LinearLayout> {
        lateinit var dlg: androidx.appcompat.app.AlertDialog
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colSurface, 18f, colBorder, 1.3f)
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10f))
        }
        head.addView(View(this).apply {
            background = rounded(accentColor, 2f)
        }, LinearLayout.LayoutParams(dp(4f), dp(18f)).apply { marginEnd = dp(8f) })
        head.addView(text(title, 16f, colText, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val closeBgNormal = if (isDarkTheme) 0xFF233042.toInt() else colSurfaceMuted
        val closeBgHover = if (isDarkTheme) 0xFF2D3E55.toInt() else 0xFFE2E8F0.toInt()
        val closeBgPress = if (isDarkTheme) 0xFF394F6B.toInt() else 0xFFCBD5E1.toInt()
        head.addView(
            ScratchActionIconView(
                context = this,
                dp = d,
                kind = ScratchActionIconView.Kind.CLOSE,
                iconColor = colSub,
                bgNormal = closeBgNormal,
                bgHover = closeBgHover,
                bgPressed = closeBgPress,
                strokeNormal = colBorder,
                strokeActive = colPrimaryBorder
            ).apply {
                contentDescription = "关闭"
                setOnClickListener { dlg.dismiss() }
            }
        )
        card.addView(head)
        card.addView(View(this).apply { setBackgroundColor(colDividerSoft) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(1f).coerceAtLeast(1)))
        dlg = MaterialAlertDialogBuilder(this).setView(card).create()
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.setOnShowListener {
            val targetW = Math.min((resources.displayMetrics.widthPixels * 0.86f).toInt(), dp(400f))
            dlg.window?.setLayout(targetW, WRAP_CONTENT)
        }
        return dlg to card
    }

    internal fun dialogFooter(
        dlg: androidx.appcompat.app.AlertDialog,
        confirmText: String = "保存",
        confirmBg: Int = colPrimary,
        confirmStroke: Int = colPrimaryDark,
        onConfirm: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(16f), 0, 0)
        val cancelRipple = if (isDarkTheme) 0x22FFFFFF else 0x140F172A
        val cancelBg = if (isDarkTheme) colSurfaceMuted else colSurface
        addView(text("取消", 13.5f, colText, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            background = roundedRipple(cancelBg, 10f, cancelRipple, colOutlineStroke, 1.2f)
            setOnClickListener { dlg.dismiss() }
        })
        addView(text(confirmText, 13.5f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
            background = roundedRipple(confirmBg, 10f, 0x33FFFFFF, confirmStroke, 1.2f)
            setOnClickListener { onConfirm() }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(8f)
        })
    }

    internal fun confirmDialog(
        title: String,
        message: String,
        accentColor: Int = colPrimary,
        confirmText: String = "确定",
        danger: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val (dlg, card) = styledCardDialog(title, accentColor)
        card.addView(text(message, 13f, colSub).apply {
            setLineSpacing(dp(3f).toFloat(), 1f)
            setPadding(dp(2f), dp(12f), dp(2f), dp(2f))
        })
        card.addView(
            dialogFooter(
                dlg,
                confirmText = confirmText,
                confirmBg = if (danger) COL_BREAK else colPrimary,
                confirmStroke = if (danger) 0xFF991B1B.toInt() else colPrimaryDark
            ) {
                onConfirm()
                dlg.dismiss()
            }
        )
        dlg.show()
    }

    internal fun chooseItemDialog(title: String, accentColor: Int, items: List<String>, onPick: (Int) -> Unit) {
        val (dlg, card) = styledCardDialog(title, accentColor)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6f), 0, 0)
        }
        val itemRipple = if (isDarkTheme) 0x2660A5FA else 0x221D4ED8
        for ((i, label) in items.withIndex()) {
            list.addView(text(label, 13.5f, colPrimaryInk, true).apply {
                setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                background = roundedRipple(colPrimarySoft, 10f, itemRipple, colPrimaryBorder, 1.2f)
                setOnClickListener {
                    dlg.dismiss()
                    onPick(i)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(7f)
            })
        }
        val sc = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        val h = if (items.size > 6) (resources.displayMetrics.heightPixels * 0.42f).toInt() else WRAP_CONTENT
        card.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, h))
        val cancelRipple = if (isDarkTheme) 0x22FFFFFF else 0x140F172A
        val cancelBg = if (isDarkTheme) colSurfaceMuted else colSurface
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12f), 0, 0)
            addView(text("取消", 13.5f, colText, true).apply {
                setPadding(dp(18f), dp(9f), dp(18f), dp(9f))
                background = roundedRipple(cancelBg, 10f, cancelRipple, colOutlineStroke, 1.2f)
                setOnClickListener { dlg.dismiss() }
            })
        })
        dlg.show()
    }

    internal fun choosePoint(title: String, card: Card, onPick: (String) -> Unit) {
        val allowed = CardRules.availableDetectedSnapIds(flow, card)
        val opts = PointRefs.scopedPoints(flow, allowed)
        if (opts.isEmpty()) {
            val msg = if (flow.snapshots.any { it.rels.isNotEmpty() }) {
                "暂无可选点：还没有绝对点，瞄准点需先在当前分支/循环前文检测到快照"
            } else {
                "还没有坐标点，请回编辑层用「+点」创建"
            }
            toast(msg)
            return
        }
        chooseItemDialog(title, COL_TAP, opts.map { it.label }) { i -> onPick(opts[i].ref) }
    }

    internal fun chooseSnapshot(title: String, allowNone: Boolean, onPick: (String) -> Unit) {
        val list = ArrayList<Pair<String, String>>()
        if (allowNone) list.add("" to "未绑定快照")
        for (s in flow.snapshots) {
            list.add(s.id to ((s.name.takeIf { it.isNotBlank() } ?: s.id) + "（阈值 ${f2(s.threshold)}）"))
        }
        if (list.isEmpty()) {
            toast("还没有快照，请回编辑层用「采样」创建或从全局库导入")
            return
        }
        chooseItemDialog(title, COL_BRANCH, list.map { it.second }) { i -> onPick(list[i].first) }
    }

    private fun darken(color: Int, factor: Float = 0.72f): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    /** 构造高对比自定义表单对话框：validate 返回 false 则保持打开 */
    internal fun formDialog(title: String, accentColor: Int, box: LinearLayout, validate: () -> Boolean, onSaved: () -> Unit) {
        val (dlg, card) = styledCardDialog(title, accentColor)
        val editing = activeEditCard
        dlg.setOnDismissListener { clearEditHighlight(editing) }
        val sc = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            addView(box, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        card.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        card.addView(dialogFooter(dlg, "保存", accentColor, darken(accentColor)) {
            if (validate()) {
                onSaved()
                dlg.dismiss()
            }
        })
        dlg.show()
    }

    internal fun fieldRow(label: String, value: String, signed: Boolean = true, decimal: Boolean = false): Pair<LinearLayout, EditText> {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(text(label, 12f, colSub, true).apply { setPadding(dp(2f), dp(10f), 0, dp(4f)) })
        val et = EditText(this).apply {
            setText(value)
            textSize = 14f
            setTextColor(colText)
            setHintTextColor(colMuted)
            setSingleLine(true)
            background = rounded(colSurfaceMuted, 10f, colBorder, 1.2f)
            inputType = when {
                decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                signed -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                else -> InputType.TYPE_CLASS_NUMBER
            }
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            setSelection(text.length)
        }
        row.addView(et)
        return row to et
    }

    internal fun pairRow(left: View, right: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(right, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(10f)
        })
    }

    internal fun formBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(6f), 0, 0)
    }

    private fun editCard(card: Card) {
        if (card.type == "else" || card.type == "break" || card.type == "continue") return
        val prev = activeEditCard
        if (prev != null && prev !== card) clearEditHighlight(prev)
        activeEditCard = card
        refreshEditHighlight()
        when (card.type) {
            "delay" -> {
                val box = formBox()
                val (r, et) = fieldRow("延时（ms）", card.ms.toString(), signed = true)
                box.addView(r)
                formDialog("delay", COL_DELAY, box, {
                    val v = et.text.toString().trim().toIntOrNull()
                    if (v == null || v < 0) { toast("delay 请输入 ≥0 的整数 ms"); false } else true
                }) {
                    card.ms = (et.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
                    save(); rebuild()
                }
            }
            "tap" -> editTap(card)
            "drag", "path" -> editDrag(card)
            "func" -> editFunc(card)
            "multiTap" -> editMultiTap(card)
            "whileClick" -> editWhileClick(card)
            "clickIf", "elseClickIf" -> editClickIf(card)
            "elseClick" -> editElseClick(card)
            "if", "elif" -> editBranch(card)
            "while" -> editWhile(card)
            "delayUntil" -> editDelayUntilWithPostClick(card)
            "varSet" -> editVarSet(card)
            "varStep" -> editVarStep(card)
            "varExpr" -> editVarExpr(card)
            "cursor" -> editCursor(card)
            "goto", "elseGoto" -> editGoto(card)
            "ifGoto", "elifGoto" -> editIfGoto(card)
            "else" -> {}
            "break", "continue" -> {}
            else -> {}
        }
    }

    private fun promptFuncNameDialog(
        title: String,
        initial: String,
        confirmText: String,
        onDone: (String) -> Unit
    ) {
        val box = formBox()
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(text("名称（所有脚本均可按此名字调用）", 12f, colSub, true).apply {
            setPadding(dp(2f), dp(6f), 0, dp(4f))
        })
        val et = EditText(this).apply {
            setText(initial)
            hint = "如：关弹窗、领奖励"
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
        formDialog(title, COL_FUNC, box, {
            val nm = et.text.toString().trim()
            when {
                nm.isEmpty() -> { toast("func 名称不能为空"); false }
                nm.length > 36 -> { toast("func 名称最多 36 字"); false }
                FlowStore.isReservedName(nm) -> { toast("不能使用保留名称「$nm」"); false }
                else -> true
            }
        }) {
            onDone(et.text.toString().trim())
        }
    }

    /** 将当前脚本（含素材与积木）新建为一个全局 func，可自动剥离最外层无限 while */
    private fun openSaveScriptAsFuncDialog() {
        val box = formBox()
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(text("新 func 名称（保存后所有脚本共用，不改动当前脚本）", 12f, colSub, true).apply {
            setPadding(dp(2f), dp(6f), 0, dp(4f))
        })
        val suggested = store.uniqueFuncName(flow.name.ifBlank { "新 func" })
        val et = EditText(this).apply {
            setText(suggested)
            hint = "如：自动领奖、关弹窗"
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

        val wrappedInInfWhile = flow.program.size == 1 &&
            flow.program[0].type == "while" &&
            flow.program[0].snapId.isBlank() &&
            flow.program[0].maxRounds == 0 &&
            flow.program[0].maxTimeMs == 0
        val swUnwrap = if (wrappedInInfWhile) {
            switchCard("去掉最外层无限 while（推荐，方便被调用）", true).also {
                box.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(12f)
                })
            }
        } else null

        formDialog("将当前脚本新建为 func", COL_FUNC, box, {
            val nm = et.text.toString().trim()
            when {
                nm.isEmpty() -> { toast("func 名称不能为空"); false }
                nm.length > 36 -> { toast("func 名称最多 36 字"); false }
                FlowStore.isReservedName(nm) -> { toast("不能使用保留名称「$nm」"); false }
                else -> true
            }
        }) {
            val nm = et.text.toString().trim()
            val cloned = Flow.fromJson(org.json.JSONObject(flow.toJson().toString()))
            if (swUnwrap?.isChecked == true && cloned.program.size == 1 && cloned.program[0].type == "while") {
                cloned.program = ArrayList(cloned.program[0].body)
            }
            val srcImg = editingFuncId?.let { store.funcImgDir(it) } ?: store.imgDir
            val created = store.createFuncFromFlow(nm, cloned, srcImg)
            if (created != null) {
                toast("已新建全局 func「${created.name}」")
                rebuild()
            } else {
                toast("新建 func 失败")
            }
        }
    }

    private fun editFunc(card: Card) {
        val (dlg, rootCard) = styledCardDialog("选择调用的全局 func", COL_FUNC)
        dlg.setOnDismissListener { clearEditHighlight(card) }
        var sel = card.funcId
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        val curCallerFn = activeFuncId

        fun renderList() {
            listBox.removeAllViews()
            val funcs = store.listFuncs()
            if (funcs.isEmpty()) {
                listBox.addView(text("还没有全局 func\n点下方「＋ 新建 func」创建一个", 13f, colMuted).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(dp(3f).toFloat(), 1f)
                    setPadding(dp(8f), dp(18f), dp(8f), dp(18f))
                })
                return
            }
            val fnSoft = if (isDarkTheme) 0xFF33182B.toInt() else 0xFFFDF2F8.toInt()
            val fnBorder = if (isDarkTheme) 0xFF9D174D.toInt() else 0xFFF9A8D4.toInt()
            val fnInk = if (isDarkTheme) 0xFFF9A8D4.toInt() else 0xFF9D174D.toInt()
            val itemRipple = if (isDarkTheme) 0x26F472B6 else 0x22DB2777

            for (fn in funcs) {
                val active = fn.id == sel
                val cycle = curCallerFn != null && store.wouldCreateFuncCycle(curCallerFn, fn.id)
                val label = buildString {
                    append(if (active) "✓ " else "")
                    append("「${fn.name}」 · ${fn.components} 素材 · ${fn.cards} 积木")
                    if (cycle) append("（递归不可选）")
                }
                val item = text(
                    label,
                    13.5f,
                    when {
                        cycle -> colMuted
                        active -> Color.WHITE
                        else -> fnInk
                    },
                    bold = active || !cycle
                ).apply {
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                    background = when {
                        cycle -> rounded(colSurfaceMuted, 10f, colBorder, 1f)
                        active -> roundedRipple(COL_FUNC, 10f, 0x33FFFFFF, 0xFF9D174D.toInt(), 1.2f)
                        else -> roundedRipple(fnSoft, 10f, itemRipple, fnBorder, 1.2f)
                    }
                    isEnabled = !cycle
                    setOnClickListener {
                        sel = fn.id
                        renderList()
                    }
                }
                listBox.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                })
            }
        }
        renderList()

        val sc = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listBox)
        }
        rootCard.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))

        val fnSoft = if (isDarkTheme) 0xFF33182B.toInt() else 0xFFFDF2F8.toInt()
        val fnBorder = if (isDarkTheme) 0xFF9D174D.toInt() else 0xFFF9A8D4.toInt()
        val fnInk = if (isDarkTheme) 0xFFF9A8D4.toInt() else 0xFF9D174D.toInt()
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10f), 0, 0)
        }
        val newBtn = text("＋ 新建 func", 12.5f, fnInk, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40f)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = roundedRipple(fnSoft, 10f, 0x22DB2777, fnBorder, 1.1f)
            setOnClickListener {
                promptFuncNameDialog("新建全局 func", store.uniqueFuncName("新 func"), "创建") { nm ->
                    val created = store.createFunc(nm)
                    if (created != null) {
                        sel = created.id
                        renderList()
                    } else {
                        toast("创建失败")
                    }
                }
            }
        }
        val editSelectedBtn = text("编辑所选 func 积木", 12.5f, colText, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40f)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = roundedRipple(colSurfaceMuted, 10f, 0x220F172A, colOutlineStroke, 1.1f)
            setOnClickListener {
                if (sel.isBlank() || store.funcInfo(sel) == null) {
                    toast("请先选择或新建一个 func")
                    return@setOnClickListener
                }
                card.funcId = sel
                save(); rebuild()
                dlg.dismiss()
                startActivity(
                    android.content.Intent(this@ProgrammingActivity, ProgrammingActivity::class.java)
                        .putExtra(EXTRA_FUNC_ID, sel)
                )
            }
        }
        toolRow.addView(newBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        toolRow.addView(editSelectedBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.25f).apply {
            marginStart = dp(8f)
        })
        rootCard.addView(toolRow)

        rootCard.addView(dialogFooter(dlg, "保存", COL_FUNC, darken(COL_FUNC)) {
            if (sel.isBlank() || store.funcInfo(sel) == null) {
                toast("请先选择要调用的 func")
                return@dialogFooter
            }
            if (curCallerFn != null && store.wouldCreateFuncCycle(curCallerFn, sel)) {
                toast("不能产生递归调用")
                return@dialogFooter
            }
            card.funcId = sel
            save(); rebuild()
            dlg.dismiss()
        })
        dlg.show()
    }

    private fun openFuncManagerDialog() {
        val (dlg, rootCard) = styledCardDialog("全局 func 管理（所有脚本共用）", COL_FUNC)
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        val fnSoft = if (isDarkTheme) 0xFF33182B.toInt() else 0xFFFDF2F8.toInt()
        val fnBorder = if (isDarkTheme) 0xFF9D174D.toInt() else 0xFFF9A8D4.toInt()
        val fnInk = if (isDarkTheme) 0xFFF9A8D4.toInt() else 0xFF9D174D.toInt()

        fun renderFuncs() {
            listBox.removeAllViews()
            val funcs = store.listFuncs()
            if (funcs.isEmpty()) {
                listBox.addView(text("暂无全局 func\n新建后可在任意脚本的「func」页签中直接调用", 13f, colMuted).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(dp(3f).toFloat(), 1f)
                    setPadding(dp(8f), dp(18f), dp(8f), dp(18f))
                })
                return
            }
            for (fn in funcs) {
                val cardWrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(colSurfaceMuted, 12f, colBorder, 1f)
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                }
                val isSelf = fn.id == activeFuncId
                val titleStr = fn.name + if (isSelf) "（当前正在编辑）" else ""
                cardWrap.addView(text(titleStr, 14f, colText, true))
                cardWrap.addView(text("${fn.components} 素材 · ${fn.cards} 积木", 11.5f, colMuted).apply {
                    setPadding(0, dp(2f), 0, dp(8f))
                })
                val ops = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                fun opPill(label: String, fg: Int, bg: Int, border: Int, onTap: () -> Unit): TextView =
                    text(label, 12f, fg, true).apply {
                        gravity = Gravity.CENTER
                        minHeight = dp(34f)
                        setPadding(dp(11f), dp(6f), dp(11f), dp(6f))
                        background = roundedRipple(bg, 8f, 0x220F172A, border, 1f)
                        setOnClickListener { onTap() }
                    }
                if (!isSelf) {
                    ops.addView(opPill("改积木", fnInk, fnSoft, fnBorder) {
                        dlg.dismiss()
                        startActivity(
                            android.content.Intent(this@ProgrammingActivity, ProgrammingActivity::class.java)
                                .putExtra(EXTRA_FUNC_ID, fn.id)
                        )
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6f) })
                }
                ops.addView(opPill("改名", colText, colSurface, colOutlineStroke) {
                    promptFuncNameDialog("重命名 func", fn.name, "改名") { newNm ->
                        if (newNm == fn.name) return@promptFuncNameDialog
                        if (store.funcExistsName(newNm, excludeId = fn.id)) {
                            toast("已有同名 func「$newNm」")
                        } else if (store.renameFunc(fn.id, newNm)) {
                            if (fn.id == activeFuncId) flow.name = newNm
                            renderFuncs()
                            rebuild()
                        } else {
                            toast("改名失败")
                        }
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6f) })
                val delBg = if (isDarkTheme) 0xFF3F1D24.toInt() else 0xFFFEF2F2.toInt()
                val delBorder = if (isDarkTheme) 0xFF991B1B.toInt() else 0xFFFCA5A5.toInt()
                ops.addView(opPill("删除", COL_BREAK, delBg, delBorder) {
                    confirmDialog(
                        title = "删除 func「${fn.name}」？",
                        message = "删除后不可恢复，所有调用该 func 的积木将失效。",
                        accentColor = COL_BREAK,
                        confirmText = "删除",
                        danger = true
                    ) {
                        store.deleteFunc(fn.id)
                        renderFuncs()
                        rebuild()
                    }
                })
                cardWrap.addView(ops)
                listBox.addView(cardWrap, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                })
            }
        }
        renderFuncs()

        val sc = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listBox)
        }
        val h = if (store.listFuncs().size > 3) (resources.displayMetrics.heightPixels * 0.44f).toInt() else WRAP_CONTENT
        rootCard.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, h))

        val footRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        val addBtn = text("＋ 新建 func", 13.5f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = roundedRipple(COL_FUNC, 10f, 0x33FFFFFF, darken(COL_FUNC), 1.2f)
            setOnClickListener {
                promptFuncNameDialog("新建全局 func", store.uniqueFuncName("新 func"), "创建") { nm ->
                    if (store.createFunc(nm) != null) {
                        renderFuncs()
                        rebuild()
                    } else {
                        toast("创建失败")
                    }
                }
            }
        }
        val closeBtn = text("关闭", 13.5f, colText, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            background = roundedRipple(if (isDarkTheme) colSurfaceMuted else colSurface, 10f, 0x1A0F172A, colOutlineStroke, 1.2f)
            setOnClickListener { dlg.dismiss() }
        }
        footRow.addView(addBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        footRow.addView(closeBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(10f)
        })
        rootCard.addView(footRow)
        dlg.show()
    }

    internal fun choosePointForSnap(title: String, preferSnapId: String, card: Card, onPick: (String) -> Unit) {
        val allowed = CardRules.availableDetectedSnapIds(flow, card, overrideSnapId = preferSnapId)
        val snap = flow.snapshots.firstOrNull { it.id == preferSnapId }
        val opts = ArrayList<PointRefs.Option>()
        val usedRefs = HashSet<String>()
        if (snap != null) {
            val sName = snap.name.takeIf { it.isNotBlank() } ?: snap.id
            for (rp in snap.rels) {
                val ref = PointRefs.rel(snap.id, rp.id)
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                opts.add(PointRefs.Option(ref, "「$sName.$nm」（本快照瞄准点）"))
                usedRefs.add(ref)
            }
        }
        for (o in PointRefs.scopedPoints(flow, allowed)) {
            if (usedRefs.add(o.ref)) opts.add(o)
        }
        if (opts.isEmpty()) {
            toast("还没有可用坐标点，请先为所选快照采样瞄准点或用「+点」创建")
            return
        }
        chooseItemDialog(title, COL_BRANCH, opts.map { it.label }) { i -> onPick(opts[i].ref) }
    }

    private fun editMultiTap(card: Card) {
        val allowed = CardRules.availableDetectedSnapIds(flow, card)
        val box = formBox()
        var sel = card.ptA
        val ptBtn = selectRow("坐标点：" + PointRefs.displayName(flow, sel) + "  ›") { }
        ptBtn.setOnClickListener {
            choosePoint("选择连点的坐标点", card) { ref ->
                sel = ref
                ptBtn.text = "坐标点：" + PointRefs.displayName(flow, ref) + "  ›"
            }
        }
        box.addView(ptBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        val (r1, cntEt) = fieldRow("连点次数 (≥1)", card.repeatCount.coerceAtLeast(1).toString())
        val (r2, ivEt) = fieldRow("每次间隔 ms (≥0)", card.intervalMs.coerceAtLeast(0).toString())
        box.addView(pairRow(r1, r2))
        val (r3, durEt) = fieldRow("按住时长 ms (≥1)", card.dur.coerceAtLeast(1).toString())
        val (r4, jitEt) = fieldRow("随机抖动 px (0=不抖)", card.jitter.coerceAtLeast(0).toString())
        box.addView(pairRow(r3, r4))
        val swBlock = switchCard("期间阻塞（关 = 发出连点后立即执行后续积木）", card.blocking)
        box.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) })
        formDialog("连点设置", COL_WHILE, box, {
            val cnt = cntEt.text.toString().trim().toIntOrNull()
            val iv = ivEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
            val dur = durEt.text.toString().trim().toIntOrNull()
            val jit = jitEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
            when {
                sel.isBlank() -> { toast("请选择坐标点"); false }
                !PointRefs.isAllowedInScope(sel, allowed) -> { toast("该瞄准点所属快照尚未在当前分支/循环前文检测到，请重新选择"); false }
                cnt == null || cnt < 1 -> { toast("连点次数至少 1 次"); false }
                iv == null || iv < 0 -> { toast("每次间隔请输入 ≥0 的整数 ms"); false }
                dur == null || dur < 1 -> { toast("按住时长至少 1 ms"); false }
                jit == null || jit < 0 -> { toast("随机抖动请输入 ≥0 的整数 px"); false }
                else -> true
            }
        }) {
            card.ptA = sel
            card.repeatCount = (cntEt.text.toString().trim().toIntOrNull() ?: 5).coerceAtLeast(1)
            card.intervalMs = (ivEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.dur = (durEt.text.toString().trim().toIntOrNull() ?: 40).coerceAtLeast(1)
            card.jitter = (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.blocking = swBlock.isChecked
            save(); rebuild()
        }
    }

    private fun editClickIf(card: Card) {
        val box = formBox()
        var selSnap = card.snapId
        var isDrag = card.dragMode
        var selA = card.ptA
        var selB = card.ptB
        val defs = AppPrefs.getDefaults(this)
        var selType = if (card.type == "elseClickIf") "elseClickIf" else "clickIf"

        // 顶部切换：click if ↔ else click if
        val typeTray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colPanel, 10f, colBorder, 1f)
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        val typeA = text("click if（独立）", 12.5f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        val typeB = text("else click if（接分支）", 12.5f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        fun refreshTypeTray() {
            val isElse = selType == "elseClickIf"
            typeA.setTextColor(if (!isElse) Color.WHITE else colSub)
            typeA.background = if (!isElse) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            typeB.setTextColor(if (isElse) Color.WHITE else colSub)
            typeB.background = if (isElse) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
        }
        typeA.setOnClickListener { selType = "clickIf"; refreshTypeTray() }
        typeB.setOnClickListener { selType = "elseClickIf"; refreshTypeTray() }
        typeTray.addView(typeA, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        typeTray.addView(typeB, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
        box.addView(typeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
        refreshTypeTray()
        val titlePrefix = if (selType == "elseClickIf") "else click if" else "click if"

        val modeTray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colPanel, 10f, colBorder, 1f)
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        val tapModeBtn = text("单击", 13f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(8f), 0, dp(8f))
        }
        val dragModeBtn = text("拖动", 13f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(8f), 0, dp(8f))
        }
        modeTray.addView(tapModeBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        modeTray.addView(dragModeBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
        box.addView(modeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4f) })

        val snapBtn = selectRow("") { }
        fun refreshSnapLabel() {
            if (selSnap.isBlank()) {
                snapBtn.text = "目标快照：请选择快照  ›"
            } else {
                val s = flow.snapshots.firstOrNull { it.id == selSnap }
                snapBtn.text = "目标快照：" + (s?.name?.takeIf { it.isNotBlank() } ?: "已删除快照") + "  ›"
            }
        }
        refreshSnapLabel()
        box.addView(snapBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

        val btnA = selectRow("") { }
        val btnB = selectRow("") { }
        fun refreshPointLabels() {
            val prefixA = if (isDrag) "起点：" else "点击点："
            btnA.text = prefixA + PointRefs.displayName(flow, selA) + "  ›"
            btnB.text = "终点：" + PointRefs.displayName(flow, selB) + "  ›"
        }
        refreshPointLabels()
        box.addView(btnA, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
        box.addView(btnB, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

        val initialTapDur = if (!card.dragMode) card.dur else defs.tapDur
        val initialDragDur = if (card.dragMode) card.dur else defs.dragDur
        val (rDur, durEt) = fieldRow(
            if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)",
            if (isDrag) initialDragDur.toString() else initialTapDur.toString()
        )
        val (rJit, jitEt) = fieldRow("随机抖动 px (0=不抖)", card.jitter.toString())
        val durJitRow = pairRow(rDur, rJit)
        box.addView(durJitRow)
        val swBlock = switchCard("阻塞（关=与相邻点击同时发出）", card.blocking)
        box.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
        val (rThr, thrEt) = fieldRow("阈值覆盖（0.50~1.00，0=用默认）", if (card.thresholdOverride > 0f) f2(card.thresholdOverride) else "0", decimal = true)
        box.addView(rThr)

        fun applyModeUi(resetDurIfUntouched: Boolean) {
            tapModeBtn.setTextColor(if (!isDrag) Color.WHITE else colSub)
            tapModeBtn.background = if (!isDrag) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            dragModeBtn.setTextColor(if (isDrag) Color.WHITE else colSub)
            dragModeBtn.background = if (isDrag) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            btnB.visibility = if (isDrag) View.VISIBLE else View.GONE
            rJit.visibility = if (isDrag) View.GONE else View.VISIBLE
            swBlock.visibility = if (isDrag) View.GONE else View.VISIBLE
            val durLabel = rDur.getChildAt(0) as? TextView
            durLabel?.text = if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)"
            if (resetDurIfUntouched) {
                val curDur = durEt.text.toString().trim().toIntOrNull()
                if (!isDrag && (curDur == null || curDur == initialDragDur || curDur == defs.dragDur)) {
                    durEt.setText(initialTapDur.toString())
                } else if (isDrag && (curDur == null || curDur == initialTapDur || curDur == defs.tapDur)) {
                    durEt.setText(initialDragDur.toString())
                }
            }
            refreshPointLabels()
        }
        applyModeUi(resetDurIfUntouched = false)

        tapModeBtn.setOnClickListener {
            if (isDrag) {
                isDrag = false
                applyModeUi(resetDurIfUntouched = true)
            }
        }
        dragModeBtn.setOnClickListener {
            if (!isDrag) {
                isDrag = true
                if (selB.isBlank()) selB = selA
                applyModeUi(resetDurIfUntouched = true)
            }
        }
        snapBtn.setOnClickListener {
            chooseSnapshot("选择要检测的快照", allowNone = false) { id ->
                selSnap = id
                refreshSnapLabel()
                val s = flow.snapshots.firstOrNull { it.id == id }
                val belongA = PointRefs.parseRel(selA)?.first == id
                if (!belongA && s != null && s.rels.isNotEmpty()) {
                    selA = PointRefs.rel(s.id, s.rels[0].id)
                    if (selB.isBlank() || PointRefs.parseRel(selB)?.first != id) {
                        selB = PointRefs.rel(s.id, (s.rels.getOrNull(1) ?: s.rels[0]).id)
                    }
                    refreshPointLabels()
                }
            }
        }
        btnA.setOnClickListener {
            val title = if (isDrag) "选择拖动起点（优先当前快照瞄准点）" else "选择命中后点击的点（优先当前快照瞄准点）"
            choosePointForSnap(title, selSnap, card) { ref ->
                selA = ref
                refreshPointLabels()
            }
        }
        btnB.setOnClickListener {
            choosePointForSnap("选择拖动终点（优先当前快照瞄准点）", selSnap, card) { ref ->
                selB = ref
                refreshPointLabels()
            }
        }

        formDialog("$titlePrefix 设置", COL_BRANCH, box, {
            val dur = durEt.text.toString().trim().toIntOrNull()
            val jit = jitEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
            val thRaw = thrEt.text.toString().trim()
            val th = if (thRaw.isEmpty()) 0f else thRaw.toFloatOrNull()
            val allowed = CardRules.availableDetectedSnapIds(flow, card, overrideSnapId = selSnap)
            when {
                selSnap.isBlank() || flow.snapshots.none { it.id == selSnap } -> { toast("请先选择要识别的快照"); false }
                selA.isBlank() -> { toast(if (isDrag) "请选择起点" else "请选择点击点"); false }
                isDrag && selB.isBlank() -> { toast("请选择终点"); false }
                !PointRefs.isAllowedInScope(selA, allowed) || (isDrag && !PointRefs.isAllowedInScope(selB, allowed)) -> {
                    toast("所选瞄准点不属于当前快照或前文已检测的快照"); false
                }
                dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); false }
                !isDrag && (jit == null || jit < 0) -> { toast("抖动请输入 ≥0 的整数 px"); false }
                th == null || (th != 0f && (th < 0.5f || th > 1f)) -> { toast("阈值覆盖要在 0.50~1.00 之间（或 0 用默认）"); false }
                else -> true
            }
        }) {
            val changedType = card.type != selType
            card.type = selType
            if (changedType) applySwitchedBranchAttachState(card)
            card.snapId = selSnap
            card.dragMode = isDrag
            card.ptA = selA
            card.ptB = if (isDrag) selB else ""
            card.dur = (durEt.text.toString().trim().toIntOrNull() ?: if (isDrag) 300 else 40).coerceAtLeast(1)
            card.jitter = if (isDrag) 0 else (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.blocking = if (isDrag) true else swBlock.isChecked
            card.thresholdOverride = (thrEt.text.toString().trim().toFloatOrNull() ?: 0f)
            save(); rebuild()
        }
    }

    internal fun applySwitchedBranchAttachState(card: Card) {
        val ref = blockRefs[card] ?: return
        val list = ref.list
        val idx = list.indexOfFirst { it === card }
        if (idx < 0) return
        if (CardRules.isBranchTail(card.type)) {
            val prev = list.getOrNull(idx - 1)
            val canAttach = prev != null && !prev.detached && CardRules.isBranchHead(prev.type)
            card.detached = !canAttach
            if (!canAttach) toast("已切换为 ${blockTheme(card.type).tag}（上方无分支头，已暂设为游离态，可拖入分支链合并）")
        } else {
            card.detached = false
        }
    }

    private fun editElseClick(card: Card) {
        val allowed = CardRules.availableDetectedSnapIds(flow, card)
        val box = formBox()
        var isDrag = card.dragMode
        var selA = card.ptA
        var selB = card.ptB
        val defs = AppPrefs.getDefaults(this)
        var selType = "elseClick"

        // 顶部切换：else click ↔ click（独立）
        val typeTray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colPanel, 10f, colBorder, 1f)
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        val typeA = text("else click（接分支）", 12.5f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        val typeB = text("click（独立）", 12.5f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        fun refreshTypeTray() {
            val isElse = selType == "elseClick"
            typeA.setTextColor(if (isElse) Color.WHITE else colSub)
            typeA.background = if (isElse) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            typeB.setTextColor(if (!isElse) Color.WHITE else colSub)
            typeB.background = if (!isElse) rounded(COL_TAP, 8f) else rounded(Color.TRANSPARENT, 8f)
        }
        typeA.setOnClickListener { selType = "elseClick"; refreshTypeTray() }
        typeB.setOnClickListener { selType = "tap"; refreshTypeTray() }
        typeTray.addView(typeA, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        typeTray.addView(typeB, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
        box.addView(typeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
        refreshTypeTray()

        val modeTray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colPanel, 10f, colBorder, 1f)
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        val tapModeBtn = text("单击", 13f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(8f), 0, dp(8f))
        }
        val dragModeBtn = text("拖动", 13f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(8f), 0, dp(8f))
        }
        modeTray.addView(tapModeBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        modeTray.addView(dragModeBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
        box.addView(modeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4f) })

        val btnA = selectRow("") { }
        val btnB = selectRow("") { }
        fun refreshPointLabels() {
            val prefixA = if (isDrag) "起点：" else "点击点："
            btnA.text = prefixA + PointRefs.displayName(flow, selA) + "  ›"
            btnB.text = "终点：" + PointRefs.displayName(flow, selB) + "  ›"
        }
        refreshPointLabels()
        box.addView(btnA, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
        box.addView(btnB, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8f) })

        val initialTapDur = if (!card.dragMode) card.dur else defs.tapDur
        val initialDragDur = if (card.dragMode) card.dur else defs.dragDur
        val (rDur, durEt) = fieldRow(
            if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)",
            if (isDrag) initialDragDur.toString() else initialTapDur.toString()
        )
        val (rJit, jitEt) = fieldRow("随机抖动 px (0=不抖)", card.jitter.toString())
        box.addView(pairRow(rDur, rJit))
        val swBlock = switchCard("阻塞（关=与相邻点击同时发出）", card.blocking)
        box.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

        fun applyModeUi(resetDurIfUntouched: Boolean) {
            tapModeBtn.setTextColor(if (!isDrag) Color.WHITE else colSub)
            tapModeBtn.background = if (!isDrag) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            dragModeBtn.setTextColor(if (isDrag) Color.WHITE else colSub)
            dragModeBtn.background = if (isDrag) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            btnB.visibility = if (isDrag) View.VISIBLE else View.GONE
            rJit.visibility = if (isDrag) View.GONE else View.VISIBLE
            swBlock.visibility = if (isDrag) View.GONE else View.VISIBLE
            val durLabel = rDur.getChildAt(0) as? TextView
            durLabel?.text = if (isDrag) "滑动时长 ms (≥1)" else "按住时长 ms (≥1)"
            if (resetDurIfUntouched) {
                val curDur = durEt.text.toString().trim().toIntOrNull()
                if (!isDrag && (curDur == null || curDur == initialDragDur || curDur == defs.dragDur)) {
                    durEt.setText(initialTapDur.toString())
                } else if (isDrag && (curDur == null || curDur == initialTapDur || curDur == defs.tapDur)) {
                    durEt.setText(initialDragDur.toString())
                }
            }
            refreshPointLabels()
        }
        applyModeUi(resetDurIfUntouched = false)

        tapModeBtn.setOnClickListener {
            if (isDrag) {
                isDrag = false
                applyModeUi(resetDurIfUntouched = true)
            }
        }
        dragModeBtn.setOnClickListener {
            if (!isDrag) {
                isDrag = true
                if (selB.isBlank()) selB = selA
                applyModeUi(resetDurIfUntouched = true)
            }
        }
        btnA.setOnClickListener {
            choosePoint(if (isDrag) "选择拖动起点" else "选择点击坐标点", card) { ref ->
                selA = ref
                refreshPointLabels()
            }
        }
        btnB.setOnClickListener {
            choosePoint("选择拖动终点", card) { ref ->
                selB = ref
                refreshPointLabels()
            }
        }

        formDialog("else click 设置", COL_BRANCH, box, {
            val dur = durEt.text.toString().trim().toIntOrNull()
            val jit = jitEt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
            when {
                selA.isBlank() -> { toast(if (isDrag) "请选择起点" else "请选择点击点"); false }
                isDrag && selB.isBlank() -> { toast("请选择终点"); false }
                !PointRefs.isAllowedInScope(selA, allowed) || (isDrag && !PointRefs.isAllowedInScope(selB, allowed)) -> {
                    toast("该瞄准点所属快照尚未在当前分支/循环前文检测到，请重新选择"); false
                }
                dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); false }
                !isDrag && (jit == null || jit < 0) -> { toast("抖动请输入 ≥0 的整数 px"); false }
                else -> true
            }
        }) {
            card.dragMode = isDrag
            card.ptA = selA
            card.ptB = if (isDrag) selB else ""
            card.dur = (durEt.text.toString().trim().toIntOrNull() ?: if (isDrag) 300 else 40).coerceAtLeast(1)
            card.jitter = if (isDrag) 0 else (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.blocking = if (isDrag) true else swBlock.isChecked
            if (selType == "tap") {
                if (isDrag) {
                    card.type = "drag"
                    val pts = listOf(selA, selB).filter { it.isNotBlank() }
                    card.ptPath = ArrayList(pts)
                    card.segDurs = if (pts.size >= 2) mutableListOf(card.dur) else mutableListOf()
                    card.syncDragSummary()
                } else {
                    card.type = "tap"
                }
                card.detached = false
            } else {
                card.type = "elseClick"
            }
            save(); rebuild()
        }
    }

    internal fun selectRow(label: String, onTap: () -> Unit): TextView {
        val ripple = if (isDarkTheme) 0x2660A5FA else 0x221D4ED8
        return text(label, 13.5f, colPrimaryInk, true).apply {
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
            background = roundedRipple(colPrimarySoft, 10f, ripple, colPrimaryBorder, 1.2f)
            setOnClickListener { onTap() }
        }
    }

    internal fun switchCard(label: String, checked: Boolean, onChange: ((Boolean) -> Unit)? = null): Switch =
        Switch(this).apply {
            text = label
            textSize = 13f
            setTextColor(colText)
            isChecked = checked
            setPadding(dp(12f), dp(10f), dp(10f), dp(10f))
            background = rounded(colSurfaceMuted, 10f, colBorder, 1f)
            if (onChange != null) setOnCheckedChangeListener { _, b -> onChange(b) }
        }

    private fun editTap(card: Card) {
        val allowed = CardRules.availableDetectedSnapIds(flow, card)
        val box = formBox()
        var selType = "tap"
        val typeTray = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colPanel, 10f, colBorder, 1f)
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        val typeA = text("click（独立）", 12.5f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        val typeB = text("else click（接分支）", 12.5f, colSub, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        fun refreshTypeTray() {
            val isTap = selType == "tap"
            typeA.setTextColor(if (isTap) Color.WHITE else colSub)
            typeA.background = if (isTap) rounded(COL_TAP, 8f) else rounded(Color.TRANSPARENT, 8f)
            typeB.setTextColor(if (!isTap) Color.WHITE else colSub)
            typeB.background = if (!isTap) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
        }
        typeA.setOnClickListener { selType = "tap"; refreshTypeTray() }
        typeB.setOnClickListener { selType = "elseClick"; refreshTypeTray() }
        typeTray.addView(typeA, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        typeTray.addView(typeB, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
        box.addView(typeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
        refreshTypeTray()
        var sel = card.ptA
        val ptBtn = selectRow("坐标点：" + PointRefs.displayName(flow, sel) + "  ›") { }
        ptBtn.setOnClickListener {
            choosePoint("选择点击的坐标点", card) { ref ->
                sel = ref
                ptBtn.text = "坐标点：" + PointRefs.displayName(flow, ref) + "  ›"
            }
        }
        box.addView(ptBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        val (r1, durEt) = fieldRow("按住时长 ms (≥1)", card.dur.toString())
        val (r2, jitEt) = fieldRow("随机抖动 px (0=不抖)", card.jitter.toString())
        box.addView(pairRow(r1, r2))
        val swBlock = switchCard("阻塞（关=与相邻点击同时发出）", card.blocking)
        box.addView(swBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) })
        formDialog("点击设置", COL_TAP, box, {
            val dur = durEt.text.toString().trim().toIntOrNull()
            val jitRaw = jitEt.text.toString().trim()
            val jit = if (jitRaw.isEmpty()) 0 else jitRaw.toIntOrNull()
            when {
                sel.isBlank() -> { toast("请选择坐标点"); false }
                !PointRefs.isAllowedInScope(sel, allowed) -> { toast("该瞄准点所属快照尚未在当前分支/循环前文检测到，请重新选择"); false }
                dur == null || dur < 1 -> { toast("持续时间至少 1 ms"); false }
                jit == null || jit < 0 -> { toast("抖动请输入 ≥0 的整数 px"); false }
                else -> true
            }
        }) {
            val dur = (durEt.text.toString().trim().toIntOrNull() ?: 40).coerceAtLeast(1)
            val jit = (jitEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            val changedType = card.type != selType
            card.type = selType
            card.dragMode = false
            card.ptA = sel; card.dur = dur; card.jitter = jit; card.blocking = swBlock.isChecked
            if (changedType) applySwitchedBranchAttachState(card)
            save(); rebuild()
        }
    }

    private fun editDrag(card: Card) {
        val allowed = CardRules.availableDetectedSnapIds(flow, card)
        val box = formBox()
        var useRecPath = card.recPathId.isNotBlank()
        var selectedRecId = card.recPathId
        val defaultSegMs = AppPrefs.getDefaults(this).dragDur.coerceAtLeast(1)
        val waypoints = ArrayList(card.effectiveDragPoints())
        val segDurTexts = ArrayList(card.effectiveSegDurs(waypoints.size).map { it.toString() })

        // 顶部模式切换：坐标点 | 录轨 path
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
            background = rounded(colSurfaceMuted, 10f, colOutlineStroke, 1f)
        }
        val modePtsBtn = text("坐标点（逐段间隔）", 12.5f, colText, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        }
        val modeRecBtn = text("录轨 path", 12.5f, colText, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40f)
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        }
        tabBar.addView(modePtsBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tabBar.addView(modeRecBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(tabBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(8f)
        })

        val ptsPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val recPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(ptsPanel)
        box.addView(recPanel)

        val wpList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val summaryTv = text("", 12f, colSub, true).apply {
            setPadding(dp(4f), dp(8f), dp(4f), dp(2f))
        }

        fun updateSummary() {
            if (waypoints.size < 2) {
                summaryTv.text = "当前 ${waypoints.size} 个点（至少需要 2 个点）"
                return
            }
            val parsed = segDurTexts.map { it.trim().toIntOrNull() }
            if (parsed.any { it == null || it < 1 }) {
                summaryTv.text = "共 ${waypoints.size} 点 · ${segDurTexts.size} 段（请填写有效正整数 ms）"
            } else {
                val total = parsed.sumOf { it ?: 0 }
                summaryTv.text = "共 ${waypoints.size} 点 · ${segDurTexts.size} 段 · 总耗时 ${fmtMs(total)}"
            }
        }

        fun syncSegCount() {
            val need = (waypoints.size - 1).coerceAtLeast(0)
            while (segDurTexts.size < need) segDurTexts.add(defaultSegMs.toString())
            while (segDurTexts.size > need) segDurTexts.removeAt(segDurTexts.lastIndex)
        }

        fun miniOpBtn(label: String, enabled: Boolean, danger: Boolean = false, onTap: () -> Unit): TextView {
            val fg = when {
                !enabled -> colMuted
                danger -> COL_BREAK
                else -> colText
            }
            val bg = if (isDarkTheme) colSurfaceMuted else colSurface
            val stroke = if (danger && enabled) COL_BREAK else colOutlineStroke
            val ripple = if (isDarkTheme) 0x26FFFFFF else 0x1A0F172A
            return text(label, 12.5f, fg, true).apply {
                gravity = Gravity.CENTER
                minWidth = dp(40f)
                minHeight = dp(40f)
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = roundedRipple(bg, 9f, ripple, stroke, 1f)
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.35f
                setOnClickListener { onTap() }
            }
        }

        fun refreshWaypoints() {
            syncSegCount()
            wpList.removeAllViews()
            if (waypoints.isEmpty()) {
                wpList.addView(text("还没有坐标点，点击下方「＋ 添加轨迹点」至少添加 2 个点", 12.5f, colMuted).apply {
                    setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
                })
                updateSummary()
                return
            }
            waypoints.forEachIndexed { idx, ref ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val pickBtn = selectRow("${idx + 1}. ${PointRefs.displayName(flow, ref)}  ›") {
                    choosePoint("替换第 ${idx + 1} 个点", card) { newRef ->
                        waypoints[idx] = newRef
                        refreshWaypoints()
                    }
                }
                row.addView(pickBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(miniOpBtn("↑", idx > 0) {
                    if (idx > 0) {
                        val tmp = waypoints[idx - 1]
                        waypoints[idx - 1] = waypoints[idx]
                        waypoints[idx] = tmp
                        refreshWaypoints()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6f) })
                row.addView(miniOpBtn("↓", idx < waypoints.lastIndex) {
                    if (idx < waypoints.lastIndex) {
                        val tmp = waypoints[idx + 1]
                        waypoints[idx + 1] = waypoints[idx]
                        waypoints[idx] = tmp
                        refreshWaypoints()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(4f) })
                row.addView(miniOpBtn("✕", true, danger = true) {
                    waypoints.removeAt(idx)
                    if (segDurTexts.isNotEmpty()) {
                        val rmIdx = idx.coerceAtMost(segDurTexts.lastIndex)
                        segDurTexts.removeAt(rmIdx)
                    }
                    refreshWaypoints()
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(4f) })
                wpList.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(2f) else topMargin = dp(4f)
                })

                // 点与点之间：独立可调时间间隔 ms
                if (idx < waypoints.lastIndex) {
                    val segRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(12f), dp(4f), dp(4f), dp(4f))
                    }
                    val bar = View(this).apply {
                        setBackgroundColor(COL_DRAG)
                    }
                    segRow.addView(bar, LinearLayout.LayoutParams(dp(2.5f), dp(26f)).apply {
                        marginEnd = dp(10f)
                    })
                    segRow.addView(text("↓  第 ${idx + 1}→${idx + 2} 段间隔", 11.5f, colSub, true),
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    val segEt = EditText(this).apply {
                        setText(segDurTexts.getOrElse(idx) { defaultSegMs.toString() })
                        inputType = InputType.TYPE_CLASS_NUMBER
                        textSize = 13f
                        setTextColor(colText)
                        setHintTextColor(colMuted)
                        gravity = Gravity.CENTER
                        setSingleLine(true)
                        minWidth = dp(74f)
                        setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                        background = rounded(colSurfaceMuted, 8f, colBorder, 1f)
                        addTextChangedListener(object : android.text.TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                            override fun afterTextChanged(s: android.text.Editable?) {
                                if (idx < segDurTexts.size) segDurTexts[idx] = s?.toString() ?: ""
                                updateSummary()
                            }
                        })
                    }
                    segRow.addView(segEt, LinearLayout.LayoutParams(dp(82f), WRAP_CONTENT))
                    segRow.addView(text("ms", 11.5f, colMuted, true).apply {
                        setPadding(dp(6f), 0, 0, 0)
                    })
                    wpList.addView(segRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            }
            updateSummary()
        }

        ptsPanel.addView(wpList)
        val addRipple = if (isDarkTheme) 0x2610B981 else 0x1F059669
        val addBg = if (isDarkTheme) 0xFF064E3B.toInt() else 0xFFECFDF5.toInt()
        val addStroke = if (isDarkTheme) 0xFF059669.toInt() else 0xFF6EE7B7.toInt()
        val addFg = if (isDarkTheme) 0xFF6EE7B7.toInt() else 0xFF047857.toInt()
        val addBtn = text("＋ 添加轨迹点", 13.5f, addFg, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(44f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedRipple(addBg, 10f, addRipple, addStroke, 1.2f)
            setOnClickListener {
                choosePoint("选择要追加的拖动点", card) { newRef ->
                    waypoints.add(newRef)
                    refreshWaypoints()
                }
            }
        }
        ptsPanel.addView(addBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(10f)
        })
        ptsPanel.addView(summaryTv)
        refreshWaypoints()

        fun refreshRecList() {
            recPanel.removeAllViews()
            if (flow.recordedPaths.isEmpty()) {
                recPanel.addView(text(
                    "暂无录制轨迹\n请切到悬浮编辑层，点击工具条「录轨」并在屏幕上按住滑动即可录制（支持停顿与真实变速）。",
                    12.5f,
                    colMuted
                ).apply {
                    setPadding(dp(12f), dp(16f), dp(12f), dp(16f))
                    background = rounded(colSurfaceMuted, 10f, colOutlineStroke, 1f)
                })
                return
            }
            for (rp in flow.recordedPaths) {
                val selected = selectedRecId == rp.id
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    background = roundedRipple(
                        if (selected) addBg else colSurfaceMuted,
                        10f,
                        addRipple,
                        if (selected) COL_DRAG else colOutlineStroke,
                        if (selected) 1.5f else 1f
                    )
                    setOnClickListener {
                        selectedRecId = rp.id
                        refreshRecList()
                    }
                }
                row.addView(text(if (selected) "●" else "○", 14f, if (selected) COL_DRAG else colMuted, true).apply {
                    setPadding(0, 0, dp(10f), 0)
                })
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(text(rp.name.ifBlank { rp.id }, 13.5f, colText, true))
                col.addView(text("${rp.samples.size} 点 · 总耗时 ${fmtMs(rp.totalDurationMs())}", 11.5f, colSub).apply {
                    setPadding(0, dp(2f), 0, 0)
                })
                row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                recPanel.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                })
            }
        }
        refreshRecList()

        fun applyModeUi() {
            val activeBg = COL_DRAG
            modePtsBtn.background = if (!useRecPath) rounded(activeBg, 8f) else null
            modePtsBtn.setTextColor(if (!useRecPath) Color.WHITE else colSub)
            modeRecBtn.background = if (useRecPath) rounded(activeBg, 8f) else null
            modeRecBtn.setTextColor(if (useRecPath) Color.WHITE else colSub)
            ptsPanel.visibility = if (!useRecPath) View.VISIBLE else View.GONE
            recPanel.visibility = if (useRecPath) View.VISIBLE else View.GONE
        }
        modePtsBtn.setOnClickListener { useRecPath = false; applyModeUi() }
        modeRecBtn.setOnClickListener { useRecPath = true; refreshRecList(); applyModeUi() }
        applyModeUi()

        formDialog("拖动设置", COL_DRAG, box, {
            if (useRecPath) {
                when {
                    selectedRecId.isBlank() -> { toast("请选择一条录制轨迹"); false }
                    flow.recordedPaths.none { it.id == selectedRecId } -> { toast("所选轨迹不存在，请重新选择"); false }
                    else -> true
                }
            } else {
                val parsed = segDurTexts.map { it.trim().toIntOrNull() }
                when {
                    waypoints.size < 2 -> { toast("拖动至少需要 2 个坐标点"); false }
                    waypoints.any { !PointRefs.isAllowedInScope(it, allowed) } -> { toast("存在前文未检测到的瞄准点，请替换为当前可用点"); false }
                    parsed.size != waypoints.size - 1 || parsed.any { it == null || it < 1 } -> {
                        toast("每段间隔时间必须为 ≥1 的整数 ms"); false
                    }
                    else -> true
                }
            }
        }) {
            card.type = "drag"
            if (useRecPath) {
                val rp = flow.recordedPaths.first { it.id == selectedRecId }
                card.recPathId = rp.id
                card.dur = rp.totalDurationMs().coerceAtLeast(1)
            } else {
                val parsed = segDurTexts.map { (it.trim().toIntOrNull() ?: defaultSegMs).coerceAtLeast(1) }
                card.recPathId = ""
                card.ptPath = ArrayList(waypoints)
                card.segDurs = ArrayList(parsed)
                card.syncDragSummary()
            }
            save(); rebuild()
        }
    }

    private fun editBranch(card: Card) {
        val box = formBox()
        var selType = if (card.type == "elif") "elif" else "if"
        if (card.type == "if" || card.type == "elif") {
            val typeTray = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(colPanel, 10f, colBorder, 1f)
                setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            }
            val typeA = text("if（独立）", 13f, colSub, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(38f)
                setPadding(0, dp(6f), 0, dp(6f))
            }
            val typeB = text("elif（接分支）", 13f, colSub, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(38f)
                setPadding(0, dp(6f), 0, dp(6f))
            }
            fun refreshTypeTray() {
                val isIf = selType == "if"
                typeA.setTextColor(if (isIf) Color.WHITE else colSub)
                typeA.background = if (isIf) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
                typeB.setTextColor(if (!isIf) Color.WHITE else colSub)
                typeB.background = if (!isIf) rounded(COL_BRANCH, 8f) else rounded(Color.TRANSPARENT, 8f)
            }
            typeA.setOnClickListener { selType = "if"; refreshTypeTray() }
            typeB.setOnClickListener { selType = "elif"; refreshTypeTray() }
            typeTray.addView(typeA, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            typeTray.addView(typeB, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
            box.addView(typeTray, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6f) })
            refreshTypeTray()
        }
        val cond = CondEditState.from(card)
        val validateCond = buildConditionSection(box, COL_BRANCH, cond, allowNoneSnap = true)
        formDialog("${card.type} 条件", COL_BRANCH, box, {
            validateCond()
        }) {
            val changedType = card.type != selType
            card.type = selType
            cond.applyTo(card)
            if (changedType) applySwitchedBranchAttachState(card)
            save(); rebuild()
        }
    }

    private fun editWhile(card: Card) {
        val box = formBox()
        val cond = CondEditState.from(card)
        val validateCond = buildConditionSection(box, COL_WHILE, cond, allowNoneSnap = true)
        val (r1, roundsEt) = fieldRow("次数上限 (0=不限)", card.maxRounds.toString())
        val (r2, timeEt) = fieldRow("时间上限 ms (0=不限)", card.maxTimeMs.toString())
        val (r3, ivEt) = fieldRow("每轮间隔 ms (0=不等)", card.intervalMs.toString())
        box.addView(pairRow(r1, r2))
        box.addView(r3)
        formDialog("while 设置", COL_WHILE, box, {
            if (!validateCond()) return@formDialog false
            val roundsRaw = roundsEt.text.toString().trim()
            val timeRaw = timeEt.text.toString().trim()
            val ivRaw = ivEt.text.toString().trim()
            val rounds = if (roundsRaw.isEmpty()) 0 else roundsRaw.toIntOrNull()
            val time = if (timeRaw.isEmpty()) 0 else timeRaw.toIntOrNull()
            val iv = if (ivRaw.isEmpty()) 0 else ivRaw.toIntOrNull()
            if (rounds == null || time == null || iv == null || rounds < 0 || time < 0 || iv < 0) {
                toast("次数/时间/间隔请输入 ≥0 的整数"); false
            } else true
        }) {
            cond.applyTo(card)
            card.maxRounds = (roundsEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.maxTimeMs = (timeEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            card.intervalMs = (ivEt.text.toString().trim().toIntOrNull() ?: 0).coerceAtLeast(0)
            save(); rebuild()
        }
    }

    internal fun f2(v: Float) = String.format(Locale.US, "%.2f", v)
}
