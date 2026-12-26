package com.clickflow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.StateSet
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * Scratch 3.0 风格积木几何绘制工具：
 *  - 标准积木（点击/拖动/延时/等待/break/continue）带顶部凹槽与底部凸榫，相邻积木无缝咬合
 *  - 结束积木（break/continue）保留顶部凹槽、取消底部凸榫（帽底造型）
 *  - C 型容器积木（while/if/elif/else）为一整块连续多边形（顶栏 + 左脊柱 + 开放式卡槽 + 底颚）
 *  - 合并分支链（支持 if/elif/else 与 clickIf/elseClickIf/elseClick 任意混排）：
 *    左侧脊柱贯通无分割线，右侧维持卡口与分界凹槽
 *  - 全系列内置 hover / active（按压）/ selected（编辑选中）/ dropHighlight 视觉反馈
 */
object ScratchGeom {
    const val CORNER_DP = 6f
    const val NOTCH_X_DP = 14f
    const val NOTCH_TOP_W_DP = 20f
    const val NOTCH_BOT_W_DP = 13f
    const val NOTCH_DEPTH_DP = 4.5f
    const val SPINE_W_DP = 14f
    const val JAW_H_DP = 13f
    const val ACTIVE_GLOW_COLOR = 0xFF38BDF8.toInt()

    /** 在水平边上向右画出「向下凸」的梯形榫头或凹槽（dir = +1 向下，-1 向上） */
    fun addNotchRight(p: Path, x: Float, y: Float, topW: Float, botW: Float, depth: Float, dir: Float) {
        val slope = (topW - botW) / 2f
        p.lineTo(x, y)
        p.lineTo(x + slope, y + depth * dir)
        p.lineTo(x + slope + botW, y + depth * dir)
        p.lineTo(x + topW, y)
    }

    /** 在水平边上向左画出「向下/向上」的梯形榫头或凹槽（dir = +1 向下，-1 向上） */
    fun addNotchLeft(p: Path, x: Float, y: Float, topW: Float, botW: Float, depth: Float, dir: Float) {
        val slope = (topW - botW) / 2f
        p.lineTo(x + topW, y)
        p.lineTo(x + slope + botW, y + depth * dir)
        p.lineTo(x + slope, y + depth * dir)
        p.lineTo(x, y)
    }

    fun blendWithWhite(color: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val a = Color.alpha(color)
        val r = (Color.red(color) + (255 - Color.red(color)) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * t).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * t).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }
}

/** 交互状态反馈接口：用于编辑选中高亮、拖拽落点高亮、hover/active 刷新 */
interface ScratchInteractiveBlock {
    fun setSelectedHighlight(selected: Boolean)
    fun setDropHighlight(active: Boolean)
}

/** 精致圆角矢量操作按钮（替代生硬黑圆文字 "✕"），用于积木关闭/拆出及弹窗关闭 */
class ScratchActionIconView(
    context: Context,
    private val dp: Float,
    private val kind: Kind,
    private val iconColor: Int,
    private val bgNormal: Int,
    private val bgHover: Int,
    private val bgPressed: Int,
    private val strokeNormal: Int,
    private val strokeActive: Int
) : View(context) {

    enum class Kind { CLOSE, DETACH, JOIN }

    private var hovered = false
    private var pressedState = false
    private val rect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * dp
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.9f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = iconColor
    }
    private val arrowPath = Path()

    init {
        isClickable = true
        isFocusable = true
        setOnHoverListener { _, ev ->
            val next = ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE
            if (hovered != next) {
                hovered = next
                invalidate()
            }
            false
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        val p = drawableState.contains(android.R.attr.state_pressed)
        if (pressedState != p) {
            pressedState = p
            animate().scaleX(if (p) 0.90f else 1f).scaleY(if (p) 0.90f else 1f).setDuration(75L).start()
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sz = (28f * dp).toInt()
        setMeasuredDimension(resolveSize(sz, widthMeasureSpec), resolveSize(sz, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val pad = strokePaint.strokeWidth / 2f + 0.5f * dp
        rect.set(pad, pad, width - pad, height - pad)
        val rad = 8.5f * dp
        bgPaint.color = when {
            pressedState -> bgPressed
            hovered -> bgHover
            else -> bgNormal
        }
        strokePaint.color = if (pressedState || hovered) strokeActive else strokeNormal
        canvas.drawRoundRect(rect, rad, rad, bgPaint)
        canvas.drawRoundRect(rect, rad, rad, strokePaint)

        val cx = width / 2f
        val cy = height / 2f
        when (kind) {
            Kind.CLOSE -> {
                val r = 4.6f * dp
                canvas.drawLine(cx - r, cy - r, cx + r, cy + r, iconPaint)
                canvas.drawLine(cx + r, cy - r, cx - r, cy + r, iconPaint)
            }
            Kind.DETACH -> {
                // 简洁「右上弹出/拆出」折角箭头图标
                val s = 4.8f * dp
                arrowPath.reset()
                // 左下托框 L
                arrowPath.moveTo(cx - s * 0.1f, cy - s * 0.85f)
                arrowPath.lineTo(cx - s * 0.9f, cy - s * 0.85f)
                arrowPath.lineTo(cx - s * 0.9f, cy + s * 0.9f)
                arrowPath.lineTo(cx + s * 0.85f, cy + s * 0.9f)
                arrowPath.lineTo(cx + s * 0.85f, cy + s * 0.1f)
                canvas.drawPath(arrowPath, iconPaint)
                // 右上箭头
                canvas.drawLine(cx - s * 0.15f, cy + s * 0.15f, cx + s * 0.9f, cy - s * 0.9f, iconPaint)
                arrowPath.reset()
                arrowPath.moveTo(cx + s * 0.15f, cy - s * 0.9f)
                arrowPath.lineTo(cx + s * 0.9f, cy - s * 0.9f)
                arrowPath.lineTo(cx + s * 0.9f, cy - s * 0.15f)
                canvas.drawPath(arrowPath, iconPaint)
            }
            Kind.JOIN -> {
                // 简洁「向上拼接/并入分支」图标：顶部横条 + 向上并入箭头
                val s = 4.8f * dp
                canvas.drawLine(cx - s * 0.85f, cy - s * 0.8f, cx + s * 0.85f, cy - s * 0.8f, iconPaint)
                canvas.drawLine(cx, cy + s * 0.9f, cx, cy - s * 0.2f, iconPaint)
                arrowPath.reset()
                arrowPath.moveTo(cx - s * 0.6f, cy + s * 0.25f)
                arrowPath.lineTo(cx, cy - s * 0.35f)
                arrowPath.lineTo(cx + s * 0.6f, cy + s * 0.25f)
                canvas.drawPath(arrowPath, iconPaint)
            }
        }
    }
}

/** 单行/帽子型 Scratch 积木背景（支持 hover/active/selected/detached 虚线样式） */
class ScratchStackDrawable(
    private val dp: Float,
    private val fillColor: Int,
    private val strokeColor: Int,
    private val hasTopNotch: Boolean = true,
    private val hasBottomTab: Boolean = true,
    private val highlightColor: Int = 0x36FFFFFF,
    private val isDetached: Boolean = false
) : Drawable() {

    private var pressed = false
    private var hovered = false
    private var selected = false
    private var dropHighlight = false

    private val path = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * dp
        strokeJoin = Paint.Join.ROUND
        color = strokeColor
        if (isDetached) {
            pathEffect = DashPathEffect(floatArrayOf(5f * dp, 3.5f * dp), 0f)
        }
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        color = highlightColor
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    fun setSelectedHighlight(active: Boolean) {
        if (selected != active) {
            selected = active
            invalidateSelf()
        }
    }

    fun setDropHighlight(active: Boolean) {
        if (dropHighlight != active) {
            dropHighlight = active
            invalidateSelf()
        }
    }

    fun setHoverState(active: Boolean) {
        if (hovered != active) {
            hovered = active
            invalidateSelf()
        }
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val nextPressed = StateSet.stateSetMatches(intArrayOf(android.R.attr.state_pressed), state)
        val nextHovered = StateSet.stateSetMatches(intArrayOf(android.R.attr.state_hovered), state)
        val changed = (nextPressed != pressed) || (nextHovered != hovered)
        pressed = nextPressed
        hovered = nextHovered
        if (changed) invalidateSelf()
        return changed
    }

    private fun buildPath(l: Float, t: Float, r: Float, b: Float) {
        val rad = ScratchGeom.CORNER_DP * dp
        val nx = l + ScratchGeom.NOTCH_X_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val nbw = ScratchGeom.NOTCH_BOT_W_DP * dp
        val nd = ScratchGeom.NOTCH_DEPTH_DP * dp
        val bodyBottom = if (hasBottomTab) b - nd else b

        path.reset()
        path.moveTo(l + rad, t)
        if (hasTopNotch && r - l > nx - l + ntw + rad) {
            ScratchGeom.addNotchRight(path, nx, t, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, t)
        path.quadTo(r, t, r, t + rad)
        path.lineTo(r, bodyBottom - rad)
        path.quadTo(r, bodyBottom, r - rad, bodyBottom)
        if (hasBottomTab && r - l > nx - l + ntw + rad) {
            ScratchGeom.addNotchLeft(path, nx, bodyBottom, ntw, nbw, nd, +1f)
        }
        path.lineTo(l + rad, bodyBottom)
        path.quadTo(l, bodyBottom, l, bodyBottom - rad)
        path.lineTo(l, t + rad)
        path.quadTo(l, t, l + rad, t)
        path.close()
    }

    override fun draw(canvas: Canvas) {
        val inset = if (selected || dropHighlight) 1.5f * dp else strokePaint.strokeWidth / 2f
        val l = bounds.left + inset
        val t = bounds.top + inset
        val r = bounds.right - inset
        val b = bounds.bottom - inset
        if (r <= l + 4f || b <= t + 4f) return
        buildPath(l, t, r, b)

        fillPaint.color = when {
            pressed -> ScratchGeom.blendWithWhite(fillColor, 0.20f)
            selected || dropHighlight -> ScratchGeom.blendWithWhite(fillColor, 0.12f)
            hovered -> ScratchGeom.blendWithWhite(fillColor, 0.10f)
            else -> fillColor
        }
        canvas.drawPath(path, fillPaint)

        // 顶部细高光，模拟 Scratch 积木立体倒角
        val rad = ScratchGeom.CORNER_DP * dp
        val nx = l + ScratchGeom.NOTCH_X_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val yHi = t + 1.15f * dp
        hiPaint.alpha = if (pressed || hovered || selected) 0x70 else 0x36
        if (hasTopNotch && r - l > nx - l + ntw + rad) {
            canvas.drawLine(l + rad, yHi, nx, yHi, hiPaint)
            canvas.drawLine(nx + ntw, yHi, r - rad, yHi, hiPaint)
        } else {
            canvas.drawLine(l + rad, yHi, r - rad, yHi, hiPaint)
        }

        strokePaint.color = if (pressed || hovered) ScratchGeom.blendWithWhite(strokeColor, 0.35f) else strokeColor
        canvas.drawPath(path, strokePaint)

        if (selected || dropHighlight || pressed || hovered) {
            glowPaint.color = when {
                selected || dropHighlight -> ScratchGeom.ACTIVE_GLOW_COLOR
                pressed -> 0xE6FFFFFF.toInt()
                else -> 0x99FFFFFF.toInt()
            }
            glowPaint.strokeWidth = when {
                selected || dropHighlight -> 2.3f * dp
                pressed -> 1.9f * dp
                else -> 1.4f * dp
            }
            canvas.drawPath(path, glowPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        hiPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 连续一体式 Scratch C 型容器积木布局：
 * 直接根据子视图测量出的 headerHeight 与总高度绘制 C 形外框，
 * 内置 hover / active / selected / dropHighlight / detached 视觉反馈。
 */
class ScratchCBlockLayout(
    context: Context,
    private val dp: Float,
    private val fillColor: Int,
    private val strokeColor: Int,
    private val hasTopNotch: Boolean = true,
    private val hasBottomTab: Boolean = true,
    private val isMiddleBranch: Boolean = false,
    private val isDetached: Boolean = false
) : LinearLayout(context), ScratchInteractiveBlock {

    private var pressedState = false
    private var hoveredState = false
    private var selectedState = false
    private var dropHighlightState = false

    private val path = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * dp
        strokeJoin = Paint.Join.ROUND
        color = strokeColor
        if (isDetached) {
            pathEffect = DashPathEffect(floatArrayOf(5f * dp, 3.5f * dp), 0f)
        }
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        color = 0x36FFFFFF
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    override fun setSelectedHighlight(selected: Boolean) {
        if (selectedState != selected) {
            selectedState = selected
            invalidate()
        }
    }

    override fun setDropHighlight(active: Boolean) {
        if (dropHighlightState != active) {
            dropHighlightState = active
            invalidate()
        }
    }

    fun setHoverState(active: Boolean) {
        if (hoveredState != active) {
            hoveredState = active
            invalidate()
        }
    }

    fun setPressState(active: Boolean) {
        if (pressedState != active) {
            pressedState = active
            invalidate()
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        val p = drawableState.contains(android.R.attr.state_pressed)
        val h = drawableState.contains(android.R.attr.state_hovered)
        if (p != pressedState || h != hoveredState) {
            pressedState = p
            hoveredState = h
            invalidate()
        }
    }

    private fun updatePath(): Boolean {
        if (childCount < 1) return false
        val inset = if (selectedState || dropHighlightState) 1.5f * dp else strokePaint.strokeWidth / 2f
        val l = inset
        val t = inset
        val r = width - inset
        val b = height - inset
        if (r <= l + 20f || b <= t + 20f) return false

        val rad = ScratchGeom.CORNER_DP * dp
        val innerRad = 4.5f * dp
        val spineW = ScratchGeom.SPINE_W_DP * dp
        val nd = ScratchGeom.NOTCH_DEPTH_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val nbw = ScratchGeom.NOTCH_BOT_W_DP * dp
        val outerNx = l + ScratchGeom.NOTCH_X_DP * dp
        val innerL = l + spineW
        val innerNx = innerL + ScratchGeom.NOTCH_X_DP * dp
        val jawH = ScratchGeom.JAW_H_DP * dp

        val headerView = getChildAt(0)
        val headerBottom = headerView.bottom.toFloat().coerceAtMost(b - jawH - nd)
        val jawTop = (b - (if (hasBottomTab) nd else 0f) - jawH).coerceAtLeast(headerBottom + innerRad * 2f)
        val bodyBottom = b - (if (hasBottomTab) nd else 0f)

        path.reset()
        val topLeftRad = if (isMiddleBranch) 3f * dp else rad
        path.moveTo(l + topLeftRad, t)
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchRight(path, outerNx, t, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, t)
        path.quadTo(r, t, r, t + rad)
        path.lineTo(r, headerBottom - rad)
        path.quadTo(r, headerBottom, r - rad, headerBottom)
        if (r - innerL > innerNx - innerL + ntw + innerRad) {
            ScratchGeom.addNotchLeft(path, innerNx, headerBottom, ntw, nbw, nd, +1f)
        }
        path.lineTo(innerL + innerRad, headerBottom)
        path.quadTo(innerL, headerBottom, innerL, headerBottom + innerRad)
        path.lineTo(innerL, jawTop - innerRad)
        path.quadTo(innerL, jawTop, innerL + innerRad, jawTop)
        if (r - innerL > innerNx - innerL + ntw + innerRad) {
            ScratchGeom.addNotchRight(path, innerNx, jawTop, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, jawTop)
        path.quadTo(r, jawTop, r, jawTop + rad)
        path.lineTo(r, bodyBottom - rad)
        path.quadTo(r, bodyBottom, r - rad, bodyBottom)
        if (hasBottomTab && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchLeft(path, outerNx, bodyBottom, ntw, nbw, nd, +1f)
        }
        path.lineTo(l + rad, bodyBottom)
        path.quadTo(l, bodyBottom, l, bodyBottom - rad)
        path.lineTo(l, t + topLeftRad)
        path.quadTo(l, t, l + topLeftRad, t)
        path.close()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!updatePath()) return
        val inset = if (selectedState || dropHighlightState) 1.5f * dp else strokePaint.strokeWidth / 2f
        val l = inset
        val t = inset
        val r = width - inset
        val rad = ScratchGeom.CORNER_DP * dp
        val topLeftRad = if (isMiddleBranch) 3f * dp else rad
        val outerNx = l + ScratchGeom.NOTCH_X_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp

        fillPaint.color = when {
            pressedState -> ScratchGeom.blendWithWhite(fillColor, 0.18f)
            selectedState || dropHighlightState -> ScratchGeom.blendWithWhite(fillColor, 0.10f)
            hoveredState -> ScratchGeom.blendWithWhite(fillColor, 0.08f)
            else -> fillColor
        }
        canvas.drawPath(path, fillPaint)

        val yHi = t + 1.15f * dp
        hiPaint.alpha = if (pressedState || hoveredState || selectedState) 0x70 else 0x36
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            canvas.drawLine(l + topLeftRad, yHi, outerNx, yHi, hiPaint)
            canvas.drawLine(outerNx + ntw, yHi, r - rad, yHi, hiPaint)
        } else {
            canvas.drawLine(l + topLeftRad, yHi, r - rad, yHi, hiPaint)
        }

        strokePaint.color = if (pressedState || hoveredState) ScratchGeom.blendWithWhite(strokeColor, 0.35f) else strokeColor
        canvas.drawPath(path, strokePaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if ((selectedState || dropHighlightState || pressedState || hoveredState) && updatePath()) {
            glowPaint.color = when {
                selectedState || dropHighlightState -> ScratchGeom.ACTIVE_GLOW_COLOR
                pressedState -> 0xE6FFFFFF.toInt()
                else -> 0x8CFFFFFF.toInt()
            }
            glowPaint.strokeWidth = when {
                selectedState || dropHighlightState -> 2.3f * dp
                pressedState -> 1.8f * dp
                else -> 1.3f * dp
            }
            canvas.drawPath(path, glowPaint)
        }
    }
}

/**
 * 统一合并式 Scratch 分支链布局：
 * 支持容器分支（if / elif / else）与快捷叶分支（clickIf / elseClickIf / elseClick）任意混排！
 *  - 左侧脊柱贯通一体，层间无左侧分割线（左端分割线消失）
 *  - 右侧维持各层独立卡口 / 分界线与凹槽（右端分割线维持）
 *  - 支持层间拖拽插入指示条（dropIndicatorY），方便把 else 系列拖进 if-elif-elif 中间重组
 */
class ScratchBranchChainLayout(
    context: Context,
    private val dp: Float,
    private val fillColor: Int,
    private val strokeColor: Int,
    private val hasTopNotch: Boolean = true,
    private val hasBottomTab: Boolean = true
) : LinearLayout(context), ScratchInteractiveBlock {

    data class Arm(val header: View, val panel: View?)

    val arms = ArrayList<Arm>()

    private var hoveredArmIdx = -1
    private var pressedArmIdx = -1
    private var selectedArmIdx = -1
    private var selectedAll = false
    private var dropHighlightState = false
    private var dropIndicatorY: Float? = null

    private val path = Path()
    private val seamPath = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val armTintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * dp
        strokeJoin = Paint.Join.ROUND
        color = strokeColor
    }
    private val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = strokeColor
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        color = 0x36FFFFFF
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val indPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ScratchGeom.ACTIVE_GLOW_COLOR
    }
    private val indStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * dp
        color = Color.WHITE
    }
    private val indRect = RectF()

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun addArm(header: View, panel: View? = null, panelParams: LayoutParams? = null) {
        arms.add(Arm(header, panel))
        addView(header)
        if (panel != null) {
            if (panelParams != null) addView(panel, panelParams) else addView(panel)
        }
    }

    fun setArmHover(idx: Int) {
        if (hoveredArmIdx != idx) {
            hoveredArmIdx = idx
            invalidate()
        }
    }

    fun setArmPressed(idx: Int) {
        if (pressedArmIdx != idx) {
            pressedArmIdx = idx
            invalidate()
        }
    }

    fun setArmSelected(idx: Int) {
        if (selectedArmIdx != idx) {
            selectedArmIdx = idx
            invalidate()
        }
    }

    fun setDropIndicatorY(yPx: Float?) {
        if (dropIndicatorY != yPx) {
            dropIndicatorY = yPx
            invalidate()
        }
    }

    override fun setSelectedHighlight(selected: Boolean) {
        if (selectedAll != selected) {
            selectedAll = selected
            invalidate()
        }
    }

    override fun setDropHighlight(active: Boolean) {
        if (dropHighlightState != active) {
            dropHighlightState = active
            invalidate()
        }
    }

    /** 某层垂直跨度 [top, bottom]，供绘制 hover/active 反馈与计算层间拖拽位置 */
    fun armBoundsY(idx: Int): Pair<Float, Float> {
        val arm = arms[idx]
        val top = arm.header.top.toFloat()
        val bottom = if (arm.panel != null) arm.panel.bottom.toFloat() else arm.header.bottom.toFloat()
        return top to bottom
    }

    /** 计算拖拽指针落在哪一层之间（返回 0..arms.size 的相对插入偏移；0=最前, arms.size=最后） */
    fun intraArmInsertOffset(yPx: Float): Int {
        for (i in arms.indices) {
            val (top, bottom) = armBoundsY(i)
            val mid = (top + bottom) / 2f
            if (yPx < mid) return i
        }
        return arms.size
    }

    /** 相对插入偏移 0..arms.size 对应的视觉分割线 Y 坐标 */
    fun intraArmSeamY(offset: Int): Float {
        if (arms.isEmpty()) return 0f
        return when {
            offset <= 0 -> arms.first().header.top.toFloat()
            offset >= arms.size -> {
                val last = arms.last()
                if (last.panel != null) last.panel.bottom.toFloat() else last.header.bottom.toFloat()
            }
            else -> arms[offset].header.top.toFloat()
        }
    }

    private fun buildOuterPath(rightLeafSeams: MutableList<Float>): Boolean {
        rightLeafSeams.clear()
        if (arms.isEmpty()) return false

        val inset = if (selectedAll || dropHighlightState) 1.5f * dp else strokePaint.strokeWidth / 2f
        val l = inset
        val t = inset
        val r = width - inset
        val b = height - inset
        if (r <= l + 24f || b <= t + 20f) return false

        val rad = ScratchGeom.CORNER_DP * dp
        val innerRad = 4.5f * dp
        val seamRad = 4.0f * dp
        val spineW = ScratchGeom.SPINE_W_DP * dp
        val nd = ScratchGeom.NOTCH_DEPTH_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val nbw = ScratchGeom.NOTCH_BOT_W_DP * dp
        val outerNx = l + ScratchGeom.NOTCH_X_DP * dp
        val innerL = l + spineW
        val innerNx = innerL + ScratchGeom.NOTCH_X_DP * dp
        val jawH = ScratchGeom.JAW_H_DP * dp
        val bodyBottom = b - (if (hasBottomTab) nd else 0f)

        path.reset()
        path.moveTo(l + rad, t)
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchRight(path, outerNx, t, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, t)
        path.quadTo(r, t, r, t + rad)

        for (i in arms.indices) {
            val arm = arms[i]
            val hasNext = i < arms.lastIndex
            val nextTop = if (hasNext) arms[i + 1].header.top.toFloat() else bodyBottom

            if (arm.panel != null) {
                val headerBottom = arm.header.bottom.toFloat().coerceAtMost(bodyBottom - jawH)
                val mouthFloor = if (hasNext) {
                    (nextTop - nd).coerceAtLeast(headerBottom + innerRad * 2f)
                } else {
                    (bodyBottom - jawH).coerceAtLeast(headerBottom + innerRad * 2f)
                }
                // 卡口上颚向右转圆角
                path.lineTo(r, headerBottom - rad)
                path.quadTo(r, headerBottom, r - rad, headerBottom)
                if (r - innerL > innerNx - innerL + ntw + innerRad) {
                    ScratchGeom.addNotchLeft(path, innerNx, headerBottom, ntw, nbw, nd, +1f)
                }
                path.lineTo(innerL + innerRad, headerBottom)
                path.quadTo(innerL, headerBottom, innerL, headerBottom + innerRad)
                // 左脊柱内侧直降到当前卡口底面
                path.lineTo(innerL, mouthFloor - innerRad)
                path.quadTo(innerL, mouthFloor, innerL + innerRad, mouthFloor)
                // 卡口底面向右
                if (r - innerL > innerNx - innerL + ntw + innerRad) {
                    ScratchGeom.addNotchRight(path, innerNx, mouthFloor, ntw, nbw, nd, +1f)
                }
                path.lineTo(r - rad, mouthFloor)
                path.quadTo(r, mouthFloor, r, mouthFloor + rad)
                // 走到下一层顶边 / 整链底边
                val segEnd = if (hasNext) nextTop else bodyBottom
                if (hasNext) {
                    val nextArm = arms[i + 1]
                    if (nextArm.panel == null) {
                        // 容器臂 → 叶臂：右边缘微内收凹口，强调右端分割线维持而左端贯通
                        val seamY = segEnd.coerceAtLeast(mouthFloor + seamRad * 2f)
                        val notchIn = 3.5f * dp
                        path.lineTo(r, seamY - seamRad)
                        path.quadTo(r, seamY, r - notchIn, seamY)
                        path.quadTo(r, seamY, r, seamY + seamRad)
                        rightLeafSeams.add(seamY)
                    } else {
                        path.lineTo(r, segEnd)
                    }
                } else {
                    path.lineTo(r, bodyBottom - rad)
                    path.quadTo(r, bodyBottom, r - rad, bodyBottom)
                }
            } else {
                // 叶臂（clickIf / elseClickIf / elseClick）：右侧维持分界线与凹口，左侧贯通无分割线
                if (hasNext) {
                    val seamY = arm.header.bottom.toFloat().coerceAtLeast(t + rad + seamRad)
                    val notchIn = 3.5f * dp
                    path.lineTo(r, seamY - seamRad)
                    path.quadTo(r, seamY, r - notchIn, seamY)
                    path.quadTo(r, seamY, r, seamY + seamRad)
                    rightLeafSeams.add(seamY)
                } else {
                    path.lineTo(r, bodyBottom - rad)
                    path.quadTo(r, bodyBottom, r - rad, bodyBottom)
                }
            }
        }

        // 底边凸榫与连续左侧脊柱（从底一直贯通到顶，零左侧分割线！）
        if (hasBottomTab && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchLeft(path, outerNx, bodyBottom, ntw, nbw, nd, +1f)
        }
        path.lineTo(l + rad, bodyBottom)
        path.quadTo(l, bodyBottom, l, bodyBottom - rad)
        path.lineTo(l, t + rad)
        path.quadTo(l, t, l + rad, t)
        path.close()
        return true
    }

    private val tmpSeams = ArrayList<Float>()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!buildOuterPath(tmpSeams)) return
        val inset = if (selectedAll || dropHighlightState) 1.5f * dp else strokePaint.strokeWidth / 2f
        val l = inset
        val t = inset
        val r = width - inset
        val rad = ScratchGeom.CORNER_DP * dp
        val spineW = ScratchGeom.SPINE_W_DP * dp
        val innerL = l + spineW
        val innerNx = innerL + ScratchGeom.NOTCH_X_DP * dp
        val outerNx = l + ScratchGeom.NOTCH_X_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val nbw = ScratchGeom.NOTCH_BOT_W_DP * dp
        val nd = ScratchGeom.NOTCH_DEPTH_DP * dp

        fillPaint.color = when {
            selectedAll || dropHighlightState -> ScratchGeom.blendWithWhite(fillColor, 0.10f)
            else -> fillColor
        }
        canvas.drawPath(path, fillPaint)

        // 单层 hover / active / selected 柔和高亮（裁剪在合并橙色多边形内，左脊柱仍保持一体）
        val activeIdx = when {
            pressedArmIdx in arms.indices -> pressedArmIdx
            selectedArmIdx in arms.indices -> selectedArmIdx
            hoveredArmIdx in arms.indices -> hoveredArmIdx
            else -> -1
        }
        if (activeIdx >= 0) {
            val h = arms[activeIdx].header
            canvas.save()
            canvas.clipPath(path)
            armTintPaint.color = when {
                activeIdx == pressedArmIdx -> 0x33FFFFFF
                activeIdx == selectedArmIdx -> 0x2A38BDF8
                else -> 0x1EFFFFFF
            }
            canvas.drawRect(innerL - 2f * dp, h.top.toFloat(), r, h.bottom.toFloat(), armTintPaint)
            canvas.restore()
        }

        // 右侧分界线与小凹槽（仅从 innerL 开始向右绘制，左端脊柱完全不画分割线！）
        for (seamY in tmpSeams) {
            seamPath.reset()
            val rightEnd = r - 3.2f * dp
            if (rightEnd > innerL + 6f * dp) {
                seamPath.moveTo(innerL, seamY)
                if (rightEnd - innerL > innerNx - innerL + ntw + 8f * dp) {
                    ScratchGeom.addNotchRight(seamPath, innerNx, seamY, ntw, nbw, nd * 0.85f, +1f)
                }
                seamPath.lineTo(rightEnd, seamY)
                canvas.drawPath(seamPath, seamPaint)

                // 分割线下方一像素微高光，增强层叠立体感
                val ySub = seamY + 1.1f * dp
                hiPaint.alpha = 0x38
                if (rightEnd - innerL > innerNx - innerL + ntw + 8f * dp) {
                    canvas.drawLine(innerL + 2f * dp, ySub, innerNx, ySub, hiPaint)
                    canvas.drawLine(innerNx + ntw, ySub, rightEnd - 2f * dp, ySub, hiPaint)
                } else {
                    canvas.drawLine(innerL + 2f * dp, ySub, rightEnd - 2f * dp, ySub, hiPaint)
                }
            }
        }

        // 顶边微高光
        val yHi = t + 1.15f * dp
        hiPaint.alpha = 0x36
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            canvas.drawLine(l + rad, yHi, outerNx, yHi, hiPaint)
            canvas.drawLine(outerNx + ntw, yHi, r - rad, yHi, hiPaint)
        } else {
            canvas.drawLine(l + rad, yHi, r - rad, yHi, hiPaint)
        }

        // 整体外描边（左端 x = l 为一整条不断裂的直线）
        canvas.drawPath(path, strokePaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // 选中某单层时，在右侧头区域画一圈高亮边框
        if (selectedArmIdx in arms.indices) {
            val h = arms[selectedArmIdx].header
            val spineW = ScratchGeom.SPINE_W_DP * dp
            val rRect = RectF(spineW, h.top.toFloat() + 1f * dp, width - 1.5f * dp, h.bottom.toFloat() - 1f * dp)
            glowPaint.color = ScratchGeom.ACTIVE_GLOW_COLOR
            glowPaint.strokeWidth = 2.1f * dp
            canvas.drawRoundRect(rRect, 5f * dp, 5f * dp, glowPaint)
        }
        // 整链选中 / 拖拽高亮
        if ((selectedAll || dropHighlightState) && buildOuterPath(tmpSeams)) {
            glowPaint.color = ScratchGeom.ACTIVE_GLOW_COLOR
            glowPaint.strokeWidth = 2.3f * dp
            canvas.drawPath(path, glowPaint)
        }
        // 链内拖拽重组指示条
        val iy = dropIndicatorY
        if (iy != null) {
            val barH = 5f * dp
            val padX = ScratchGeom.SPINE_W_DP * dp - 2f * dp
            indRect.set(padX, iy - barH / 2f, width - 2f * dp, iy + barH / 2f)
            canvas.drawRoundRect(indRect, 2.5f * dp, 2.5f * dp, indPaint)
            canvas.drawRoundRect(indRect, 2.5f * dp, 2.5f * dp, indStrokePaint)
        }
    }
}
