package com.clickflow.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * 变量/计数器定义：
 *  - id: 唯一标识（如 v1）
 *  - name: 用户可见变量名（如 "计数"）
 *  - initialValue: 脚本启动时的初始值
 */
data class VarDef(
    var id: String = "",
    var name: String = "",
    var initialValue: Double = 0.0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("initialValue", initialValue)
    }

    companion object {
        fun fromJson(o: JSONObject) = VarDef(
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            initialValue = o.optDouble("initialValue", 0.0)
        )
    }
}

/** 变量或计数组件运行次数的比较条件 */
data class VarCond(
    var varName: String = "",
    /** "value" = 比较变量当前数值；"runs" = 比较该计数/变量组件的运行次数 */
    var targetMode: String = "value",
    /** "==" | "!=" | ">" | ">=" | "<" | "<=" */
    var cmpOp: String = "==",
    var cmpValue: Double = 0.0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("varName", varName)
        put("targetMode", targetMode)
        put("cmpOp", cmpOp)
        put("cmpValue", cmpValue)
    }

    companion object {
        fun fromJson(o: JSONObject) = VarCond(
            varName = o.optString("varName", ""),
            targetMode = o.optString("targetMode", "value").let { if (it == "runs") "runs" else "value" },
            cmpOp = ScriptLogic.normalizeCmpOp(o.optString("cmpOp", "==")),
            cmpValue = o.optDouble("cmpValue", 0.0)
        )
    }
}

/** 事件组件中的单项条件（检测到某快照 或 变量/计数次数条件，可单独取反 NOT） */
data class EventItem(
    /** "snap" | "var" */
    var kind: String = "snap",
    var negate: Boolean = false,
    var snapId: String = "",
    var thresholdOverride: Float = 0f,
    var varCond: VarCond = VarCond()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        if (negate) put("negate", true)
        if (snapId.isNotEmpty()) put("snapId", snapId)
        if (thresholdOverride > 0f) put("thresholdOverride", thresholdOverride.toDouble())
        if (kind == "var") put("varCond", varCond.toJson())
    }

    companion object {
        fun fromJson(o: JSONObject): EventItem {
            val kind = if (o.optString("kind", "snap") == "var") "var" else "snap"
            val vcObj = o.optJSONObject("varCond")
            return EventItem(
                kind = kind,
                negate = o.optBoolean("negate", false),
                snapId = o.optString("snapId", ""),
                thresholdOverride = o.optDouble("thresholdOverride", 0.0).toFloat(),
                varCond = if (vcObj != null) VarCond.fromJson(vcObj) else VarCond()
            )
        }
    }
}

/**
 * 布尔事件组件定义：
 * 综合多个快照检测与计数/变量判断，按与/或/非 (AND / OR + NOT) 计算出 true 或 false
 */
data class EventDef(
    var id: String = "",
    var name: String = "",
    /** "AND" | "OR" */
    var logic: String = "AND",
    /** 对整个事件最终结果取反（NOT） */
    var negate: Boolean = false,
    var items: MutableList<EventItem> = mutableListOf()
) {
    fun referencedSnapIds(): Set<String> =
        items.filter { it.kind == "snap" && it.snapId.isNotBlank() }.map { it.snapId }.toSet()

    /** 若事件必然要求某快照正面命中（非取反且采用 AND 组合），返回这些快照 ID 以便作用域放行其相对点 */
    fun guaranteedPositiveSnapIds(): Set<String> {
        if (negate || items.isEmpty()) return emptySet()
        if (logic == "AND") {
            return items.filter { it.kind == "snap" && !it.negate && it.snapId.isNotBlank() }
                .map { it.snapId }.toSet()
        }
        // OR 下若仅有一项且非取反且为快照，同样保证命中
        if (items.size == 1) {
            val only = items[0]
            if (only.kind == "snap" && !only.negate && only.snapId.isNotBlank()) {
                return setOf(only.snapId)
            }
        }
        return emptySet()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("logic", logic)
        if (negate) put("negate", true)
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        put("items", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): EventDef {
            val ev = EventDef(
                id = o.optString("id", ""),
                name = o.optString("name", ""),
                logic = if (o.optString("logic", "AND") == "OR") "OR" else "AND",
                negate = o.optBoolean("negate", false)
            )
            val arr = o.optJSONArray("items")
            if (arr != null) for (i in 0 until arr.length()) {
                ev.items.add(EventItem.fromJson(arr.getJSONObject(i)))
            }
            return ev
        }
    }
}

/**
 * 快照模板：
 * 预设固定的裁剪框 (tx,ty,tw,th)、比对搜索区间 (rx,ry,rw,rh) 以及相对坐标瞄准点 (rels)
 */
data class SnapshotTemplate(
    var id: String = "",
    var name: String = "",
    var tx: Float = 0.2f,
    var ty: Float = 0.4f,
    var tw: Float = 0.6f,
    var th: Float = 0.15f,
    var rx: Float = 0.15f,
    var ry: Float = 0.35f,
    var rw: Float = 0.7f,
    var rh: Float = 0.25f,
    var threshold: Float = 0.85f,
    var rels: MutableList<RelPoint> = mutableListOf(),
    var updatedAt: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("tx", tx.toDouble()); put("ty", ty.toDouble())
        put("tw", tw.toDouble()); put("th", th.toDouble())
        put("rx", rx.toDouble()); put("ry", ry.toDouble())
        put("rw", rw.toDouble()); put("rh", rh.toDouble())
        put("threshold", threshold.toDouble())
        put("updatedAt", updatedAt)
        val arr = JSONArray()
        rels.forEach { arr.put(it.toJson()) }
        put("rels", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): SnapshotTemplate {
            val t = SnapshotTemplate(
                id = o.optString("id", ""),
                name = o.optString("name", ""),
                tx = o.optDouble("tx", 0.2).toFloat().coerceIn(0f, 1f),
                ty = o.optDouble("ty", 0.4).toFloat().coerceIn(0f, 1f),
                tw = o.optDouble("tw", 0.6).toFloat().coerceIn(0.02f, 1f),
                th = o.optDouble("th", 0.15).toFloat().coerceIn(0.02f, 1f),
                rx = o.optDouble("rx", 0.15).toFloat().coerceIn(0f, 1f),
                ry = o.optDouble("ry", 0.35).toFloat().coerceIn(0f, 1f),
                rw = o.optDouble("rw", 0.7).toFloat().coerceIn(0.02f, 1f),
                rh = o.optDouble("rh", 0.25).toFloat().coerceIn(0.02f, 1f),
                threshold = o.optDouble("threshold", 0.85).toFloat().coerceIn(0.5f, 1f),
                updatedAt = o.optLong("updatedAt", 0L)
            )
            val arr = o.optJSONArray("rels")
            if (arr != null) for (i in 0 until arr.length()) {
                t.rels.add(RelPoint.fromJson(arr.getJSONObject(i)))
            }
            return t
        }
    }
}

/** 跨脚本全局快照库条目 */
data class GlobalSnapshotEntry(
    var id: String = "",
    var snap: Snapshot = Snapshot(),
    var updatedAt: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("snap", snap.toJson())
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): GlobalSnapshotEntry {
            val sObj = o.optJSONObject("snap")
            val snap = if (sObj != null) Snapshot.fromJson(sObj) else Snapshot()
            val id = o.optString("id", "").ifBlank { snap.id }
            snap.globalId = id
            return GlobalSnapshotEntry(
                id = id,
                snap = snap,
                updatedAt = o.optLong("updatedAt", 0L)
            )
        }
    }
}

/**
 * 算式组件解析/校验/求值 + 事件组件求值 + 数值格式化辅助
 */
object ScriptLogic {
    val CMP_OPS = listOf("==", "!=", ">", ">=", "<", "<=")

    fun normalizeCmpOp(op: String): String =
        if (op in CMP_OPS) op else "=="

    fun formatNum(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "0"
        val r = kotlin.math.round(v)
        return if (abs(v - r) < 1e-6) r.toLong().toString() else "%.2f".format(v).trimEnd('0').trimEnd('.')
    }

    fun compareNum(actual: Double, op: String, expected: Double): Boolean = when (normalizeCmpOp(op)) {
        "==" -> abs(actual - expected) < 1e-6
        "!=" -> abs(actual - expected) >= 1e-6
        ">" -> actual > expected + 1e-6
        ">=" -> actual >= expected - 1e-6
        "<" -> actual < expected - 1e-6
        "<=" -> actual <= expected + 1e-6
        else -> false
    }

    fun formatVarCondShort(varName: String, targetMode: String, cmpOp: String, cmpValue: Double): String {
        val vName = varName.ifBlank { "未选变量" }
        val suffix = if (targetMode == "runs") ".次数" else ""
        return "$vName$suffix ${normalizeCmpOp(cmpOp)} ${formatNum(cmpValue)}"
    }

    fun formatEventSummary(flow: Flow, ev: EventDef): String {
        if (ev.items.isEmpty()) return "空事件"
        val joiner = if (ev.logic == "OR") " 或 " else " 且 "
        val parts = ev.items.take(3).map { item ->
            val core = when (item.kind) {
                "var" -> formatVarCondShort(
                    item.varCond.varName,
                    item.varCond.targetMode,
                    item.varCond.cmpOp,
                    item.varCond.cmpValue
                )
                else -> {
                    val sn = flow.snapshots.firstOrNull { it.id == item.snapId }?.name?.ifBlank { null } ?: "未选快照"
                    "[$sn]"
                }
            }
            if (item.negate) "非($core)" else core
        }
        val extra = if (ev.items.size > 3) " 等${ev.items.size}项" else ""
        val inner = parts.joinToString(joiner) + extra
        return if (ev.negate) "非($inner)" else inner
    }

    /** 检查事件中是否包含至少一个需要屏幕截图检测的条件 */
    fun eventNeedsScreen(ev: EventDef?): Boolean =
        ev?.items?.any { it.kind == "snap" && it.snapId.isNotBlank() } == true

    /** 计算布尔事件组件的 true/false 结果 */
    fun evalEvent(
        ev: EventDef,
        varValues: Map<String, Double>,
        varRuns: Map<String, Int>,
        snapChecker: (snapId: String, thresholdOverride: Float) -> Boolean
    ): Boolean {
        if (ev.items.isEmpty()) return false
        var acc = ev.logic != "OR"
        for (item in ev.items) {
            val raw = when (item.kind) {
                "var" -> {
                    val name = item.varCond.varName
                    val actual = if (item.varCond.targetMode == "runs") {
                        (varRuns[name] ?: 0).toDouble()
                    } else {
                        varValues[name] ?: 0.0
                    }
                    compareNum(actual, item.varCond.cmpOp, item.varCond.cmpValue)
                }
                else -> {
                    if (item.snapId.isBlank()) false
                    else snapChecker(item.snapId, item.thresholdOverride)
                }
            }
            val itemResult = if (item.negate) !raw else raw
            if (ev.logic == "OR") {
                if (itemResult) {
                    acc = true
                    break
                }
            } else {
                if (!itemResult) {
                    acc = false
                    break
                }
            }
        }
        return if (ev.negate) !acc else acc
    }
}

/**
 * 算式组件专用：词法分析、语法校验与四则运算求值器。
 * 支持：
 *  - 加减乘除取余：`+` `-` `*` `/` `%`
 *  - 括号与一元正负号：`(...)`, `-x`, `+x`
 *  - 数值常量：`10`, `3.14`
 *  - 变量当前值：`变量名`
 *  - 计数/变量组件运行次数：`变量名.次数` 或 `runs(变量名)`
 */
object ExprEval {
    data class ValidationResult(
        val ok: Boolean,
        val error: String = "",
        val referencedVars: Set<String> = emptySet()
    )

    private sealed class Tok {
        data class Num(val v: Double) : Tok()
        data class Ident(val name: String, val isRuns: Boolean = false) : Tok()
        data class Op(val ch: Char) : Tok()
        object LParen : Tok()
        object RParen : Tok()
    }

    private fun isIdentStart(c: Char): Boolean =
        c == '_' || c == '$' || c.isLetter() || c.code >= 0x4E00

    private fun isIdentPart(c: Char): Boolean =
        isIdentStart(c) || c.isDigit()

    private fun tokenize(src: String): Pair<List<Tok>?, String> {
        val trimmed = src.trim()
        if (trimmed.isEmpty()) return null to "算式不能为空"
        val out = ArrayList<Tok>()
        var i = 0
        val n = trimmed.length
        while (i < n) {
            val ch = trimmed[i]
            when {
                ch.isWhitespace() -> i++
                ch == '(' || ch == '（' -> { out.add(Tok.LParen); i++ }
                ch == ')' || ch == '）' -> { out.add(Tok.RParen); i++ }
                ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == '%' -> {
                    out.add(Tok.Op(ch)); i++
                }
                ch == '×' -> { out.add(Tok.Op('*')); i++ }
                ch == '÷' -> { out.add(Tok.Op('/')); i++ }
                ch.isDigit() || ch == '.' -> {
                    val start = i
                    var dots = 0
                    while (i < n && (trimmed[i].isDigit() || trimmed[i] == '.')) {
                        if (trimmed[i] == '.') dots++
                        i++
                    }
                    val raw = trimmed.substring(start, i)
                    val v = if (dots <= 1) raw.toDoubleOrNull() else null
                    if (v == null || raw == ".") return null to "非法数字「$raw」"
                    out.add(Tok.Num(v))
                }
                isIdentStart(ch) -> {
                    val start = i
                    while (i < n && isIdentPart(trimmed[i])) i++
                    val name = trimmed.substring(start, i)
                    // 支持 runs(变量名)
                    if ((name == "runs" || name == "次数") && i < n && (trimmed[i] == '(' || trimmed[i] == '（')) {
                        i++ // skip '('
                        while (i < n && trimmed[i].isWhitespace()) i++
                        val vStart = i
                        while (i < n && isIdentPart(trimmed[i])) i++
                        val innerName = trimmed.substring(vStart, i)
                        while (i < n && trimmed[i].isWhitespace()) i++
                        if (innerName.isEmpty() || i >= n || (trimmed[i] != ')' && trimmed[i] != '）')) {
                            return null to "次数语法应为 runs(变量名)"
                        }
                        i++ // skip ')'
                        out.add(Tok.Ident(innerName, isRuns = true))
                    } else if (i + 2 < n && trimmed[i] == '.' && trimmed.startsWith("次数", i + 1)) {
                        // 支持 变量名.次数
                        i += 3
                        if (i < n && isIdentPart(trimmed[i])) {
                            return null to "「$name.次数」后不能紧跟字符"
                        }
                        out.add(Tok.Ident(name, isRuns = true))
                    } else if (i < n && trimmed[i] == '.') {
                        return null to "点号后仅支持「.次数」（例如 $name.次数）"
                    } else {
                        out.add(Tok.Ident(name, isRuns = false))
                    }
                }
                else -> return null to "包含不支持的字符「$ch」"
            }
        }
        return out to ""
    }

    private class Parser(
        private val tokens: List<Tok>,
        private val knownVars: Set<String>?,
        private val values: Map<String, Double>,
        private val runs: Map<String, Int>,
        private val validateOnly: Boolean
    ) {
        var pos = 0
        val refs = LinkedHashSet<String>()

        fun parseAll(): Double {
            val v = parseExpr()
            if (pos < tokens.size) {
                throw IllegalArgumentException("多余符号「${tokLabel(tokens[pos])}」")
            }
            return v
        }

        private fun tokLabel(t: Tok): String = when (t) {
            is Tok.Num -> ScriptLogic.formatNum(t.v)
            is Tok.Ident -> if (t.isRuns) "${t.name}.次数" else t.name
            is Tok.Op -> t.ch.toString()
            Tok.LParen -> "("
            Tok.RParen -> ")"
        }

        private fun parseExpr(): Double {
            var left = parseTerm()
            while (pos < tokens.size) {
                val t = tokens[pos]
                if (t is Tok.Op && (t.ch == '+' || t.ch == '-')) {
                    pos++
                    val right = parseTerm()
                    left = if (t.ch == '+') left + right else left - right
                } else break
            }
            return left
        }

        private fun parseTerm(): Double {
            var left = parseUnary()
            while (pos < tokens.size) {
                val t = tokens[pos]
                if (t is Tok.Op && (t.ch == '*' || t.ch == '/' || t.ch == '%')) {
                    pos++
                    val right = parseUnary()
                    if (!validateOnly && (t.ch == '/' || t.ch == '%') && abs(right) < 1e-12) {
                        throw IllegalArgumentException("除数不能为 0")
                    }
                    left = when (t.ch) {
                        '*' -> left * right
                        '/' -> if (validateOnly && abs(right) < 1e-12) 0.0 else left / right
                        else -> if (validateOnly && abs(right) < 1e-12) 0.0 else left % right
                    }
                } else break
            }
            return left
        }

        private fun parseUnary(): Double {
            if (pos < tokens.size) {
                val t = tokens[pos]
                if (t is Tok.Op && (t.ch == '+' || t.ch == '-')) {
                    pos++
                    val inner = parseUnary()
                    return if (t.ch == '-') -inner else inner
                }
            }
            return parsePrimary()
        }

        private fun parsePrimary(): Double {
            if (pos >= tokens.size) {
                throw IllegalArgumentException("算式不完整，缺少数值或变量")
            }
            return when (val t = tokens[pos]) {
                is Tok.Num -> {
                    pos++
                    t.v
                }
                is Tok.Ident -> {
                    pos++
                    if (knownVars != null && t.name !in knownVars) {
                        throw IllegalArgumentException("未定义的变量「${t.name}」")
                    }
                    refs.add(t.name)
                    if (t.isRuns) (runs[t.name] ?: 0).toDouble() else (values[t.name] ?: 0.0)
                }
                Tok.LParen -> {
                    pos++
                    if (pos < tokens.size && tokens[pos] == Tok.RParen) {
                        throw IllegalArgumentException("括号内不能为空")
                    }
                    val v = parseExpr()
                    if (pos >= tokens.size || tokens[pos] != Tok.RParen) {
                        throw IllegalArgumentException("括号未闭合")
                    }
                    pos++
                    v
                }
                Tok.RParen -> throw IllegalArgumentException("多余的右括号 )")
                is Tok.Op -> throw IllegalArgumentException("运算符「${t.ch}」位置不合法")
            }
        }
    }

    /** 校验算式语法；knownVarNames 非 null 时同时校验引用的变量名必须存在 */
    fun validate(expr: String, knownVarNames: Set<String>? = null): ValidationResult {
        val (toks, err) = tokenize(expr)
        if (toks == null) return ValidationResult(false, err)
        return try {
            val p = Parser(toks, knownVarNames, emptyMap(), emptyMap(), validateOnly = true)
            p.parseAll()
            ValidationResult(true, "", p.refs)
        } catch (e: IllegalArgumentException) {
            ValidationResult(false, e.message ?: "算式格式错误")
        }
    }

    /** 运行时求值（若合法返回 Result.success(Double)） */
    fun eval(
        expr: String,
        valuesByName: Map<String, Double>,
        runsByName: Map<String, Int>
    ): Result<Double> {
        val (toks, err) = tokenize(expr)
        if (toks == null) return Result.failure(IllegalArgumentException(err))
        return try {
            val p = Parser(toks, null, valuesByName, runsByName, validateOnly = false)
            val v = p.parseAll()
            if (v.isNaN() || v.isInfinite()) {
                Result.failure(IllegalArgumentException("运算结果溢出"))
            } else {
                Result.success(v)
            }
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }

    /** 提取算式中引用的所有变量标识符（含 runs(x) / x.次数 中的 x） */
    fun extractVarNames(expr: String): Set<String> {
        val (toks, _) = tokenize(expr)
        if (toks == null) return emptySet()
        return toks.filterIsInstance<Tok.Ident>().mapTo(LinkedHashSet()) { it.name }
    }

    /** 按词法边界整词替换算式中的变量名（支持 变量名、变量名.次数、runs(变量名)、次数(变量名)） */
    fun replaceVarName(expr: String, oldName: String, newName: String): String {
        if (oldName.isBlank() || newName.isBlank() || oldName == newName) return expr
        val sb = StringBuilder(expr.length)
        var i = 0
        val n = expr.length
        while (i < n) {
            val ch = expr[i]
            if (isIdentStart(ch)) {
                val start = i
                while (i < n && isIdentPart(expr[i])) i++
                val word = expr.substring(start, i)
                // runs(oldName) / 次数(oldName) 保持前缀关键字不变，只替换括号内变量名
                if ((word == "runs" || word == "次数") && i < n && (expr[i] == '(' || expr[i] == '（')) {
                    sb.append(word)
                    sb.append(expr[i])
                    i++
                    while (i < n && expr[i].isWhitespace()) {
                        sb.append(expr[i]); i++
                    }
                    if (i < n && isIdentStart(expr[i])) {
                        val vStart = i
                        while (i < n && isIdentPart(expr[i])) i++
                        val inner = expr.substring(vStart, i)
                        sb.append(if (inner == oldName) newName else inner)
                    }
                } else {
                    sb.append(if (word == oldName) newName else word)
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
