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
        setColor(0xDC0B1220.toInt())
        setStroke(px(ctx, 1).coerceAtLeast(1), 0x4D94A3B8)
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
     * 初始态悬浮球运行/暂停按钮：
     * - 待机（开始）：深邃钴蓝渐变圆盘 + 浅天蓝光晕外环 + 顶部玻璃高光 + 圆角几何居中播放三角
     * - 运行（暂停）：暖琥珀橙红渐变圆盘 + 轻呼吸脉冲外环 + 圆润双胶囊暂停条
     * - 支持点击与长按按压缩放反馈
     */
    class PlayPauseView(ctx: Context, sizeDp: Int = 34) : View(ctx) {
        private val dp = resources.displayMetrics.density * barScale(ctx)
        private val sizePx = barPx(ctx, sizeDp)
        private var running = false
        private var pulsePhase = 0f
        private var pulseAnim: android.animation.ValueAnimator? = null

        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * dp
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38090D16.toInt()
            style = Paint.Style.FILL
        }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val playGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            pathEffect = android.graphics.CornerPathEffect(1.9f * dp)
        }
        private val playShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38090D16.toInt()
            style = Paint.Style.FILL
            pathEffect = android.graphics.CornerPathEffect(1.9f * dp)
        }
        private val playPath = android.graphics.Path()
        private val sheenOval = android.graphics.RectF()
        private val barRect = android.graphics.RectF()

        private var idleShader: android.graphics.LinearGradient? = null
        private var runShader: android.graphics.LinearGradient? = null
        private var sheenShader: android.graphics.LinearGradient? = null
        private var lastShaderSize = -1

        init {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            contentDescription = "点击开始或暂停，长按设置运行轮数与终止条件"
        }

        fun setRunning(b: Boolean) {
            if (running != b) {
                running = b
                updatePulse()
                invalidate()
            }
        }

        private fun updatePulse() {
            if (running && isAttachedToWindow) {
                if (pulseAnim == null) {
                    pulseAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 1050L
                        repeatCount = android.animation.ValueAnimator.INFINITE
                        repeatMode = android.animation.ValueAnimator.REVERSE
                        addUpdateListener {
                            pulsePhase = it.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                }
            } else {
                pulseAnim?.cancel()
                pulseAnim = null
                pulsePhase = 0f
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            updatePulse()
        }

        override fun onDetachedFromWindow() {
            pulseAnim?.cancel()
            pulseAnim = null
            super.onDetachedFromWindow()
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    animate().scaleX(0.90f).scaleY(0.90f).setDuration(90L).start()
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(sizePx, sizePx)
        }

        private fun ensureShaders(cx: Float, cy: Float, rad: Float) {
            val key = (rad * 100).toInt()
            if (lastShaderSize == key && idleShader != null) return
            lastShaderSize = key
            idleShader = android.graphics.LinearGradient(
                cx - rad * 0.7f, cy - rad * 0.85f,
                cx + rad * 0.7f, cy + rad * 0.85f,
                intArrayOf(0xFF38BDF8.toInt(), 0xFF2563EB.toInt(), 0xFF1E40AF.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            runShader = android.graphics.LinearGradient(
                cx - rad * 0.7f, cy - rad * 0.85f,
                cx + rad * 0.7f, cy + rad * 0.85f,
                intArrayOf(0xFFFBBF24.toInt(), 0xFFF97316.toInt(), 0xFFEA580C.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            sheenShader = android.graphics.LinearGradient(
                cx, cy - rad,
                cx, cy + rad * 0.1f,
                intArrayOf(0x52FFFFFF, 0x00FFFFFF),
                null,
                android.graphics.Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val outer = minOf(width, height) / 2f
            val discRad = (outer - 2.6f * dp).coerceAtLeast(4f)
            ensureShaders(cx, cy, discRad)

            // 1. 外环柔光晕（运行态呼吸脉冲；待机态微光环）
            if (running) {
                val alpha = (48 + (42 * (1f - pulsePhase)).toInt()).coerceIn(20, 110)
                haloPaint.color = android.graphics.Color.argb(alpha, 251, 146, 60)
                haloPaint.strokeWidth = (1.5f + 1.0f * pulsePhase) * dp
                canvas.drawCircle(cx, cy, discRad + (1.1f + 0.9f * pulsePhase) * dp, haloPaint)
            } else {
                haloPaint.color = 0x3D38BDF8
                haloPaint.strokeWidth = 1.4f * dp
                canvas.drawCircle(cx, cy, discRad + 1.1f * dp, haloPaint)
            }

            // 2. 主渐变圆盘
            discPaint.shader = if (running) runShader else idleShader
            canvas.drawCircle(cx, cy, discRad, discPaint)

            // 3. 顶部玻璃柔和高光
            sheenPaint.shader = sheenShader
            sheenOval.set(
                cx - discRad * 0.72f,
                cy - discRad * 0.90f,
                cx + discRad * 0.72f,
                cy + discRad * 0.15f
            )
            canvas.drawOval(sheenOval, sheenPaint)

            // 4. 细腻内描边
            rimPaint.color = if (running) 0x70FED7AA else 0x66BAE6FD
            canvas.drawCircle(cx, cy, discRad - 0.55f * dp, rimPaint)

            // 5. 图标主体（圆角播放三角 / 胶囊双暂停条）
            if (!running) {
                val leftOff = -3.8f * dp
                val rightOff = 5.4f * dp
                val halfH = 5.8f * dp
                val xShift = 0.35f * dp

                // 轻投影提升立体层次
                playPath.reset()
                playPath.moveTo(cx + leftOff + xShift, cy - halfH + 0.7f * dp)
                playPath.lineTo(cx + leftOff + xShift, cy + halfH + 0.7f * dp)
                playPath.lineTo(cx + rightOff + xShift, cy + 0.7f * dp)
                playPath.close()
                canvas.drawPath(playPath, playShadowPaint)

                playPath.reset()
                playPath.moveTo(cx + leftOff + xShift, cy - halfH)
                playPath.lineTo(cx + leftOff + xShift, cy + halfH)
                playPath.lineTo(cx + rightOff + xShift, cy)
                playPath.close()
                canvas.drawPath(playPath, playGlyphPaint)
            } else {
                val bw = 3.0f * dp
                val bh = 10.6f * dp
                val gap = 3.2f * dp
                val r = bw / 2f
                val l = cx - gap / 2f - bw
                val rr = cx + gap / 2f
                val top = cy - bh / 2f
                val bot = cy + bh / 2f

                barRect.set(l, top + 0.7f * dp, l + bw, bot + 0.7f * dp)
                canvas.drawRoundRect(barRect, r, r, shadowPaint)
                barRect.set(rr, top + 0.7f * dp, rr + bw, bot + 0.7f * dp)
                canvas.drawRoundRect(barRect, r, r, shadowPaint)

                barRect.set(l, top, l + bw, bot)
                canvas.drawRoundRect(barRect, r, r, glyphPaint)
                barRect.set(rr, top, rr + bw, bot)
                canvas.drawRoundRect(barRect, r, r, glyphPaint)
            }
        }
    }

    fun playPause(ctx: Context, sizeDp: Int = 34): PlayPauseView = PlayPauseView(ctx, sizeDp)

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
