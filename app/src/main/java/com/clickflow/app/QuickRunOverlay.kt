package com.clickflow.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * 长按悬浮球「开始」键弹出的快捷运行设置面板：
 * 允许用户临时指定运行轮数上限、最长运行时长或终止条件（快照 / 计数变量 / 布尔事件）后直接启动，
 * 不修改原脚本积木内部的任何配置。
 */
class QuickRunOverlay(
    private val svc: ClickFlowService,
    private val wm: WindowManager
) {
    private var rootView: View? = null

    private data class Palette(
        val scrim: Int,
        val cardBg: Int,
        val cardStroke: Int,
        val divider: Int,
        val text: Int,
        val sub: Int,
        val muted: Int,
        val inputBg: Int,
        val inputStroke: Int,
        val chipBg: Int,
        val chipFg: Int,
        val chipStroke: Int,
        val chipActiveBg: Int,
        val chipActiveFg: Int,
        val chipActiveStroke: Int,
        val btnBg: Int
    )

    private fun palette(): Palette = if (AppPrefs.isDark(svc)) {
        Palette(
            scrim = 0xCC04070C.toInt(),
            cardBg = 0xFF16202E.toInt(),
            cardStroke = 0xFF475569.toInt(),
            divider = 0xFF334155.toInt(),
            text = 0xFFF1F5F9.toInt(),
            sub = 0xFFCBD5E1.toInt(),
            muted = 0xFF94A3B8.toInt(),
            inputBg = 0xFF0F172A.toInt(),
            inputStroke = 0xFF475569.toInt(),
            chipBg = 0xFF1E293B.toInt(),
            chipFg = 0xFFCBD5E1.toInt(),
            chipStroke = 0xFF334155.toInt(),
            chipActiveBg = 0xFF1D4ED8.toInt(),
            chipActiveFg = Color.WHITE,
            chipActiveStroke = 0xFF60A5FA.toInt(),
            btnBg = 0xFF1E293B.toInt()
        )
    } else {
        Palette(
            scrim = 0xB30B1118.toInt(),
            cardBg = Color.WHITE,
            cardStroke = 0xFF94A3B8.toInt(),
            divider = 0xFFE2E8F0.toInt(),
            text = 0xFF0F172A.toInt(),
            sub = 0xFF334155.toInt(),
            muted = 0xFF64748B.toInt(),
            inputBg = 0xFFF8FAFC.toInt(),
            inputStroke = 0xFFCBD5E1.toInt(),
            chipBg = 0xFFF1F5F9.toInt(),
            chipFg = 0xFF334155.toInt(),
            chipStroke = 0xFFCBD5E1.toInt(),
            chipActiveBg = 0xFF2563EB.toInt(),
            chipActiveFg = Color.WHITE,
            chipActiveStroke = 0xFF1D4ED8.toInt(),
            btnBg = 0xFFF1F5F9.toInt()
        )
    }

    val isShowing: Boolean get() = rootView != null

    fun dismiss() {
        val v = rootView ?: return
        try { wm.removeView(v) } catch (_: Throwable) {}
        rootView = null
    }

    fun show(
        flow: Flow,
        flowKey: String = flow.name.ifBlank { "_default" },
        onStart: (RunOptions) -> Unit
    ) {
        dismiss()
        val pal = palette()
        val d = svc.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val (_, shi) = svc.displaySize()

        var opts = loadLastOptions(flowKey)

        val root = FrameLayout(svc).apply {
            setBackgroundColor(pal.scrim)
            setPadding(px(16f), px(28f), px(16f), px(20f))
            isClickable = true
            setOnClickListener { dismiss() }
        }

        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                setColor(pal.cardBg)
                setStroke(px(1.2f).coerceAtLeast(1), pal.cardStroke)
            }
            setPadding(px(16f), px(14f), px(16f), px(14f))
            isClickable = true
            setOnClickListener { }
        }

        // 标题栏
        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(View(svc).apply {
            background = GradientDrawable().apply {
                cornerRadius = px(2f).toFloat()
                setColor(0xFF2563EB.toInt())
            }
        }, LinearLayout.LayoutParams(px(4f), px(20f)).apply { marginEnd = px(9f) })
        val titleCol = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(svc).apply {
            text = "快捷运行设置"
            textSize = 16f
            setTextColor(pal.text)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        })
        titleCol.addView(TextView(svc).apply {
            text = "临时生效，不修改积木内部配置"
            textSize = 11.5f
            setTextColor(pal.muted)
            setPadding(0, px(2f), 0, 0)
        })
        head.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(svc).apply {
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(pal.sub)
            background = GradientDrawable().apply {
                cornerRadius = px(14f).toFloat()
                setColor(pal.btnBg)
                setStroke(px(1f).coerceAtLeast(1), pal.cardStroke)
            }
            minWidth = px(32f)
            minHeight = px(32f)
            setOnClickListener { dismiss() }
        })
        card.addView(head)

        card.addView(
            View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)).apply {
                topMargin = px(10f)
                bottomMargin = px(8f)
            }
        )

        fun sectionTitle(label: String) = TextView(svc).apply {
            text = label
            textSize = 12.5f
            setTextColor(pal.sub)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, px(8f), 0, px(6f))
        }

        fun makeChip(label: String, selected: Boolean, onTap: () -> Unit): TextView = TextView(svc).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(if (selected) pal.chipActiveFg else pal.chipFg)
            if (selected) setTypeface(typeface, Typeface.BOLD)
            setPadding(px(11f), px(7f), px(11f), px(7f))
            minHeight = px(34f)
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(if (selected) pal.chipActiveBg else pal.chipBg)
                setStroke(px(1f).coerceAtLeast(1), if (selected) pal.chipActiveStroke else pal.chipStroke)
            }
            setOnClickListener { onTap() }
        }

        fun makeEdit(hintText: String, value: String, decimal: Boolean = false): EditText = EditText(svc).apply {
            hint = hintText
            setText(value)
            setTextColor(pal.text)
            setHintTextColor(pal.muted)
            textSize = 13.5f
            inputType = if (decimal) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            } else {
                InputType.TYPE_CLASS_NUMBER
            }
            setPadding(px(10f), px(7f), px(10f), px(7f))
            background = GradientDrawable().apply {
                cornerRadius = px(9f).toFloat()
                setColor(pal.inputBg)
                setStroke(px(1f).coerceAtLeast(1), pal.inputStroke)
            }
        }

        val body = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }

        // 1. 运行轮数
        body.addView(sectionTitle("运行轮数上限（0 = 按脚本自身运行）"))
        body.addView(TextView(svc).apply {
            text = "若脚本无外层循环，设为多轮或配置终止条件时也会自动循环执行"
            textSize = 11f
            setTextColor(pal.muted)
            setPadding(0, 0, 0, px(5f))
        })
        val etRounds = makeEdit("0 表示不限轮数", opts.maxRounds.toString())
        val roundsRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val roundPresets = listOf(0 to "不限", 1 to "1轮", 5 to "5轮", 10 to "10轮", 50 to "50轮")
        fun rebuildRoundChips() {
            roundsRow.removeAllViews()
            val cur = etRounds.text.toString().trim().toIntOrNull() ?: 0
            roundPresets.forEachIndexed { idx, (v, lbl) ->
                roundsRow.addView(makeChip(lbl, cur == v) {
                    etRounds.setText(v.toString())
                    rebuildRoundChips()
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = px(6f)
                })
            }
        }
        rebuildRoundChips()
        body.addView(roundsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(etRounds, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(7f)
        })

        // 2. 运行时长上限
        body.addView(sectionTitle("最长运行时长（秒，0 = 不限时）"))
        val initSec = if (opts.maxTimeMs > 0) (opts.maxTimeMs / 1000).coerceAtLeast(1) else 0
        val etSecs = makeEdit("0 表示不限时长", initSec.toString())
        val timeRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val timePresets = listOf(0 to "不限", 30 to "30秒", 60 to "1分", 300 to "5分", 900 to "15分")
        fun rebuildTimeChips() {
            timeRow.removeAllViews()
            val cur = etSecs.text.toString().trim().toIntOrNull() ?: 0
            timePresets.forEachIndexed { idx, (v, lbl) ->
                timeRow.addView(makeChip(lbl, cur == v) {
                    etSecs.setText(v.toString())
                    rebuildTimeChips()
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = px(6f)
                })
            }
        }
        rebuildTimeChips()
        body.addView(timeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(etSecs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(7f)
        })

        // 3. 终止条件
        body.addView(sectionTitle("终止条件（满足后自动停止）"))
        val condTabRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val condDetailContainer = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(8f), 0, 0)
        }

        var varNameEdit: EditText? = null
        var varValEdit: EditText? = null

        fun syncEditsIntoOpts() {
            val r = (etRounds.text.toString().trim().toLongOrNull() ?: 0L).coerceIn(0L, 999_999L).toInt()
            val s = (etSecs.text.toString().trim().toLongOrNull() ?: 0L).coerceIn(0L, 604_800L).toInt()
            opts = opts.copy(
                maxRounds = r,
                maxTimeMs = s * 1000,
                stopVarName = varNameEdit?.text?.toString()?.trim() ?: opts.stopVarName,
                stopCmpValue = varValEdit?.text?.toString()?.trim()?.toDoubleOrNull() ?: opts.stopCmpValue
            )
        }

        fun rebuildCondDetail() {
            condDetailContainer.removeAllViews()
            varNameEdit = null
            varValEdit = null
            when (opts.stopCondKind) {
                "none" -> {
                    condDetailContainer.addView(TextView(svc).apply {
                        text = "不设置额外终止条件，仅按上方轮数/时长或脚本自身逻辑结束。"
                        textSize = 12f
                        setTextColor(pal.muted)
                    })
                }
                "snap" -> {
                    // 检测到 / 未检测到切换
                    val negRow = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
                    negRow.addView(makeChip("检测到时终止", !opts.stopNotFound) {
                        opts = opts.copy(stopNotFound = false)
                        rebuildCondDetail()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    negRow.addView(makeChip("未检测到时终止", opts.stopNotFound) {
                        opts = opts.copy(stopNotFound = true)
                        rebuildCondDetail()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = px(8f)
                    })
                    condDetailContainer.addView(negRow)

                    if (flow.snapshots.isEmpty()) {
                        condDetailContainer.addView(TextView(svc).apply {
                            text = "当前脚本暂无快照（可先在编辑层采集快照）"
                            textSize = 12.5f
                            setTextColor(0xFFEA580C.toInt())
                            setPadding(0, px(8f), 0, 0)
                        })
                    } else {
                        if (opts.stopSnapId.isBlank() || flow.snapshots.none { it.id == opts.stopSnapId }) {
                            opts = opts.copy(stopSnapId = flow.snapshots.first().id)
                        }
                        for (snap in flow.snapshots) {
                            val nm = snap.name.ifBlank { snap.id }
                            condDetailContainer.addView(makeChip("快照：$nm", opts.stopSnapId == snap.id) {
                                opts = opts.copy(stopSnapId = snap.id)
                                rebuildCondDetail()
                            }.apply {
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = px(6f)
                            })
                        }
                    }
                }
                "var" -> {
                    val etNm = makeEdit("输入变量名（或点选下方已有变量）", opts.stopVarName)
                    etNm.inputType = InputType.TYPE_CLASS_TEXT
                    varNameEdit = etNm
                    condDetailContainer.addView(etNm, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

                    if (flow.variables.isNotEmpty()) {
                        val vRow = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
                        flow.variables.take(4).forEachIndexed { idx, v ->
                            vRow.addView(makeChip(v.name, opts.stopVarName == v.name) {
                                syncEditsIntoOpts()
                                opts = opts.copy(stopVarName = v.name)
                                rebuildCondDetail()
                            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (idx > 0) marginStart = px(6f)
                            })
                        }
                        condDetailContainer.addView(vRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = px(6f)
                        })
                    }

                    // 比较目标：数值 vs 运行次数
                    val modeRow = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
                    modeRow.addView(makeChip("比较变量数值", opts.stopVarTargetMode != "runs") {
                        syncEditsIntoOpts()
                        opts = opts.copy(stopVarTargetMode = "value")
                        rebuildCondDetail()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    modeRow.addView(makeChip("比较运行次数", opts.stopVarTargetMode == "runs") {
                        syncEditsIntoOpts()
                        opts = opts.copy(stopVarTargetMode = "runs")
                        rebuildCondDetail()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = px(8f)
                    })
                    condDetailContainer.addView(modeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = px(7f)
                    })

                    // 比较符
                    val opRow = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
                    ScriptLogic.CMP_OPS.forEachIndexed { idx, op ->
                        opRow.addView(makeChip(op, opts.stopCmpOp == op) {
                            syncEditsIntoOpts()
                            opts = opts.copy(stopCmpOp = op)
                            rebuildCondDetail()
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = px(4f)
                        })
                    }
                    condDetailContainer.addView(opRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = px(7f)
                    })

                    val etVal = makeEdit("目标数值", ScriptLogic.formatNum(opts.stopCmpValue), decimal = true)
                    varValEdit = etVal
                    condDetailContainer.addView(etVal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = px(7f)
                    })
                }
                "event" -> {
                    val negRow = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
                    negRow.addView(makeChip("事件成立时终止", !opts.stopNotFound) {
                        opts = opts.copy(stopNotFound = false)
                        rebuildCondDetail()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    negRow.addView(makeChip("事件不成立时终止", opts.stopNotFound) {
                        opts = opts.copy(stopNotFound = true)
                        rebuildCondDetail()
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = px(8f)
                    })
                    condDetailContainer.addView(negRow)

                    if (flow.events.isEmpty()) {
                        condDetailContainer.addView(TextView(svc).apply {
                            text = "当前脚本暂无布尔事件（可在编程页「其他」分区新建事件）"
                            textSize = 12.5f
                            setTextColor(0xFFEA580C.toInt())
                            setPadding(0, px(8f), 0, 0)
                        })
                    } else {
                        if (opts.stopEventId.isBlank() || flow.events.none { it.id == opts.stopEventId }) {
                            opts = opts.copy(stopEventId = flow.events.first().id)
                        }
                        for (ev in flow.events) {
                            val nm = ev.name.ifBlank { ev.id }
                            condDetailContainer.addView(makeChip("事件：$nm", opts.stopEventId == ev.id) {
                                opts = opts.copy(stopEventId = ev.id)
                                rebuildCondDetail()
                            }.apply {
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = px(6f)
                            })
                        }
                    }
                }
            }
        }

        val condModes = listOf("none" to "无", "snap" to "快照", "var" to "计数变量", "event" to "布尔事件")
        fun rebuildCondTabs() {
            condTabRow.removeAllViews()
            condModes.forEachIndexed { idx, (k, lbl) ->
                condTabRow.addView(makeChip(lbl, opts.stopCondKind == k) {
                    syncEditsIntoOpts()
                    opts = opts.copy(stopCondKind = k)
                    rebuildCondTabs()
                    rebuildCondDetail()
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = px(6f)
                })
            }
        }
        rebuildCondTabs()
        rebuildCondDetail()
        body.addView(condTabRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(condDetailContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = object : ScrollView(svc) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = (shi * 0.54f).toInt().coerceAtLeast(px(180f))
                val hSpec = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, hSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            addView(body)
        }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 底部操作按钮
        card.addView(
            View(svc).apply { setBackgroundColor(pal.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1f).coerceAtLeast(1)).apply {
                topMargin = px(10f)
                bottomMargin = px(10f)
            }
        )

        val footer = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        footer.addView(TextView(svc).apply {
            text = "重置"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(pal.sub)
            setPadding(px(14f), px(9f), px(14f), px(9f))
            background = GradientDrawable().apply {
                cornerRadius = px(10f).toFloat()
                setColor(pal.chipBg)
                setStroke(px(1f).coerceAtLeast(1), pal.chipStroke)
            }
            setOnClickListener {
                opts = RunOptions()
                etRounds.setText("0")
                etSecs.setText("0")
                rebuildRoundChips()
                rebuildTimeChips()
                rebuildCondTabs()
                rebuildCondDetail()
            }
        })
        footer.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        footer.addView(TextView(svc).apply {
            text = "按此设置运行"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(18f), px(10f), px(18f), px(10f))
            background = GradientDrawable().apply {
                cornerRadius = px(11f).toFloat()
                setColor(0xFF2563EB.toInt())
            }
            setOnClickListener {
                syncEditsIntoOpts()
                if (opts.stopCondKind == "snap" && opts.stopSnapId.isBlank()) {
                    svc.toastX("请先选择要作为终止条件的快照，或切回「无」")
                    return@setOnClickListener
                }
                if (opts.stopCondKind == "var" && opts.stopVarName.isBlank()) {
                    svc.toastX("请输入或选择要监听的变量名，或切回「无」")
                    return@setOnClickListener
                }
                if (opts.stopCondKind == "event" && opts.stopEventId.isBlank()) {
                    svc.toastX("请先选择要作为终止条件的布尔事件，或切回「无」")
                    return@setOnClickListener
                }
                saveLastOptions(flowKey, opts)
                dismiss()
                onStart(opts)
            }
        })
        card.addView(footer)

        val (swi, _) = svc.displaySize()
        val cardW = (swi - px(32f)).coerceAtMost(px(360f))
        root.addView(
            card,
            FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        try {
            wm.addView(root, lp)
            rootView = root
        } catch (t: Throwable) {
            svc.toastX("弹出运行设置失败: ${t.message}")
        }
    }

    private fun loadLastOptions(flowKey: String): RunOptions {
        val key = flowKey.ifBlank { "_default" }
        val raw = svc.getSharedPreferences("cf_quick_run", Context.MODE_PRIVATE)
            .getString(key, null) ?: return RunOptions()
        return try {
            val o = JSONObject(raw)
            val rawKind = o.optString("stopCondKind", "none")
            val kind = if (rawKind in setOf("none", "snap", "var", "event")) rawKind else "none"
            RunOptions(
                maxRounds = o.optInt("maxRounds", 0).coerceIn(0, 999_999),
                maxTimeMs = o.optInt("maxTimeMs", 0).coerceIn(0, 604_800_000),
                stopCondKind = kind,
                stopNotFound = o.optBoolean("stopNotFound", false),
                stopSnapId = o.optString("stopSnapId", ""),
                stopThresholdOverride = o.optDouble("stopThresholdOverride", 0.0).toFloat(),
                stopVarName = o.optString("stopVarName", ""),
                stopVarTargetMode = o.optString("stopVarTargetMode", "value").let { if (it == "runs") "runs" else "value" },
                stopCmpOp = ScriptLogic.normalizeCmpOp(o.optString("stopCmpOp", ">=")),
                stopCmpValue = o.optDouble("stopCmpValue", 0.0),
                stopEventId = o.optString("stopEventId", "")
            )
        } catch (_: Throwable) {
            RunOptions()
        }
    }

    private fun saveLastOptions(flowKey: String, opts: RunOptions) {
        try {
            val key = flowKey.ifBlank { "_default" }
            val o = JSONObject().apply {
                put("maxRounds", opts.maxRounds)
                put("maxTimeMs", opts.maxTimeMs)
                put("stopCondKind", opts.stopCondKind)
                put("stopNotFound", opts.stopNotFound)
                put("stopSnapId", opts.stopSnapId)
                put("stopThresholdOverride", opts.stopThresholdOverride.toDouble())
                put("stopVarName", opts.stopVarName)
                put("stopVarTargetMode", opts.stopVarTargetMode)
                put("stopCmpOp", opts.stopCmpOp)
                put("stopCmpValue", opts.stopCmpValue)
                put("stopEventId", opts.stopEventId)
            }
            svc.getSharedPreferences("cf_quick_run", Context.MODE_PRIVATE)
                .edit()
                .putString(key, o.toString())
                .apply()
        } catch (_: Throwable) {
        }
    }
}
