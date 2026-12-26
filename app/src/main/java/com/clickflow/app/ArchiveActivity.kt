package com.clickflow.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 独立存档页：
 *  - 读档 / 换档：读档即把该存档设为当前工作流程，并弹出悬浮球；
 *  - 改积木：读档后直接打开编程页；
 *  - 保存当前：把工作流程立即写回当前绑定存档；未绑定时转为「另存为」（新空档也在这里首次存档）。
 */
class ArchiveActivity : AppCompatActivity() {

    private lateinit var store: FlowStore
    private lateinit var tabScripts: TextView
    private lateinit var tabFuncs: TextView
    private lateinit var tvCurrent: TextView
    private lateinit var tvCurrentMeta: TextView
    private lateinit var btnExitFuncEdit: com.google.android.material.button.MaterialButton
    private lateinit var btnSaveCurrent: com.google.android.material.button.MaterialButton
    private lateinit var tvListTitle: TextView
    private lateinit var tvCount: TextView
    private lateinit var archiveList: LinearLayout
    private var showFuncs = false
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float): Int = (v * d + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = FlowStore(this)
        setContentView(R.layout.activity_archive)
        tabScripts = findViewById(R.id.tabScripts)
        tabFuncs = findViewById(R.id.tabFuncs)
        tvCurrent = findViewById(R.id.tvCurrent)
        tvCurrentMeta = findViewById(R.id.tvCurrentMeta)
        btnExitFuncEdit = findViewById(R.id.btnExitFuncEdit)
        btnSaveCurrent = findViewById(R.id.btnSaveCurrent)
        tvListTitle = findViewById(R.id.tvListTitle)
        tvCount = findViewById(R.id.tvCount)
        archiveList = findViewById(R.id.archiveList)
        findViewById<TextView>(R.id.tvBack).setOnClickListener { goHome() }
        tabScripts.setOnClickListener { if (showFuncs) { showFuncs = false; refresh() } }
        tabFuncs.setOnClickListener { if (!showFuncs) { showFuncs = true; refresh() } }
        btnExitFuncEdit.setOnClickListener {
            if (!guardIdle("切回脚本")) return@setOnClickListener
            store.exitFuncEditing()
            refresh()
        }
        btnSaveCurrent.setOnClickListener {
            if (showFuncs) createFuncDialog() else saveCurrent()
        }
        if (store.editingFuncId != null) showFuncs = true
        refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        ClickFlowService.instance?.onOwnUi(this, true)
        refresh()
    }

    override fun onPause() {
        ClickFlowService.instance?.onOwnUi(this, false)
        super.onPause()
    }

    /** 从悬浮条直接打开时本页是任务根，‹ 主页 需要显式拉起 MainActivity；从主页进来则普通返回 */
    private fun goHome() {
        if (!isTaskRoot) {
            finish()
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    // ---------------- 页面刷新 ----------------

    private fun refreshTabUi() {
        val fnColor = 0xFFDB2777.toInt()
        val primary = getColor(R.color.cf_primary)
        val sub = getColor(R.color.cf_text_secondary)
        fun tabBg(active: Boolean, color: Int): GradientDrawable = GradientDrawable().apply {
            cornerRadius = dp(10f).toFloat()
            setColor(if (active) color else Color.TRANSPARENT)
        }
        tabScripts.background = tabBg(!showFuncs, primary)
        tabScripts.setTextColor(if (!showFuncs) Color.WHITE else sub)
        tabFuncs.background = tabBg(showFuncs, fnColor)
        tabFuncs.setTextColor(if (showFuncs) Color.WHITE else sub)
    }

    private fun refresh() {
        refreshTabUi()
        val flow = store.load()
        val editingFn = store.editingFuncInfo()
        val info = store.activeInfo()
        val activeKey = store.activeKey
        if (editingFn != null) {
            tvCurrent.text = "func「${editingFn.name}」（正在悬浮采样）"
            tvCurrentMeta.text = "${editingFn.components} 素材 · ${editingFn.cards} 积木 · 修改将实时同步到所有脚本"
            btnExitFuncEdit.visibility = View.VISIBLE
        } else {
            tvCurrent.text = if (info != null) info.name else "工作副本（未绑定存档）"
            tvCurrentMeta.text = buildString {
                append("${flow.points.size + flow.snapshots.size} 素材 · ${FlowStore.countCards(flow.program)} 积木")
                if (info != null) append(" · 已绑定")
                else append(" · 未绑定")
            }
            btnExitFuncEdit.visibility = View.GONE
        }

        val fnColor = 0xFFDB2777.toInt()
        val fnDark = 0xFF9D174D.toInt()
        if (showFuncs) {
            btnSaveCurrent.text = "＋ 新建全局 func"
            btnSaveCurrent.backgroundTintList = android.content.res.ColorStateList.valueOf(fnColor)
            btnSaveCurrent.strokeColor = android.content.res.ColorStateList.valueOf(fnDark)
            tvListTitle.text = "全部全局 func（所有脚本共用）"
            val funcs = try { store.listFuncs() } catch (_: Throwable) { emptyList() }
            tvCount.text = "${funcs.size} 个"
            archiveList.removeAllViews()
            if (funcs.isEmpty()) {
                archiveList.addView(TextView(this).apply {
                    text = "暂无全局 func\n点击上方「＋ 新建全局 func」创建所有脚本共用的子流程"
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(getColor(R.color.cf_text_muted))
                    setLineSpacing(dp(4f).toFloat(), 1f)
                    setPadding(dp(8f), dp(22f), dp(8f), dp(22f))
                })
                return
            }
            funcs.forEachIndexed { i, fn ->
                if (i > 0) {
                    archiveList.addView(View(this).apply { setBackgroundColor(getColor(R.color.cf_divider)) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)))
                }
                archiveList.addView(funcRow(fn, editingFn?.id))
            }
            return
        }

        btnSaveCurrent.text = "保存当前"
        btnSaveCurrent.backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.cf_primary))
        btnSaveCurrent.strokeColor = android.content.res.ColorStateList.valueOf(getColor(R.color.cf_primary_dark))
        tvListTitle.text = "全部存档"

        val saves = try { store.listSaves() } catch (_: Throwable) { emptyList() }
        tvCount.text = "${saves.size} 个"
        archiveList.removeAllViews()
        if (saves.isEmpty()) {
            archiveList.addView(TextView(this).apply {
                text = "暂无存档\n点击上方「保存当前」创建第一个流程存档"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.cf_text_muted))
                setLineSpacing(dp(4f).toFloat(), 1f)
                setPadding(dp(8f), dp(22f), dp(8f), dp(22f))
            })
            return
        }
        saves.forEachIndexed { i, s ->
            if (i > 0) {
                archiveList.addView(View(this).apply { setBackgroundColor(getColor(R.color.cf_divider)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)))
            }
            archiveList.addView(saveRow(s, activeKey))
        }
    }

    private fun saveLabel(s: FlowStore.SaveInfo): String =
        if (s.key == FlowStore.AUTO_KEY) "自动备份 · ${s.name}" else s.name

    private fun saveRow(s: FlowStore.SaveInfo, activeKey: String?): LinearLayout {
        val isAuto = s.key == FlowStore.AUTO_KEY
        val isActive = !isAuto && s.key == activeKey
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), dp(2f), dp(10f))
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = saveLabel(s)
            textSize = 14.5f
            setTextColor(getColor(R.color.cf_text))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (isActive) titleRow.addView(badge("当前存档"))
        if (isAuto) titleRow.addView(badge("读档前备份"))
        wrap.addView(titleRow)

        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        wrap.addView(TextView(this).apply {
            text = "${s.components} 素材 · ${s.cards} 积木 · ${fmt.format(Date(s.savedAt))}"
            textSize = 11.5f
            setTextColor(getColor(R.color.cf_text_muted))
            setPadding(0, dp(3f), 0, dp(9f))
        })

        val ops = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun addOp(v: TextView) {
            v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8f)
            }
            ops.addView(v)
        }
        val primaryFg = getColor(R.color.cf_primary_ink)
        val primaryBg = getColor(R.color.cf_primary_soft)
        val primaryBorder = getColor(R.color.cf_primary_border)
        val mutedFg = getColor(R.color.cf_text)
        val mutedBg = getColor(R.color.cf_surface_muted)
        val mutedBorder = getColor(R.color.cf_btn_outline_stroke)
        val dangerFg = getColor(R.color.cf_danger_fg)
        val dangerBg = getColor(R.color.cf_danger_bg)
        val dangerBorder = getColor(R.color.cf_danger_border)
        if (isAuto) {
            addOp(pill("读档", primaryFg, primaryBg, primaryBorder) { confirmLoad(s, false) })
        } else {
            if (!isActive) addOp(pill("读档", primaryFg, primaryBg, primaryBorder) { confirmLoad(s, false) })
            addOp(pill("改积木", primaryFg, primaryBg, primaryBorder) {
                if (isActive) openProgramming() else confirmLoad(s, true)
            })
            addOp(pill("改名", mutedFg, mutedBg, mutedBorder) { renameDialog(s) })
            addOp(pill("删除", dangerFg, dangerBg, dangerBorder) { confirmDelete(s) })
        }
        wrap.addView(ops)
        return wrap
    }

    private fun badge(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 10.5f
        setTextColor(getColor(R.color.cf_primary_ink))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
        background = GradientDrawable().apply {
            cornerRadius = dp(99f).toFloat()
            setColor(getColor(R.color.cf_primary_soft))
            setStroke(dp(1.2f).coerceAtLeast(1), getColor(R.color.cf_primary_border))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6f)
        }
    }

    private fun pill(label: String, fg: Int, bg: Int, border: Int, onTap: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(fg)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = dp(34f)
        setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
        val shape = GradientDrawable().apply {
            cornerRadius = dp(10f).toFloat()
            setColor(bg)
            setStroke(dp(1.2f).coerceAtLeast(2), border)
        }
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf((fg and 0x00FFFFFF) or 0x22000000),
            shape,
            shape
        )
        isClickable = true
        setOnClickListener { onTap() }
    }

    // ---------------- 操作 ----------------

    private fun guardIdle(what: String): Boolean {
        val svc = ClickFlowService.instance
        if (svc?.isRunning == true) { toast("正在运行，先停下来再$what"); return false }
        if (svc?.isEditing == true) { toast("正在编辑中，先点「完成」或「退出」再$what"); return false }
        return true
    }

    private fun funcRow(fn: FlowStore.FuncInfo, editingId: String?): LinearLayout {
        val isEditingNow = fn.id == editingId
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), dp(2f), dp(10f))
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = fn.name
            textSize = 14.5f
            setTextColor(getColor(R.color.cf_text))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (isEditingNow) titleRow.addView(badge("正在悬浮采样"))
        wrap.addView(titleRow)

        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        wrap.addView(TextView(this).apply {
            text = "${fn.components} 素材 · ${fn.cards} 积木 · ${fmt.format(Date(fn.updatedAt))}"
            textSize = 11.5f
            setTextColor(getColor(R.color.cf_text_muted))
            setPadding(0, dp(3f), 0, dp(9f))
        })

        val ops = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun addOp(v: TextView) {
            v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8f)
            }
            ops.addView(v)
        }
        val primaryFg = getColor(R.color.cf_primary_ink)
        val primaryBg = getColor(R.color.cf_primary_soft)
        val primaryBorder = getColor(R.color.cf_primary_border)
        val mutedFg = getColor(R.color.cf_text)
        val mutedBg = getColor(R.color.cf_surface_muted)
        val mutedBorder = getColor(R.color.cf_btn_outline_stroke)
        val dangerFg = getColor(R.color.cf_danger_fg)
        val dangerBg = getColor(R.color.cf_danger_bg)
        val dangerBorder = getColor(R.color.cf_danger_border)

        addOp(pill("采样", primaryFg, primaryBg, primaryBorder) {
            if (!guardIdle("进入 func 采样")) return@pill
            if (store.loadFuncForEditing(fn.id)) {
                refresh()
                val svc = ClickFlowService.instance
                if (svc != null) svc.showBar()
                else toast("请先在主页开启无障碍服务，再点「开始」采样")
            } else {
                toast("加载 func 失败")
            }
        })
        addOp(pill("改积木", primaryFg, primaryBg, primaryBorder) {
            startActivity(Intent(this, ProgrammingActivity::class.java).putExtra(ProgrammingActivity.EXTRA_FUNC_ID, fn.id))
        })
        addOp(pill("改名", mutedFg, mutedBg, mutedBorder) { renameFuncDialog(fn) })
        addOp(pill("删除", dangerFg, dangerBg, dangerBorder) { confirmDeleteFunc(fn) })
        wrap.addView(ops)
        return wrap
    }

    private fun createFuncDialog() {
        val textCol = getColor(R.color.cf_text)
        val inputBg = getColor(R.color.cf_surface_muted)
        val cardBorder = getColor(R.color.cf_divider)
        val fnColor = 0xFFDB2777.toInt()
        val fnDark = 0xFF9D174D.toInt()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(store.uniqueFuncName("新 func"))
            hint = "如：关弹窗、领奖励"
            textSize = 14.5f
            setTextColor(textCol)
            setSingleLine(true)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(inputBg)
                setStroke(dp(1.2f).coerceAtLeast(1), cardBorder)
            }
            setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
            setSelection(text.length)
        }
        showArchiveCardDialog(
            title = "新建全局 func",
            accent = fnColor,
            buildBody = { card, _ ->
                card.addView(input, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12f) })
            },
            confirmText = "创建",
            confirmBg = fnColor,
            confirmStroke = fnDark
        ) { dismiss ->
            val raw = input.text.toString().trim()
            when {
                raw.isEmpty() -> toast("func 名称不能为空")
                raw.length > 36 -> toast("func 名称最多 36 字")
                FlowStore.isReservedName(raw) -> toast("不能使用保留名称「$raw」")
                store.createFunc(raw) != null -> {
                    dismiss()
                    refresh()
                }
                else -> toast("创建失败")
            }
        }
    }

    private fun renameFuncDialog(fn: FlowStore.FuncInfo) {
        val textCol = getColor(R.color.cf_text)
        val inputBg = getColor(R.color.cf_surface_muted)
        val cardBorder = getColor(R.color.cf_divider)
        val fnColor = 0xFFDB2777.toInt()
        val fnDark = 0xFF9D174D.toInt()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(fn.name)
            textSize = 14.5f
            setTextColor(textCol)
            setSingleLine(true)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(inputBg)
                setStroke(dp(1.2f).coerceAtLeast(1), cardBorder)
            }
            setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
            setSelection(text.length)
        }
        showArchiveCardDialog(
            title = "重命名 func",
            accent = fnColor,
            buildBody = { card, _ ->
                card.addView(input, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12f) })
            },
            confirmText = "改名",
            confirmBg = fnColor,
            confirmStroke = fnDark
        ) { dismiss ->
            val name = input.text.toString().trim()
            when {
                name.isEmpty() -> toast("func 名称不能为空")
                name.length > 36 -> toast("func 名称最多 36 字")
                FlowStore.isReservedName(name) -> toast("不能使用保留名称「$name」")
                name == fn.name -> dismiss()
                store.funcExistsName(name, excludeId = fn.id) -> toast("已有同名 func「$name」")
                store.renameFunc(fn.id, name) -> {
                    dismiss()
                    refresh()
                }
                else -> toast("改名失败")
            }
        }
    }

    private fun confirmDeleteFunc(fn: FlowStore.FuncInfo) {
        if (!guardIdle("删除")) return
        showArchiveCardDialog(
            title = "删除 func「${fn.name}」？",
            accent = 0xFFDC2626.toInt(),
            buildBody = { card, _ ->
                card.addView(TextView(this).apply {
                    text = "删除后不可恢复，所有调用该 func 的脚本积木将失效。"
                    textSize = 13f
                    setTextColor(getColor(R.color.cf_text_secondary))
                    setLineSpacing(dp(3f).toFloat(), 1f)
                    setPadding(dp(2f), dp(12f), dp(2f), dp(2f))
                })
            },
            confirmText = "删除",
            confirmBg = 0xFFDC2626.toInt(),
            confirmStroke = 0xFF991B1B.toInt()
        ) { dismiss ->
            if (!store.deleteFunc(fn.id)) toast("删除失败")
            dismiss()
            refresh()
        }
    }

    private fun saveCurrent() {
        if (store.editingFuncId != null) {
            store.save(store.load())
            refresh()
            toast("已保存当前 func")
            return
        }
        val info = store.activeInfo()
        if (info != null) {
            if (store.saveToActive()) {
                refresh()
            } else {
                toast("保存失败")
            }
            return
        }
        saveAsDialog()
    }

    private fun saveAsDialog() {
        val cur = store.load()
        val saves = try {
            store.listSaves().filter { it.key != FlowStore.AUTO_KEY && it.key != FlowStore.PRE_FUNC_KEY }
        } catch (_: Throwable) { emptyList() }
        val cardBg = getColor(R.color.cf_surface)
        val cardBorder = getColor(R.color.cf_divider)
        val divCol = getColor(R.color.cf_divider_soft)
        val textCol = getColor(R.color.cf_text)
        val subCol = getColor(R.color.cf_text_secondary)
        val mutedCol = getColor(R.color.cf_text_muted)
        val inputBg = getColor(R.color.cf_surface_muted)
        val primary = getColor(R.color.cf_primary)
        val primaryDark = getColor(R.color.cf_primary_dark)
        val primarySoft = getColor(R.color.cf_primary_soft)
        val primaryInk = getColor(R.color.cf_primary_ink)
        val primaryBorder = getColor(R.color.cf_primary_border)

        lateinit var dialog: androidx.appcompat.app.AlertDialog
        fun styledCard(title: String, accent: Int): LinearLayout {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(18f).toFloat()
                    setColor(cardBg)
                    setStroke(dp(1.3f).coerceAtLeast(1), cardBorder)
                }
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(10f))
            }
            head.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(2f).toFloat()
                    setColor(accent)
                }
            }, LinearLayout.LayoutParams(dp(4f), dp(18f)).apply { marginEnd = dp(8f) })
            head.addView(TextView(this).apply {
                text = title
                textSize = 16f
                setTextColor(textCol)
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(this).apply {
                text = "✕"
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(subCol)
                background = GradientDrawable().apply {
                    cornerRadius = dp(14f).toFloat()
                    setColor(inputBg)
                    setStroke(dp(1f).coerceAtLeast(1), cardBorder)
                }
                minWidth = dp(28f)
                minHeight = dp(28f)
                setOnClickListener { dialog.dismiss() }
            })
            card.addView(head)
            card.addView(View(this).apply { setBackgroundColor(divCol) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)))
            return card
        }
        fun styledInput(value: String, hintText: String): EditText = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(value)
            hint = hintText
            textSize = 14.5f
            setTextColor(textCol)
            setHintTextColor(mutedCol)
            setSingleLine(true)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(inputBg)
                setStroke(dp(1.2f).coerceAtLeast(1), cardBorder)
            }
            setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
            setSelection(text.length)
        }
        fun styledFooter(confirmText: String, confirmBg: Int, confirmStroke: Int, onOk: () -> Unit): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(16f), 0, 0)
                addView(TextView(this@ArchiveActivity).apply {
                    text = "取消"
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(textCol)
                    gravity = Gravity.CENTER
                    setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10f).toFloat()
                        setColor(cardBg)
                        setStroke(dp(1.2f).coerceAtLeast(1), cardBorder)
                    }
                    setOnClickListener { dialog.dismiss() }
                })
                addView(TextView(this@ArchiveActivity).apply {
                    text = confirmText
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10f).toFloat()
                        setColor(confirmBg)
                        setStroke(dp(1.2f).coerceAtLeast(1), confirmStroke)
                    }
                    setOnClickListener { onOk() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8f)
                })
            }

        val input = styledInput("默认脚本", "存档名")
        val card = styledCard("保存为存档", primary)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        box.addView(input)
        if (saves.isNotEmpty()) {
            box.addView(TextView(this).apply {
                text = "或覆盖已有存档"
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(mutedCol)
                setPadding(0, dp(14f), 0, dp(4f))
            })
            saves.forEach { s ->
                val row = TextView(this).apply {
                    text = "覆盖「${s.name}」 · ${s.components} 素材 · ${s.cards} 积木"
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(primaryInk)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10f).toFloat()
                        setColor(primarySoft)
                        setStroke(dp(1.2f).coerceAtLeast(1), primaryBorder)
                    }
                    isClickable = true
                    setOnClickListener {
                        dialog.dismiss()
                        if (store.overwriteArchive(s.key)) refresh() else toast("保存失败")
                    }
                }
                box.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6f) })
            }
        }
        card.addView(android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(box) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(styledFooter("保存", primary, primaryDark) {
            val raw = input.text.toString().trim()
            when {
                raw.isEmpty() -> toast("存档名不能为空")
                raw.length > 40 -> toast("存档名太长（最多 40 字）")
                else -> {
                    val name = store.uniqueArchiveName(raw)
                    if (store.archiveCurrent(name)) {
                        dialog.dismiss()
                        refresh()
                    } else {
                        toast("存档失败")
                    }
                }
            }
        })
        dialog = MaterialAlertDialogBuilder(this).setView(card).create()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.show()
    }

    private fun showArchiveCardDialog(
        title: String,
        accent: Int,
        buildBody: (LinearLayout, () -> Unit) -> Unit,
        confirmText: String,
        confirmBg: Int,
        confirmStroke: Int,
        onConfirm: (() -> Unit) -> Unit
    ) {
        val cardBg = getColor(R.color.cf_surface)
        val cardBorder = getColor(R.color.cf_divider)
        val divCol = getColor(R.color.cf_divider_soft)
        val textCol = getColor(R.color.cf_text)
        val subCol = getColor(R.color.cf_text_secondary)
        val inputBg = getColor(R.color.cf_surface_muted)
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.3f).coerceAtLeast(1), cardBorder)
            }
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10f))
        }
        head.addView(View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2f).toFloat()
                setColor(accent)
            }
        }, LinearLayout.LayoutParams(dp(4f), dp(18f)).apply { marginEnd = dp(8f) })
        head.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(textCol)
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "✕"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(subCol)
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(inputBg)
                setStroke(dp(1f).coerceAtLeast(1), cardBorder)
            }
            minWidth = dp(28f)
            minHeight = dp(28f)
            setOnClickListener { dialog.dismiss() }
        })
        card.addView(head)
        card.addView(View(this).apply { setBackgroundColor(divCol) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)))
        buildBody(card) { dialog.dismiss() }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(16f), 0, 0)
            addView(TextView(this@ArchiveActivity).apply {
                text = "取消"
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textCol)
                gravity = Gravity.CENTER
                setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(cardBg)
                    setStroke(dp(1.2f).coerceAtLeast(1), cardBorder)
                }
                setOnClickListener { dialog.dismiss() }
            })
            addView(TextView(this@ArchiveActivity).apply {
                text = confirmText
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(confirmBg)
                    setStroke(dp(1.2f).coerceAtLeast(1), confirmStroke)
                }
                setOnClickListener { onConfirm { dialog.dismiss() } }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            })
        })
        dialog = MaterialAlertDialogBuilder(this).setView(card).create()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.show()
    }

    private fun renameDialog(s: FlowStore.SaveInfo) {
        val textCol = getColor(R.color.cf_text)
        val inputBg = getColor(R.color.cf_surface_muted)
        val cardBorder = getColor(R.color.cf_divider)
        val primary = getColor(R.color.cf_primary)
        val primaryDark = getColor(R.color.cf_primary_dark)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(s.name)
            textSize = 14.5f
            setTextColor(textCol)
            setSingleLine(true)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(inputBg)
                setStroke(dp(1.2f).coerceAtLeast(1), cardBorder)
            }
            setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
            setSelection(text.length)
        }
        showArchiveCardDialog(
            title = "重命名存档",
            accent = primary,
            buildBody = { card, _ ->
                card.addView(input, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12f) })
            },
            confirmText = "改名",
            confirmBg = primary,
            confirmStroke = primaryDark
        ) { dismiss ->
            val name = input.text.toString().trim()
            when {
                name.isEmpty() -> toast("存档名不能为空")
                name.length > 40 -> toast("存档名太长（最多 40 字）")
                FlowStore.isReservedName(name) -> toast("不能使用保留名称「$name」")
                name == s.name -> dismiss()
                store.archiveExists(name) -> toast("已有同名存档「$name」")
                store.renameArchive(s.key, name) -> {
                    dismiss()
                    refresh()
                }
                else -> toast("改名失败")
            }
        }
    }

    /** 读档：点一下直接读取（不再弹确认框），成功静默刷新并弹出悬浮球 */
    private fun confirmLoad(s: FlowStore.SaveInfo, openProgrammingAfter: Boolean) {
        if (!guardIdle("读档")) return
        if (store.loadArchive(s.key)) {
            refresh()
            ClickFlowService.instance?.showBar()
            if (openProgrammingAfter) openProgramming()
        } else {
            toast("读档失败")
        }
    }

    private fun confirmDelete(s: FlowStore.SaveInfo) {
        if (!guardIdle("删除")) return
        showArchiveCardDialog(
            title = "删除存档「${saveLabel(s)}」？",
            accent = 0xFFDC2626.toInt(),
            buildBody = { card, _ ->
                card.addView(TextView(this).apply {
                    text = "删除后不可恢复；如果它是当前存档，会解除绑定（工作副本仍保留）。"
                    textSize = 13f
                    setTextColor(getColor(R.color.cf_text_secondary))
                    setLineSpacing(dp(3f).toFloat(), 1f)
                    setPadding(dp(2f), dp(12f), dp(2f), dp(2f))
                })
            },
            confirmText = "删除",
            confirmBg = 0xFFDC2626.toInt(),
            confirmStroke = 0xFF991B1B.toInt()
        ) { dismiss ->
            if (!store.deleteArchive(s.key)) {
                toast("删除失败")
            }
            dismiss()
            refresh()
        }
    }

    private fun openProgramming() {
        startActivity(Intent(this, ProgrammingActivity::class.java))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
