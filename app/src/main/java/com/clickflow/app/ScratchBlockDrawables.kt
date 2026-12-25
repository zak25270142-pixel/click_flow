package com.clickflow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.widget.LinearLayout

/**
 * Scratch 3.0 风格积木几何绘制工具：
 *  - 标准积木（点击/拖动/延时/等待/break/continue）带顶部凹槽与底部凸榫，相邻积木无缝咬合
 *  - 结束积木（break/continue）保留顶部凹槽、取消底部凸榫（帽底造型）
 *  - C 型容器积木（while/if/elif/else）为一整块连续多边形（顶栏 + 左脊柱 + 开放式卡槽 + 底颚）
 */
object ScratchGeom {
    const val CORNER_DP = 6f
    const val NOTCH_X_DP = 14f
    const val NOTCH_TOP_W_DP = 20f
    const val NOTCH_BOT_W_DP = 13f
    const val NOTCH_DEPTH_DP = 4.5f
    const val SPINE_W_DP = 14f
    const val JAW_H_DP = 13f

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
}

/** 单行/帽子型 Scratch 积木背景 */
class ScratchStackDrawable(
    private val dp: Float,
    private val fillColor: Int,
    private val strokeColor: Int,
    private val hasTopNotch: Boolean = true,
    private val hasBottomTab: Boolean = true,
    private val highlightColor: Int = 0x30FFFFFF
) : Drawable() {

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
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        color = highlightColor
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
        val inset = strokePaint.strokeWidth / 2f
        val l = bounds.left + inset
        val t = bounds.top + inset
        val r = bounds.right - inset
        val b = bounds.bottom - inset
        if (r <= l + 4f || b <= t + 4f) return
        buildPath(l, t, r, b)
        canvas.drawPath(path, fillPaint)
        // 顶部细高光，模拟 Scratch 积木立体倒角
        val rad = ScratchGeom.CORNER_DP * dp
        val nx = l + ScratchGeom.NOTCH_X_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val yHi = t + 1.1f * dp
        if (hasTopNotch && r - l > nx - l + ntw + rad) {
            canvas.drawLine(l + rad, yHi, nx, yHi, hiPaint)
            canvas.drawLine(nx + ntw, yHi, r - rad, yHi, hiPaint)
        } else {
            canvas.drawLine(l + rad, yHi, r - rad, yHi, hiPaint)
        }
        canvas.drawPath(path, strokePaint)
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
 * 因此无论顶栏是否换行、槽内有多少层嵌套积木，卡口永远严丝合缝。
 */
class ScratchCBlockLayout(
    context: Context,
    private val dp: Float,
    fillColor: Int,
    strokeColor: Int,
    private val hasTopNotch: Boolean = true,
    private val hasBottomTab: Boolean = true,
    private val isMiddleBranch: Boolean = false
) : LinearLayout(context) {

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
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        color = 0x30FFFFFF
    }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (childCount < 1) return
        val inset = strokePaint.strokeWidth / 2f
        val l = inset
        val t = inset
        val r = width - inset
        val b = height - inset
        if (r <= l + 20f || b <= t + 20f) return

        val rad = ScratchGeom.CORNER_DP * dp
        val innerRad = 4.5f * dp
        val spineW = ScratchGeom.SPINE_W_DP * dp
        val nd = ScratchGeom.NOTCH_DEPTH_DP * dp
        val ntw = ScratchGeom.NOTCH_TOP_W_DP * dp
        val nbw = ScratchGeom.NOTCH_BOT_W_DP * dp
        val outerNx = l + ScratchGeom.NOTCH_X_DP * dp
        val innerNx = l + spineW + ScratchGeom.NOTCH_X_DP * dp
        val jawH = ScratchGeom.JAW_H_DP * dp

        val headerView = getChildAt(0)
        val headerBottom = headerView.bottom.toFloat().coerceAtMost(b - jawH - nd)
        val jawTop = (b - (if (hasBottomTab) nd else 0f) - jawH).coerceAtLeast(headerBottom + innerRad * 2f)
        val bodyBottom = b - (if (hasBottomTab) nd else 0f)

        path.reset()
        // 顶边（支持 elif/else 顶部左直角以便贴合上一个 if/elif，同时带咬合凹槽）
        val topLeftRad = if (isMiddleBranch) 3f * dp else rad
        path.moveTo(l + topLeftRad, t)
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchRight(path, outerNx, t, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, t)
        path.quadTo(r, t, r, t + rad)
        // 顶栏右侧到卡口上颚
        path.lineTo(r, headerBottom - rad)
        path.quadTo(r, headerBottom, r - rad, headerBottom)
        // 卡口上颚向左（带向下凸榫，咬合槽内第一块积木）
        val innerL = l + spineW
        if (r - innerL > innerNx - innerL + ntw + innerRad) {
            ScratchGeom.addNotchLeft(path, innerNx, headerBottom, ntw, nbw, nd, +1f)
        }
        path.lineTo(innerL + innerRad, headerBottom)
        path.quadTo(innerL, headerBottom, innerL, headerBottom + innerRad)
        // 左脊柱内侧向下
        path.lineTo(innerL, jawTop - innerRad)
        path.quadTo(innerL, jawTop, innerL + innerRad, jawTop)
        // 卡口下颚向右（带向下凹槽，承接槽内最后一块积木的凸榫）
        if (r - innerL > innerNx - innerL + ntw + innerRad) {
            ScratchGeom.addNotchRight(path, innerNx, jawTop, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, jawTop)
        path.quadTo(r, jawTop, r, jawTop + rad)
        // 下颚右侧到底部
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

        canvas.drawPath(path, fillPaint)
        // 顶边高光
        val yHi = t + 1.1f * dp
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            canvas.drawLine(l + topLeftRad, yHi, outerNx, yHi, hiPaint)
            canvas.drawLine(outerNx + ntw, yHi, r - rad, yHi, hiPaint)
        } else {
            canvas.drawLine(l + topLeftRad, yHi, r - rad, yHi, hiPaint)
        }
        canvas.drawPath(path, strokePaint)
    }
}

/**
 * 合并式 Scratch if-elif-else 连续多卡口积木布局：
 * 子视图按 [header0, panel0, header1, panel1, ...] 成对排列，
 * 整条分支链绘制为同一块连续的橙色多边形（左侧脊柱贯通、右侧全开放、层间凹槽与凸榫无缝咬合）。
 */
class ScratchBranchChainLayout(
    context: Context,
    private val dp: Float,
    fillColor: Int,
    strokeColor: Int,
    private val hasTopNotch: Boolean = true,
    private val hasBottomTab: Boolean = true
) : LinearLayout(context) {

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
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * dp
        color = 0x30FFFFFF
    }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val arms = childCount / 2
        if (arms < 1) return

        val inset = strokePaint.strokeWidth / 2f
        val l = inset
        val t = inset
        val r = width - inset
        val b = height - inset
        if (r <= l + 24f || b <= t + 24f) return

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
        val bodyBottom = b - (if (hasBottomTab) nd else 0f)

        path.reset()
        path.moveTo(l + rad, t)
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchRight(path, outerNx, t, ntw, nbw, nd, +1f)
        }
        path.lineTo(r - rad, t)
        path.quadTo(r, t, r, t + rad)

        for (i in 0 until arms) {
            val header = getChildAt(2 * i)
            val panel = getChildAt(2 * i + 1)
            val headerBottom = header.bottom.toFloat()
            val mouthFloor = if (i < arms - 1) {
                (getChildAt(2 * (i + 1)).top.toFloat() - nd).coerceAtLeast(headerBottom + innerRad * 2f)
            } else {
                (bodyBottom - jawH).coerceAtLeast(headerBottom + innerRad * 2f)
            }
            val nextArmBottom = if (i < arms - 1) {
                getChildAt(2 * (i + 1)).bottom.toFloat().coerceAtLeast(mouthFloor + rad)
            } else {
                bodyBottom
            }
            // 当前顶栏/中间栏右侧到卡口上颚
            if (i == 0) {
                path.lineTo(r, headerBottom - rad)
                path.quadTo(r, headerBottom, r - rad, headerBottom)
            }
            if (r - innerL > innerNx - innerL + ntw + innerRad) {
                ScratchGeom.addNotchLeft(path, innerNx, headerBottom, ntw, nbw, nd, +1f)
            }
            path.lineTo(innerL + innerRad, headerBottom)
            path.quadTo(innerL, headerBottom, innerL, headerBottom + innerRad)
            // 左脊柱内侧直降到当前卡口底面
            path.lineTo(innerL, mouthFloor - innerRad)
            path.quadTo(innerL, mouthFloor, innerL + innerRad, mouthFloor)
            // 卡口底面向右（带向下凹槽，承接当前槽内最后一块积木凸榫）
            if (r - innerL > innerNx - innerL + ntw + innerRad) {
                ScratchGeom.addNotchRight(path, innerNx, mouthFloor, ntw, nbw, nd, +1f)
            }
            path.lineTo(r - rad, mouthFloor)
            path.quadTo(r, mouthFloor, r, mouthFloor + rad)
            // 防止 panel 为 0 高度时出现回退
            if (panel.bottom >= 0) {
                path.lineTo(r, nextArmBottom - rad)
                path.quadTo(r, nextArmBottom, r - rad, nextArmBottom)
            }
        }

        // 底颚外边与凸榫
        if (hasBottomTab && r - l > outerNx - l + ntw + rad) {
            ScratchGeom.addNotchLeft(path, outerNx, bodyBottom, ntw, nbw, nd, +1f)
        }
        path.lineTo(l + rad, bodyBottom)
        path.quadTo(l, bodyBottom, l, bodyBottom - rad)
        path.lineTo(l, t + rad)
        path.quadTo(l, t, l + rad, t)
        path.close()

        canvas.drawPath(path, fillPaint)
        val yHi = t + 1.1f * dp
        if (hasTopNotch && r - l > outerNx - l + ntw + rad) {
            canvas.drawLine(l + rad, yHi, outerNx, yHi, hiPaint)
            canvas.drawLine(outerNx + ntw, yHi, r - rad, yHi, hiPaint)
        } else {
            canvas.drawLine(l + rad, yHi, r - rad, yHi, hiPaint)
        }
        canvas.drawPath(path, strokePaint)
    }
}
