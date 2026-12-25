package com.clickflow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 悬浮条（主悬浮球）与编辑页工具条共用的视觉样式：
 * 深色半透明胶囊、白字、蓝色圆形/胶囊主按钮、六点拖动柄。
 * 两边都只调用这里，避免再各造一套。
 */
object BarUi {
    const val BG = 0xD10F172A.toInt()
    const val BG_STROKE = 0x59FFFFFF
    const val ACCENT = 0xFF2563EB.toInt()
    const val ACCENT_RUN = 0xFFEA580C.toInt()
    const val DIVIDER = 0x2EFFFFFF
    const val DANGER_TEXT = 0xFFFCA5A5.toInt()
    const val TEXT = Color.WHITE
    const val GRIP_DOT = 0xE6FFFFFF.toInt()

    fun px(ctx: Context, v: Number): Int =
        (v.toFloat() * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun barScale(ctx: Context): Float = AppPrefs.getBarScale(ctx)

    fun barPx(ctx: Context, v: Number): Int =
        (v.toFloat() * barScale(ctx) * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun barSp(ctx: Context, v: Number): Float =
        (v.toFloat() * barScale(ctx)).coerceIn(8.5f, 16f)

    /** 胶囊底：半透明磨砂深底 + 细亮边，尽量减少遮挡同时保持清晰边界 */
    fun capsule(ctx: Context, radiusDp: Float = 18f): GradientDrawable = GradientDrawable().apply {
        cornerRadius = barPx(ctx, radiusDp).toFloat()
        setColor(BG)
        setStroke(px(ctx, 1).coerceAtLeast(1), BG_STROKE)
    }

    /** 组间细分隔线：紧凑分组 */
    fun divider(ctx: Context, widthDp: Int = 20): View = View(ctx).apply {
        setBackgroundColor(DIVIDER)
        layoutParams = LinearLayout.LayoutParams(barPx(ctx, widthDp), px(ctx, 1).coerceAtLeast(1)).apply {
            topMargin = barPx(ctx, 1.5f)
            bottomMargin = barPx(ctx, 1.5f)
        }
    }

    private fun ripple(color: Int, content: android.graphics.drawable.Drawable?, radiusPx: Float): android.graphics.drawable.RippleDrawable {
        val mask = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(Color.WHITE)
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(color),
            content,
            mask
        )
    }

    /** 文字项：紧凑低遮挡、清晰白字、按压涟漪 */
    fun textItem(
        ctx: Context,
        label: String,
        hPadDp: Int = 6,
        vPadDp: Int = 5,
        onTap: (() -> Unit)? = null
    ): TextView = TextView(ctx).apply {
        text = label
        textSize = barSp(ctx, 11f)
        setTextColor(TEXT)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(barPx(ctx, hPadDp), barPx(ctx, vPadDp), barPx(ctx, hPadDp), barPx(ctx, vPadDp))
        if (onTap != null) {
            background = ripple(0x33FFFFFF, null, barPx(ctx, 10).toFloat())
            setOnClickListener { onTap() }
        }
    }

    /** 蓝色圆形主按钮（▶/⏸ 等） */
    fun circleButton(ctx: Context, label: String, sizeDp: Int = 30, onTap: (() -> Unit)? = null): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 12f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            includeFontPadding = false
            val shape = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ACCENT)
                setStroke(px(ctx, 1).coerceAtLeast(1), 0x44FFFFFF)
            }
            background = if (onTap != null) ripple(0x44FFFFFF, shape, px(ctx, sizeDp).toFloat()) else shape
            if (onTap != null) setOnClickListener { onTap() }
            layoutParams = LinearLayout.LayoutParams(px(ctx, sizeDp), px(ctx, sizeDp))
        }

    /** 蓝色胶囊主按钮（完成 等）；内边距与普通文字项一致，竖向工具条宽度不会被撑宽 */
    fun accentPill(ctx: Context, label: String, onTap: () -> Unit): TextView =
        textItem(ctx, label, hPadDp = 8, vPadDp = 7, onTap = onTap).apply {
            val shape = GradientDrawable().apply {
                cornerRadius = px(ctx, 12).toFloat()
                setColor(ACCENT)
            }
            background = ripple(0x44FFFFFF, shape, px(ctx, 12).toFloat())
        }

    /** 选中/激活态的小胶囊底（如「穿透开」） */
    fun activePill(ctx: Context): GradientDrawable = GradientDrawable().apply {
        cornerRadius = px(ctx, 12).toFloat()
        setColor(ACCENT)
    }

    /** 紧凑六点拖动柄：3 列 × 2 行，尽量减小收起态遮挡 */
    class GripView(ctx: Context) : View(ctx) {
        private val dp = resources.displayMetrics.density * barScale(ctx)
        private val wantW = barPx(ctx, 24)
        private val wantH = barPx(ctx, 18)
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GRIP_DOT
            style = Paint.Style.FILL
        }

        init {
            layoutParams = LinearLayout.LayoutParams(wantW, wantH)
        }

        // 自定义 View 默认 onMeasure 会把 AT_MOST 撑满，必须固定尺寸，否则悬浮条会被撑成整屏
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(wantW, wantH)
        }

        override fun onDraw(canvas: Canvas) {
            val r = 1.55f * dp
            val stepX = 6.2f * dp
            val stepY = 5.4f * dp
            val startX = width / 2f - stepX
            val startY = height / 2f - stepY / 2f
            for (row in 0..1) {
                for (col in 0..2) {
                    canvas.drawCircle(startX + col * stepX, startY + row * stepY, r, dot)
                }
            }
        }
    }

    fun grip(ctx: Context): GripView = GripView(ctx)

    /**
     * 运行/暂停按钮：自绘蓝色圆 + 几何居中的三角形 / 双竖条。
     * 不用 "▶"/"⏸" 字符，避免字形自带边距导致视觉偏左/偏上。
     */
    class PlayPauseView(ctx: Context, sizeDp: Int = 30) : View(ctx) {
        private val dp = resources.displayMetrics.density * barScale(ctx)
        private val sizePx = barPx(ctx, sizeDp)
        private var running = false
        private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ACCENT
            style = Paint.Style.FILL
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x80FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * dp
        }
        private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            style = Paint.Style.FILL
        }

        init {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        }

        fun setRunning(b: Boolean) {
            if (running != b) {
                running = b
                invalidate()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(sizePx, sizePx)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val rad = width / 2f - 0.5f * dp
            circle.color = if (running) ACCENT_RUN else ACCENT
            canvas.drawCircle(cx, cy, rad, circle)
            canvas.drawCircle(cx, cy, rad - 0.6f * dp, ring)
            if (!running) {
                // 三角形顶点让几何重心落在圆心（左移 a、右尖 2a）
                val a = 4.2f * dp
                val b = 5.4f * dp
                val p = android.graphics.Path().apply {
                    moveTo(cx - a + 0.6f * dp, cy - b)
                    lineTo(cx - a + 0.6f * dp, cy + b)
                    lineTo(cx + 2f * a + 0.6f * dp, cy)
                    close()
                }
                canvas.drawPath(p, glyph)
            } else {
                val bw = 3.4f * dp
                val bh = 11f * dp
                val gap = 3.4f * dp
                val l = cx - gap / 2f - bw
                val r = cx + gap / 2f
                val rad = 1.2f * dp
                canvas.drawRoundRect(android.graphics.RectF(l, cy - bh / 2f, l + bw, cy + bh / 2f), rad, rad, glyph)
                canvas.drawRoundRect(android.graphics.RectF(r, cy - bh / 2f, r + bw, cy + bh / 2f), rad, rad, glyph)
            }
        }
    }

    fun playPause(ctx: Context, sizeDp: Int = 30): PlayPauseView = PlayPauseView(ctx, sizeDp)

    /**
     * 撤回 / 重做按钮：自绘左箭头（←）/ 右箭头（→），对应 Ctrl+Z / Ctrl+Shift+Z。
     * 不用 "撤回"/"撤回撤回" 文字，工具条更窄也更符合通用习惯。
     */
    class ArrowView(ctx: Context, private val left: Boolean) : View(ctx) {
        private val dp = resources.displayMetrics.density * barScale(ctx)
        private val wantW = barPx(ctx, 30)
        private val wantH = barPx(ctx, 24)
        private var available = true
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * dp
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = android.graphics.Path()

        init {
            layoutParams = LinearLayout.LayoutParams(wantW, wantH)
            contentDescription = if (left) "撤回（Ctrl+Z）" else "重做（Ctrl+Shift+Z）"
        }

        /** 栈为空时变淡（仍可点，会提示没有可撤回的操作） */
        fun setAvailable(b: Boolean) {
            if (available != b) {
                available = b
                alpha = if (b) 1f else 0.35f
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(wantW, wantH)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val half = 4.8f * dp
            val head = 3.8f * dp
            val dir = if (left) -1f else 1f
            path.reset()
            // 主干：从尾部到箭头尖端
            path.moveTo(cx - dir * half, cy)
            path.lineTo(cx + dir * half, cy)
            // 箭头两翼
            path.moveTo(cx + dir * (half - head), cy - head)
            path.lineTo(cx + dir * half, cy)
            path.lineTo(cx + dir * (half - head), cy + head)
            canvas.drawPath(path, stroke)
        }
    }

    fun arrow(ctx: Context, left: Boolean): ArrowView = ArrowView(ctx, left)
}
