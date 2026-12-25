package com.clickflow.app

import android.content.Intent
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
    private lateinit var tvCurrent: TextView
    private lateinit var tvCurrentMeta: TextView
    private lateinit var tvCount: TextView
    private lateinit var archiveList: LinearLayout
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float): Int = (v * d + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = FlowStore(this)
        setContentView(R.layout.activity_archive)
        tvCurrent = findViewById(R.id.tvCurrent)
        tvCurrentMeta = findViewById(R.id.tvCurrentMeta)
        tvCount = findViewById(R.id.tvCount)
        archiveList = findViewById(R.id.archiveList)
        findViewById<TextView>(R.id.tvBack).setOnClickListener { goHome() }
        findViewById<android.widget.Button>(R.id.btnSaveCurrent).setOnClickListener { saveCurrent() }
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

    private fun refresh() {
        val flow = store.load()
        val info = store.activeInfo()
        val activeKey = store.activeKey
        tvCurrent.text = if (info != null) info.name else "工作副本（未绑定存档）"
        tvCurrentMeta.text = buildString {
            append("${flow.points.size + flow.snapshots.size} 素材 · ${FlowStore.countCards(flow.program)} 积木")
            if (info != null) append(" · 已绑定")
            else append(" · 未绑定")
        }

        val saves = try { store.listSaves() } catch (_: Throwable) { emptyList() }
        tvCount.text = "${saves.size} 个"
        archiveList.removeAllViews()
        if (saves.isEmpty()) {
            archiveList.addView(TextView(this).apply {
                text = "暂无存档"
                textSize = 12.5f
                setTextColor(getColor(R.color.cf_text_muted))
                setLineSpacing(dp(3f).toFloat(), 1f)
                setPadding(dp(2f), dp(14f), dp(2f), dp(14f))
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
        if (isAuto) {
            addOp(pill("读档", 0xFF2F6BFF.toInt(), 0xFFE8F0FF.toInt()) { confirmLoad(s, false) })
        } else {
            if (!isActive) addOp(pill("读档", 0xFF2F6BFF.toInt(), 0xFFE8F0FF.toInt()) { confirmLoad(s, false) })
            addOp(pill("改积木", 0xFF2F6BFF.toInt(), 0xFFE8F0FF.toInt()) {
                if (isActive) openProgramming() else confirmLoad(s, true)
            })
            addOp(pill("改名", 0xFF475467.toInt(), 0xFFEDF0F5.toInt()) { renameDialog(s) })
            addOp(pill("删除", 0xFFD92D20.toInt(), 0xFFFFE9E7.toInt()) { confirmDelete(s) })
        }
        wrap.addView(ops)
        return wrap
    }

    private fun badge(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 10.5f
        setTextColor(getColor(R.color.cf_primary))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        background = GradientDrawable().apply {
            cornerRadius = dp(99f).toFloat()
            setColor(0xFFE8F0FF.toInt())
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6f)
        }
    }

    private fun pill(label: String, fg: Int, bg: Int, onTap: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(fg)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
        background = GradientDrawable().apply {
            cornerRadius = dp(10f).toFloat()
            setColor(bg)
        }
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

    private fun saveCurrent() {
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
        val saves = try { store.listSaves().filter { it.key != FlowStore.AUTO_KEY } } catch (_: Throwable) { emptyList() }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText("默认脚本")
            hint = "存档名"
            textSize = 15f
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24f), dp(8f), dp(24f), 0)
        }
        box.addView(input)
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        if (saves.isNotEmpty()) {
            box.addView(TextView(this).apply {
                text = "或覆盖已有存档"
                textSize = 12f
                setTextColor(getColor(R.color.cf_text_secondary))
                setPadding(0, dp(14f), 0, dp(4f))
            })
            saves.forEach { s ->
                val row = TextView(this).apply {
                    text = "覆盖「${s.name}」 · ${s.components} 素材 · ${s.cards} 积木"
                    textSize = 13.5f
                    setTextColor(0xFF16224A.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10f).toFloat()
                        setColor(0xFFE8EEFF.toInt())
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
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle("保存为存档")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text.toString().trim()
                when {
                    raw.isEmpty() -> toast("存档名不能为空")
                    raw.length > 40 -> toast("存档名太长（最多 40 字）")
                    else -> {
                        // 同名默认往后追加 (1)、(2)…
                        val name = store.uniqueArchiveName(raw)
                        if (store.archiveCurrent(name)) {
                            dialog.dismiss()
                            refresh()
                        } else {
                            toast("存档失败")
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun renameDialog(s: FlowStore.SaveInfo) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(s.name)
            textSize = 15f
            setSelection(text.length)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("重命名存档")
            .setView(FrameLayout(this).apply {
                setPadding(dp(24f), dp(8f), dp(24f), 0)
                addView(input)
            })
            .setPositiveButton("改名", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                when {
                    name.isEmpty() -> toast("存档名不能为空")
                    name.length > 40 -> toast("存档名太长（最多 40 字）")
                    name == s.name -> dialog.dismiss()
                    store.archiveExists(name) -> toast("已有同名存档「$name」")
                    store.renameArchive(s.key, name) -> {
                        dialog.dismiss()
                        refresh()
                    }
                    else -> toast("改名失败")
                }
            }
        }
        dialog.show()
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
        MaterialAlertDialogBuilder(this)
            .setTitle("删除存档「${saveLabel(s)}」？")
            .setMessage("删除后不可恢复；如果它是当前存档，会解除绑定（工作副本仍保留）。")
            .setPositiveButton("删除") { _, _ ->
                if (store.deleteArchive(s.key)) {
                    // 成功静默：列表即时刷新即可（失败才提示）
                } else {
                    toast("删除失败")
                }
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openProgramming() {
        startActivity(Intent(this, ProgrammingActivity::class.java))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
