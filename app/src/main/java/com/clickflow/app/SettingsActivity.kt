package com.clickflow.app

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 设置页：
 *  - 背景与主题：浅色 / 深色 / 跟随系统
 *  - 悬浮球大小：75% ~ 140% 实时预览并同步到激活中的悬浮条
 *  - 各组件默认初始参数：点击 / 拖动 / delay / delayUntil / while / 快照阈值
 */
class SettingsActivity : AppCompatActivity() {

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float): Int = (v * d + 0.5f).toInt()

    private val colBg get() = getColor(R.color.cf_bg)
    private val colSurface get() = getColor(R.color.cf_surface)
    private val colSurfaceMuted get() = getColor(R.color.cf_surface_muted)
    private val colText get() = getColor(R.color.cf_text)
    private val colSub get() = getColor(R.color.cf_text_secondary)
    private val colMuted get() = getColor(R.color.cf_text_muted)
    private val colDivider get() = getColor(R.color.cf_divider)
    private val colDividerSoft get() = getColor(R.color.cf_divider_soft)
    private val colOutlineStroke get() = getColor(R.color.cf_btn_outline_stroke)
    private val colPrimary get() = getColor(R.color.cf_primary)
    private val colPrimaryDark get() = getColor(R.color.cf_primary_dark)
    private val colPrimarySoft get() = getColor(R.color.cf_primary_soft)
    private val colPrimaryInk get() = getColor(R.color.cf_primary_ink)
    private val colPrimaryBorder get() = getColor(R.color.cf_primary_border)
    private val isDark get() = AppPrefs.isDark(this)

    private lateinit var themeBtns: List<Pair<Int, TextView>>
    private lateinit var tvScaleVal: TextView
    private lateinit var seekScale: SeekBar
    private lateinit var previewBox: LinearLayout

    private lateinit var etTapDur: EditText
    private lateinit var etTapJit: EditText
    private lateinit var swTapBlock: Switch
    private lateinit var etDragDur: EditText
    private lateinit var etDelayMs: EditText
    private lateinit var etUntilMax: EditText
    private lateinit var etUntilInt: EditText
    private lateinit var etWhileRounds: EditText
    private lateinit var etWhileTime: EditText
    private lateinit var etWhileInt: EditText
    private lateinit var etMultiCount: EditText
    private lateinit var etMultiInt: EditText
    private lateinit var etSnapThr: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        ClickFlowService.instance?.onOwnUi(this, true)
    }

    override fun onPause() {
        ClickFlowService.instance?.onOwnUi(this, false)
        super.onPause()
    }

    private fun rounded(
        fill: Int,
        radiusDp: Float,
        stroke: Int? = null,
        strokeDp: Float = 0f
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        if (stroke != null && strokeDp > 0f) {
            setStroke(dp(strokeDp).coerceAtLeast(1), stroke)
        }
    }

    private fun ripple(fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 0f): RippleDrawable {
        val rc = if (isDark) 0x26FFFFFF else 0x1A0F172A
        return RippleDrawable(
            ColorStateList.valueOf(rc),
            rounded(fill, radiusDp, stroke, strokeDp),
            rounded(Color.WHITE, radiusDp)
        )
    }

    private fun tv(s: String, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(colBg)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            requestFocus()
            setPadding(dp(20f), dp(24f), dp(20f), dp(36f))
        }

        // 顶部栏：‹ 主页 + 设置标题
        val header = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(48f))
        }
        val backTv = tv("‹ 主页", 14.5f, colPrimary, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minWidth = dp(48f)
            minHeight = dp(48f)
            setPadding(0, 0, dp(12f), 0)
            contentDescription = "返回主页"
            setOnClickListener { finish() }
        }
        header.addView(backTv, FrameLayout.LayoutParams(WRAP_CONTENT, dp(48f), Gravity.START or Gravity.CENTER_VERTICAL))
        header.addView(
            tv("设置", 20f, colText, bold = true),
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
        )
        root.addView(header)

        // 卡片 1：背景色 / 主题
        val themeCard = cardBox("外观主题")
        themeCard.addView(tv("切换浅色、深色或跟随系统背景", 12.5f, colMuted).apply {
            setPadding(0, 0, 0, dp(10f))
        })
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val modes = listOf(
            AppPrefs.THEME_LIGHT to "浅色",
            AppPrefs.THEME_DARK to "深色",
            AppPrefs.THEME_FOLLOW to "跟随系统"
        )
        val builtBtns = ArrayList<Pair<Int, TextView>>()
        modes.forEachIndexed { idx, (mode, label) ->
            val btn = tv(label, 13.5f, colText, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48f)
                setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
                setOnClickListener {
                    if (AppPrefs.getThemeMode(this@SettingsActivity) != mode) {
                        AppPrefs.setThemeMode(this@SettingsActivity, mode)
                        refreshThemeSelection()
                    }
                }
            }
            builtBtns.add(mode to btn)
            themeRow.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(8f)
            })
        }
        themeBtns = builtBtns
        refreshThemeSelection()
        themeCard.addView(themeRow)
        root.addView(themeCard, cardMargin(14f))

        // 卡片 2：悬浮球大小
        val barCard = cardBox("悬浮球大小")
        val curScale = AppPrefs.getBarScale(this)
        val scaleHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8f))
        }
        scaleHeader.addView(tv("缩放比例（越小越不遮挡画面）", 12.5f, colMuted),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tvScaleVal = tv("${(curScale * 100f).roundToInt()}%", 13f, colPrimaryInk, bold = true).apply {
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = rounded(colPrimarySoft, 10f, colPrimaryBorder, 1f)
        }
        scaleHeader.addView(tvScaleVal)
        val resetScaleBtn = tv("重置", 12.5f, colText, bold = true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(48f)
            minHeight = dp(48f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            background = ripple(colSurfaceMuted, 10f, colOutlineStroke, 1f)
            setOnClickListener {
                seekScale.progress = 25
                saveBarScale(1.0f)
            }
        }
        scaleHeader.addView(resetScaleBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(8f)
        })
        barCard.addView(scaleHeader)

        seekScale = SeekBar(this).apply {
            max = 65 // 0.75 ~ 1.40 in 0.01 steps
            progress = ((curScale - 0.75f) * 100f).roundToInt().coerceIn(0, 65)
            minimumHeight = dp(48f)
            progressTintList = ColorStateList.valueOf(colPrimary)
            thumbTintList = ColorStateList.valueOf(colPrimary)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val s = (75 + p) / 100f
                    tvScaleVal.text = "${75 + p}%"
                    renderBarPreview(s)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val p = sb?.progress ?: 25
                    saveBarScale((75 + p) / 100f)
                }
            })
        }
        barCard.addView(seekScale, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // 实时胶囊预览框
        previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(76f)
            background = rounded(colSurfaceMuted, 12f, colDividerSoft, 1f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        renderBarPreview(curScale)
        barCard.addView(previewBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(8f)
        })
        root.addView(barCard, cardMargin(14f))

        // 卡片 3：各组件默认初始参数
        val defCard = cardBox("组件默认初始参数")
        defCard.addView(tv("新建积木卡片与采样快照时自动填入的初始值（已创建的积木保持原参数）", 12.5f, colMuted).apply {
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(8f))
        })

        val defs = AppPrefs.getDefaults(this)

        defCard.addView(groupTitle("点击 (tap)", 0xFF3B82F6.toInt()))
        val (rTapDur, tapDurEt) = numField("按住时长 ms (≥1)", defs.tapDur.toString())
        val (rTapJit, tapJitEt) = numField("随机抖动 px (0=不抖)", defs.tapJitter.toString())
        etTapDur = tapDurEt
        etTapJit = tapJitEt
        defCard.addView(pairRow(rTapDur, rTapJit))
        swTapBlock = switchRow("默认阻塞发送（关 = 多指同时点击）", defs.tapBlocking)
        defCard.addView(swTapBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(8f)
        })

        defCard.addView(groupTitle("拖动 (drag / path) 与 delay", 0xFF059669.toInt()))
        val (rDragDur, dragDurEt) = numField("拖动时长 ms (≥1)", defs.dragDur.toString())
        val (rDelayMs, delayMsEt) = numField("delay 延时 ms (≥0)", defs.delayMs.toString())
        etDragDur = dragDurEt
        etDelayMs = delayMsEt
        defCard.addView(pairRow(rDragDur, rDelayMs))

        defCard.addView(groupTitle("delayUntil", 0xFF0D9488.toInt()))
        val (rUntilMax, untilMaxEt) = numField("超时上限 ms (0=一直等)", defs.untilMaxMs.toString())
        val (rUntilInt, untilIntEt) = numField("轮询间隔 ms (≥1)", defs.untilIntervalMs.toString())
        etUntilMax = untilMaxEt
        etUntilInt = untilIntEt
        defCard.addView(pairRow(rUntilMax, rUntilInt))

        defCard.addView(groupTitle("while 循环", 0xFF7C3AED.toInt()))
        val (rWhileR, whileREt) = numField("次数上限 (0=不限)", defs.whileMaxRounds.toString())
        val (rWhileT, whileTEt) = numField("时间上限 ms (0=不限)", defs.whileMaxTimeMs.toString())
        etWhileRounds = whileREt
        etWhileTime = whileTEt
        defCard.addView(pairRow(rWhileR, rWhileT))
        val (rWhileI, whileIEt) = numField("每轮间隔 ms (0=不等)", defs.whileIntervalMs.toString())
        val (rSnapThr, snapThrEt) = numField("快照默认阈值 (0.50~1.00)", fmt2(defs.snapThreshold), decimal = true)
        etWhileInt = whileIEt
        etSnapThr = snapThrEt
        defCard.addView(pairRow(rWhileI, rSnapThr))

        defCard.addView(groupTitle("连点 (multiTap)", 0xFF7C3AED.toInt()))
        val (rMultiC, multiCEt) = numField("连点次数 (≥1)", defs.multiTapCount.toString())
        val (rMultiI, multiIEt) = numField("连点间隔 ms (≥0)", defs.multiTapInterval.toString())
        etMultiCount = multiCEt
        etMultiInt = multiIEt
        defCard.addView(pairRow(rMultiC, rMultiI))

        // 底部保存 / 恢复默认按钮
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16f), 0, 0)
        }
        val btnReset = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "恢复默认"
            textSize = 14f
            isAllCaps = false
            cornerRadius = dp(12f)
            minimumHeight = dp(50f)
            setTextColor(colText)
            backgroundTintList = ColorStateList.valueOf(colSurface)
            strokeColor = ColorStateList.valueOf(colOutlineStroke)
            strokeWidth = dp(1.3f).coerceAtLeast(1)
            setOnClickListener { restoreDefaultFields() }
        }
        val btnSave = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = "保存参数"
            textSize = 14.5f
            isAllCaps = false
            cornerRadius = dp(12f)
            minimumHeight = dp(50f)
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(colPrimary)
            strokeColor = ColorStateList.valueOf(colPrimaryDark)
            strokeWidth = dp(1.2f).coerceAtLeast(1)
            setOnClickListener { validateAndSaveDefaults() }
        }
        btnRow.addView(btnReset, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        btnRow.addView(btnSave, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.3f).apply {
            marginStart = dp(10f)
        })
        defCard.addView(btnRow)

        root.addView(defCard, cardMargin(14f))

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun cardMargin(topDp: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(topDp)
        }

    private fun cardBox(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(colSurface, 14f, colDivider, 1.1f)
        setPadding(dp(16f), dp(14f), dp(16f), dp(16f))
        addView(tv(title, 15.5f, colText, bold = true))
        addView(View(this@SettingsActivity).apply {
            setBackgroundColor(colDividerSoft)
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1f).coerceAtLeast(1)).apply {
            topMargin = dp(8f)
            bottomMargin = dp(10f)
        })
    }

    private fun refreshThemeSelection() {
        val cur = AppPrefs.getThemeMode(this)
        for ((mode, btn) in themeBtns) {
            val active = mode == cur
            btn.setTextColor(if (active) Color.WHITE else colText)
            btn.background = if (active) {
                ripple(colPrimary, 10f, colPrimaryDark, 1.2f)
            } else {
                ripple(colSurfaceMuted, 10f, colDivider, 1f)
            }
        }
    }

    private fun saveBarScale(scale: Float) {
        AppPrefs.setBarScale(this, scale)
        ClickFlowService.instance?.rebuildBarForScale()
    }

    private fun renderBarPreview(scale: Float) {
        previewBox.removeAllViews()
        val sPx = { v: Float -> (v * scale * d + 0.5f).toInt().coerceAtLeast(1) }
        val sSp = { v: Float -> (v * scale).coerceIn(8.5f, 16f) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(sPx(8f), sPx(4f), sPx(8f), sPx(4f))
            background = GradientDrawable().apply {
                cornerRadius = sPx(18f).toFloat()
                setColor(BarUi.BG)
                setStroke(dp(1f).coerceAtLeast(1), BarUi.BG_STROKE)
            }
        }
        val playCircle = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(BarUi.ACCENT)
                setStroke(dp(1f).coerceAtLeast(1), 0x80FFFFFF.toInt())
            }
        }
        bar.addView(playCircle, LinearLayout.LayoutParams(sPx(24f), sPx(24f)).apply {
            marginEnd = sPx(6f)
        })
        bar.addView(TextView(this).apply {
            text = "编辑"
            textSize = sSp(11f)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            setPadding(sPx(4f), 0, sPx(4f), 0)
        })
        bar.addView(TextView(this).apply {
            text = "存档"
            textSize = sSp(11f)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            setPadding(sPx(4f), 0, sPx(4f), 0)
        })
        bar.addView(TextView(this).apply {
            text = "关闭"
            textSize = sSp(11f)
            setTextColor(BarUi.DANGER_TEXT)
            includeFontPadding = false
            setPadding(sPx(4f), 0, sPx(2f), 0)
        })
        previewBox.addView(bar, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun groupTitle(label: String, accentColor: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, dp(4f))
            addView(View(this@SettingsActivity).apply {
                background = rounded(accentColor, 2f)
            }, LinearLayout.LayoutParams(dp(4f), dp(14f)).apply {
                marginEnd = dp(7f)
            })
            addView(tv(label, 13f, colText, bold = true))
        }

    private fun numField(label: String, value: String, decimal: Boolean = false): Pair<LinearLayout, EditText> {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(label, 11.5f, colSub, bold = true).apply {
            setPadding(dp(2f), dp(6f), 0, dp(4f))
        })
        val et = EditText(this).apply {
            setText(value)
            textSize = 13.5f
            setTextColor(colText)
            setHintTextColor(colMuted)
            setSingleLine(true)
            minHeight = dp(44f)
            background = rounded(colSurfaceMuted, 10f, colDivider, 1.1f)
            inputType = if (decimal) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else {
                InputType.TYPE_CLASS_NUMBER
            }
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            setSelection(text.length)
        }
        col.addView(et)
        return col to et
    }

    private fun pairRow(left: View, right: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(right, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(10f)
        })
    }

    private fun switchRow(label: String, checked: Boolean): Switch = Switch(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(colText)
        isChecked = checked
        minHeight = dp(48f)
        setPadding(dp(12f), dp(8f), dp(10f), dp(8f))
        background = rounded(colSurfaceMuted, 10f, colDivider, 1f)
    }

    private fun restoreDefaultFields() {
        val d0 = AppPrefs.Defaults()
        AppPrefs.resetDefaults(this)
        etTapDur.setText(d0.tapDur.toString())
        etTapJit.setText(d0.tapJitter.toString())
        swTapBlock.isChecked = d0.tapBlocking
        etDragDur.setText(d0.dragDur.toString())
        etDelayMs.setText(d0.delayMs.toString())
        etUntilMax.setText(d0.untilMaxMs.toString())
        etUntilInt.setText(d0.untilIntervalMs.toString())
        etWhileRounds.setText(d0.whileMaxRounds.toString())
        etWhileTime.setText(d0.whileMaxTimeMs.toString())
        etWhileInt.setText(d0.whileIntervalMs.toString())
        etMultiCount.setText(d0.multiTapCount.toString())
        etMultiInt.setText(d0.multiTapInterval.toString())
        etSnapThr.setText(fmt2(d0.snapThreshold))
        Toast.makeText(this, "已恢复组件初始默认值", Toast.LENGTH_SHORT).show()
    }

    private fun validateAndSaveDefaults() {
        val tapDur = etTapDur.text.toString().trim().toIntOrNull()
        val tapJit = etTapJit.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val dragDur = etDragDur.text.toString().trim().toIntOrNull()
        val delayMs = etDelayMs.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val untilMax = etUntilMax.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val untilInt = etUntilInt.text.toString().trim().toIntOrNull()
        val whileR = etWhileRounds.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val whileT = etWhileTime.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val whileI = etWhileInt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val multiCount = etMultiCount.text.toString().trim().toIntOrNull()
        val multiInt = etMultiInt.text.toString().trim().ifEmpty { "0" }.toIntOrNull()
        val snapThr = etSnapThr.text.toString().trim().toFloatOrNull()

        val err = when {
            tapDur == null || tapDur < 1 -> "点击时长至少 1 ms"
            tapJit == null || tapJit < 0 -> "点击随机抖动需 ≥ 0"
            dragDur == null || dragDur < 1 -> "拖动时长至少 1 ms"
            delayMs == null || delayMs < 0 -> "delay 延时需 ≥ 0"
            untilMax == null || untilMax < 0 -> "delayUntil 超时需 ≥ 0"
            untilInt == null || untilInt < 1 -> "delayUntil 轮询间隔至少 1 ms"
            whileR == null || whileR < 0 -> "while 次数上限需 ≥ 0"
            whileT == null || whileT < 0 -> "while 时间上限需 ≥ 0"
            whileI == null || whileI < 0 -> "while 每轮间隔需 ≥ 0"
            multiCount == null || multiCount < 1 -> "连点次数至少 1 次"
            multiInt == null || multiInt < 0 -> "连点间隔需 ≥ 0"
            snapThr == null || snapThr < 0.50f || snapThr > 1.00f -> "快照默认阈值需在 0.50 ~ 1.00 之间"
            else -> null
        }
        if (err != null) {
            Toast.makeText(this, err, Toast.LENGTH_SHORT).show()
            return
        }
        AppPrefs.saveDefaults(
            this,
            AppPrefs.Defaults(
                tapDur = tapDur!!,
                tapJitter = tapJit!!,
                tapBlocking = swTapBlock.isChecked,
                dragDur = dragDur!!,
                delayMs = delayMs!!,
                untilMaxMs = untilMax!!,
                untilIntervalMs = untilInt!!,
                whileMaxRounds = whileR!!,
                whileMaxTimeMs = whileT!!,
                whileIntervalMs = whileI!!,
                multiTapCount = multiCount!!,
                multiTapInterval = multiInt!!,
                snapThreshold = snapThr!!
            )
        )
        Toast.makeText(this, "组件默认参数已保存", Toast.LENGTH_SHORT).show()
    }

    private fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)
}
