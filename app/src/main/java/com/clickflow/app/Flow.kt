package com.clickflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder

/** 绝对坐标点（采集页「取点」组件） */
data class Point(
    var id: String = "",
    var name: String = "",
    var x: Float = 0.5f,
    var y: Float = 0.5f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name)
        put("x", x.toDouble()); put("y", y.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject) = Point(
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            x = o.optDouble("x", 0.5).toFloat(),
            y = o.optDouble("y", 0.5).toFloat()
        )
    }
}

/** 相对坐标点（绑定在某张快照上；dx,dy = 相对该快照匹配到的模板中心的 px 偏移） */
data class RelPoint(
    var id: String = "",
    var name: String = "",
    var dx: Float = 0f,
    var dy: Float = 0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name)
        put("dx", dx.toDouble()); put("dy", dy.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject) = RelPoint(
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            dx = o.optDouble("dx", 0.0).toFloat(),
            dy = o.optDouble("dy", 0.0).toFloat()
        )
    }
}

/** 录制轨迹采样点（x/y 为整屏归一化坐标 0..1，dtMs 为距上一个采样点的时间间隔 ms） */
data class PathSample(
    var x: Float = 0.5f,
    var y: Float = 0.5f,
    var dtMs: Int = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("dtMs", dtMs)
    }

    companion object {
        fun fromJson(o: JSONObject) = PathSample(
            x = o.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
            y = o.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
            dtMs = o.optInt("dtMs", 0).coerceAtLeast(0)
        )
    }
}

/** 编辑层手指滑动录制的完整轨迹（点列 + 真实时间间隔） */
data class RecordedPath(
    var id: String = "",
    var name: String = "",
    var samples: MutableList<PathSample> = mutableListOf()
) {
    fun totalDurationMs(): Int =
        if (samples.size < 2) 0 else samples.drop(1).sumOf { it.dtMs.coerceAtLeast(1) }.coerceAtLeast(1)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        val arr = JSONArray()
        samples.forEach { arr.put(it.toJson()) }
        put("samples", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): RecordedPath {
            val rp = RecordedPath(
                id = o.optString("id", ""),
                name = o.optString("name", "")
            )
            val arr = o.optJSONArray("samples")
            if (arr != null) for (i in 0 until arr.length()) {
                rp.samples.add(PathSample.fromJson(arr.getJSONObject(i)))
            }
            return rp
        }
    }
}

/**
 * 快照：
 *  - id + name：名字用于显示（检测到［登录按钮］）
 *  - file + threshold：模板 PNG + 命中阈值
 *  - 查找范围：默认 roiBound=false 定死在拍快照时的框（rx,ry,rw,rh 归一化整屏）；
 *    roiBound=true 时改用 roiA/roiB 两个坐标点（绝对或别的快照的相对点）围成的矩形
 *  - tx,ty,tw,th：拍摄时模板所在的整屏归一化矩形（固定不变，只用于画布可视化，不参与查找）
 *  - rels：绑定的多个相对坐标点
 */
data class Snapshot(
    var id: String = "",
    var name: String = "",
    var file: String = "",
    var threshold: Float = 0.85f,
    var roiBound: Boolean = false,
    var rx: Float = 0.2f,
    var ry: Float = 0.4f,
    var rw: Float = 0.6f,
    var rh: Float = 0.15f,
    var tx: Float = 0.2f,
    var ty: Float = 0.4f,
    var tw: Float = 0.6f,
    var th: Float = 0.15f,
    var roiA: String = "",
    var roiB: String = "",
    var rels: MutableList<RelPoint> = mutableListOf(),
    var maskFile: String = "",
    var extraFiles: MutableList<String> = mutableListOf(),
    var dynMode: String = "",
    var dynFrames: Int = 0,
    var globalId: String = "",
    var tplId: String = ""
) {
    fun rel(id: String): RelPoint? = rels.firstOrNull { it.id == id }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("file", file)
        put("threshold", threshold.toDouble())
        put("roiBound", roiBound)
        put("rx", rx.toDouble()); put("ry", ry.toDouble())
        put("rw", rw.toDouble()); put("rh", rh.toDouble())
        put("tx", tx.toDouble()); put("ty", ty.toDouble())
        put("tw", tw.toDouble()); put("th", th.toDouble())
        put("roiA", roiA); put("roiB", roiB)
        if (maskFile.isNotBlank()) put("maskFile", maskFile)
        if (extraFiles.isNotEmpty()) {
            val ea = JSONArray()
            extraFiles.forEach { ea.put(it) }
            put("extraFiles", ea)
        }
        if (dynMode.isNotBlank()) put("dynMode", dynMode)
        if (dynFrames > 0) put("dynFrames", dynFrames)
        if (globalId.isNotBlank()) put("globalId", globalId)
        if (tplId.isNotBlank()) put("tplId", tplId)
        val arr = JSONArray()
        rels.forEach { arr.put(it.toJson()) }
        put("rels", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): Snapshot {
            val s = Snapshot(
                id = o.optString("id", ""),
                name = o.optString("name", ""),
                file = o.optString("file", ""),
                threshold = o.optDouble("threshold", 0.85).toFloat(),
                roiBound = o.optBoolean("roiBound", false),
                rx = o.optDouble("rx", 0.2).toFloat(),
                ry = o.optDouble("ry", 0.4).toFloat(),
                rw = o.optDouble("rw", 0.6).toFloat(),
                rh = o.optDouble("rh", 0.15).toFloat(),
                tx = o.optDouble("tx", o.optDouble("rx", 0.2)).toFloat(),
                ty = o.optDouble("ty", o.optDouble("ry", 0.4)).toFloat(),
                tw = o.optDouble("tw", o.optDouble("rw", 0.6)).toFloat(),
                th = o.optDouble("th", o.optDouble("rh", 0.15)).toFloat(),
                roiA = o.optString("roiA", ""),
                roiB = o.optString("roiB", ""),
                maskFile = o.optString("maskFile", ""),
                dynMode = o.optString("dynMode", ""),
                dynFrames = o.optInt("dynFrames", 0).coerceAtLeast(0),
                globalId = o.optString("globalId", ""),
                tplId = o.optString("tplId", "")
            )
            val ea = o.optJSONArray("extraFiles")
            if (ea != null) for (i in 0 until ea.length()) {
                val f = ea.optString(i, "")
                if (f.isNotBlank()) s.extraFiles.add(f)
            }
            val arr = o.optJSONArray("rels")
            if (arr != null) for (i in 0 until arr.length()) s.rels.add(RelPoint.fromJson(arr.getJSONObject(i)))
            return s
        }
    }
}

/**
 * 编程积木：
 *  - delay：延时 ms
 *  - tap：点击 ptA；dur=按住时长 ms(≥1)；jitter=随机抖动半径 px；blocking=是否阻塞（false 发出点击后立即继续，相邻非阻塞点击合并成一次多指同时点击）
 *  - drag：统一拖动积木（原 path 已合并）：
 *      • 坐标点模式：ptPath（≥2 个点）+ segDurs（每两相邻点间的时间间隔 ms，length = ptPath.size - 1）
 *      • 录轨模式：recPathId 指向 Flow.recordedPaths 中的一条录制轨迹（含真实点列与时间间隔）
 *  - multiTap：紫色连点；对 ptA 连续点击 repeatCount 次，每次间隔 intervalMs，可选期间是否阻塞
 *  - clickIf：橙色快捷条件点击/拖动；click [A] if 检测到 [xxx]
 *  - elseClickIf：橙色分支链条件点击/拖动；else click [A] if 检测到 [xxx]
 *  - elseClick：橙色分支链兜底点击/拖动；else click [A]
 *  - func：全局子流程调用；调用 FuncStore 中的 funcId（所有脚本共用）
 *  - if / elif：条件 = 检测到/未检测到 快照 snapId；thresholdOverride(0=用快照阈值)；body=唯一卡槽
 *  - else：body=唯一卡槽（同层紧跟 if/elif 组成分支链）
 *  - while：可选 快照条件 + 循环次数上限 maxRounds + 运行时间上限 maxTimeMs + 每轮最少间隔 intervalMs；全空 = while 1；body=唯一卡槽
 *  - delayUntil：等待直到 快照条件成立；可选 maxTimeMs、轮询间隔 intervalMs
 *  - break / continue
 */
data class Card(
    var type: String = "delay",
    var ptA: String = "",
    var ptB: String = "",
    var ptPath: MutableList<String> = mutableListOf(),
    var segDurs: MutableList<Int> = mutableListOf(),
    var recPathId: String = "",
    var funcId: String = "",
    var dur: Int = 40,
    var jitter: Int = 0,
    var blocking: Boolean = true,
    var snapId: String = "",
    var notFound: Boolean = false,
    var thresholdOverride: Float = 0f,
    var maxRounds: Int = 0,
    var maxTimeMs: Int = 0,
    var intervalMs: Int = 0,
    var repeatCount: Int = 5,
    var dragMode: Boolean = false,
    var detached: Boolean = false,
    var ms: Int = 500,
    var postClick: Boolean = false,
    /** "snap" | "var" | "event" */
    var condKind: String = "snap",
    var eventId: String = "",
    var varName: String = "",
    var varValue: Double = 0.0,
    var varDelta: Double = 1.0,
    var expr: String = "",
    /** "value" | "runs" */
    var varTargetMode: String = "value",
    var cmpOp: String = "==",
    var cmpValue: Double = 0.0,
    var jumpLabel: String = "",
    var body: MutableList<Card> = mutableListOf()
) {
    fun fresh(): Card = copy(
        ptPath = ArrayList(ptPath),
        segDurs = ArrayList(segDurs),
        body = mutableListOf()
    )

    /** 统一获取拖动坐标点序列（兼容旧版仅填 ptA/ptB 的卡片） */
    fun effectiveDragPoints(): List<String> = when {
        ptPath.isNotEmpty() -> ptPath
        ptA.isNotBlank() && ptB.isNotBlank() -> listOf(ptA, ptB)
        ptA.isNotBlank() -> listOf(ptA)
        else -> emptyList()
    }

    /** 统一获取每段时长列表（长度 = (pointCount - 1).coerceAtLeast(0)，自动按 dur 均分补齐） */
    fun effectiveSegDurs(pointCount: Int = effectiveDragPoints().size): List<Int> {
        val need = (pointCount - 1).coerceAtLeast(0)
        if (need == 0) return emptyList()
        if (segDurs.size == need && segDurs.all { it >= 1 }) return segDurs.toList()
        val total = dur.coerceAtLeast(need)
        val base = (total / need).coerceAtLeast(1)
        val rem = (total - base * need).coerceAtLeast(0)
        return List(need) { idx -> if (idx == need - 1) base + rem else base }
    }

    /** 同步 ptA / ptB / dur 与 ptPath / segDurs，保持字段一致 */
    fun syncDragSummary() {
        if (type != "drag") return
        if (recPathId.isBlank()) {
            ptA = ptPath.firstOrNull() ?: ""
            ptB = ptPath.lastOrNull() ?: ""
            val eff = effectiveSegDurs(ptPath.size)
            segDurs = ArrayList(eff)
            if (eff.isNotEmpty()) dur = eff.sum().coerceAtLeast(1)
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("ptA", ptA); put("ptB", ptB)
        if (ptPath.isNotEmpty()) {
            val pa = JSONArray()
            ptPath.forEach { pa.put(it) }
            put("ptPath", pa)
        }
        if (segDurs.isNotEmpty()) {
            val sa = JSONArray()
            segDurs.forEach { sa.put(it.coerceAtLeast(1)) }
            put("segDurs", sa)
        }
        if (recPathId.isNotEmpty()) put("recPathId", recPathId)
        if (funcId.isNotEmpty()) put("funcId", funcId)
        put("dur", dur); put("jitter", jitter); put("blocking", blocking)
        put("snapId", snapId); put("notFound", notFound)
        put("thresholdOverride", thresholdOverride.toDouble())
        put("maxRounds", maxRounds); put("maxTimeMs", maxTimeMs); put("intervalMs", intervalMs)
        put("repeatCount", repeatCount); put("dragMode", dragMode)
        if (detached) put("detached", true)
        put("ms", ms)
        if (postClick) put("postClick", true)
        if (condKind != "snap") put("condKind", condKind)
        if (eventId.isNotEmpty()) put("eventId", eventId)
        if (varName.isNotEmpty()) put("varName", varName)
        if (varValue != 0.0) put("varValue", varValue)
        if (varDelta != 1.0) put("varDelta", varDelta)
        if (expr.isNotEmpty()) put("expr", expr)
        if (varTargetMode != "value") put("varTargetMode", varTargetMode)
        if (cmpOp != "==") put("cmpOp", cmpOp)
        if (cmpValue != 0.0) put("cmpValue", cmpValue)
        if (jumpLabel.isNotEmpty()) put("jumpLabel", jumpLabel)
        val arr = JSONArray()
        body.forEach { arr.put(it.toJson()) }
        put("body", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): Card {
            val rawType = o.optString("type", "delay")
            val normalizedType = if (rawType == "path") "drag" else rawType
            val ck = o.optString("condKind", "snap").let {
                if (it == "var" || it == "event") it else "snap"
            }
            val c = Card(
                type = normalizedType,
                ptA = o.optString("ptA", ""),
                ptB = o.optString("ptB", ""),
                recPathId = o.optString("recPathId", ""),
                funcId = o.optString("funcId", ""),
                dur = o.optInt("dur", 40),
                jitter = o.optInt("jitter", 0),
                blocking = o.optBoolean("blocking", true),
                snapId = o.optString("snapId", ""),
                notFound = o.optBoolean("notFound", false),
                thresholdOverride = o.optDouble("thresholdOverride", 0.0).toFloat(),
                maxRounds = o.optInt("maxRounds", 0),
                maxTimeMs = o.optInt("maxTimeMs", 0),
                intervalMs = o.optInt("intervalMs", 0),
                repeatCount = o.optInt("repeatCount", 5).coerceAtLeast(1),
                dragMode = o.optBoolean("dragMode", false),
                detached = o.optBoolean("detached", false),
                ms = o.optInt("ms", 500),
                postClick = o.optBoolean("postClick", false),
                condKind = ck,
                eventId = o.optString("eventId", ""),
                varName = o.optString("varName", ""),
                varValue = o.optDouble("varValue", 0.0),
                varDelta = o.optDouble("varDelta", 1.0),
                expr = o.optString("expr", ""),
                varTargetMode = o.optString("varTargetMode", "value").let { if (it == "runs") "runs" else "value" },
                cmpOp = ScriptLogic.normalizeCmpOp(o.optString("cmpOp", "==")),
                cmpValue = o.optDouble("cmpValue", 0.0),
                jumpLabel = o.optString("jumpLabel", "")
            )
            val pa = o.optJSONArray("ptPath")
            if (pa != null) for (i in 0 until pa.length()) {
                val ref = pa.optString(i, "")
                if (ref.isNotEmpty()) c.ptPath.add(ref)
            }
            val sa = o.optJSONArray("segDurs")
            if (sa != null) for (i in 0 until sa.length()) {
                c.segDurs.add(sa.optInt(i, 300).coerceAtLeast(1))
            }
            if (c.dur < 1) {
                val isDragLike = c.type == "drag" ||
                    ((c.type == "clickIf" || c.type == "elseClickIf" || c.type == "elseClick" ||
                        c.type == "whileClick" || (c.type == "delayUntil" && c.postClick)) && c.dragMode)
                c.dur = if (isDragLike) 300 else 40
            }
            // 统一旧版 drag（仅 ptA/ptB）和旧版 path（ptPath + 总 dur）
            if (c.type == "drag" && c.recPathId.isBlank()) {
                if (c.ptPath.isEmpty() && c.ptA.isNotBlank() && c.ptB.isNotBlank()) {
                    c.ptPath.add(c.ptA)
                    c.ptPath.add(c.ptB)
                }
                if (c.ptPath.size >= 2 && c.segDurs.size != c.ptPath.size - 1) {
                    c.segDurs = ArrayList(c.effectiveSegDurs(c.ptPath.size))
                }
                if (c.ptPath.isNotEmpty()) {
                    c.ptA = c.ptPath.first()
                    c.ptB = c.ptPath.last()
                }
                if (c.segDurs.isNotEmpty()) {
                    c.dur = c.segDurs.sum().coerceAtLeast(1)
                }
            }
            val arr = o.optJSONArray("body")
            if (arr != null) for (i in 0 until arr.length()) c.body.add(fromJson(arr.getJSONObject(i)))
            return c
        }
    }
}

data class Flow(
    var name: String = "默认流程",
    var points: MutableList<Point> = mutableListOf(),
    var snapshots: MutableList<Snapshot> = mutableListOf(),
    var recordedPaths: MutableList<RecordedPath> = mutableListOf(),
    var variables: MutableList<VarDef> = mutableListOf(),
    var events: MutableList<EventDef> = mutableListOf(),
    var program: MutableList<Card> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("name", name)
        val ps = JSONArray(); points.forEach { ps.put(it.toJson()) }; put("points", ps)
        val ss = JSONArray(); snapshots.forEach { ss.put(it.toJson()) }; put("snapshots", ss)
        if (recordedPaths.isNotEmpty()) {
            val rp = JSONArray(); recordedPaths.forEach { rp.put(it.toJson()) }; put("recordedPaths", rp)
        }
        if (variables.isNotEmpty()) {
            val vs = JSONArray(); variables.forEach { vs.put(it.toJson()) }; put("variables", vs)
        }
        if (events.isNotEmpty()) {
            val es = JSONArray(); events.forEach { es.put(it.toJson()) }; put("events", es)
        }
        val pg = JSONArray(); program.forEach { pg.put(it.toJson()) }; put("program", pg)
    }

    companion object {
        const val VERSION = 3

        /** 初始流程：最外层自动生成一个 while 1 */
        fun initial(name: String = "默认流程"): Flow =
            Flow(name = name, program = mutableListOf(Card(type = "while")))

        fun fromJson(o: JSONObject): Flow {
            val name = o.optString("name", "默认流程")
            // 不向下兼容：旧版流程直接重置为初始空脚本（while 1）
            if (o.optInt("version", 0) < VERSION) return initial(name)
            val f = Flow(name = name)
            val ps = o.optJSONArray("points")
            if (ps != null) for (i in 0 until ps.length()) f.points.add(Point.fromJson(ps.getJSONObject(i)))
            val ss = o.optJSONArray("snapshots")
            if (ss != null) for (i in 0 until ss.length()) f.snapshots.add(Snapshot.fromJson(ss.getJSONObject(i)))
            val rp = o.optJSONArray("recordedPaths")
            if (rp != null) for (i in 0 until rp.length()) f.recordedPaths.add(RecordedPath.fromJson(rp.getJSONObject(i)))
            val vs = o.optJSONArray("variables")
            if (vs != null) for (i in 0 until vs.length()) f.variables.add(VarDef.fromJson(vs.getJSONObject(i)))
            val es = o.optJSONArray("events")
            if (es != null) for (i in 0 until es.length()) f.events.add(EventDef.fromJson(es.getJSONObject(i)))
            val pg = o.optJSONArray("program")
            if (pg != null) for (i in 0 until pg.length()) f.program.add(Card.fromJson(pg.getJSONObject(i)))
            return f
        }

        /** 把原始手指采样序列简化为归一化 PathSample（保留真实总时长与每段间隔 dtMs） */
        fun simplifyPathSamples(
            raw: List<ClickFlowService.TouchSample>,
            screenW: Float,
            screenH: Float,
            minDistPx: Float = 8f,
            maxPoints: Int = 80
        ): MutableList<PathSample> {
            if (raw.size < 2 || screenW <= 0f || screenH <= 0f) return mutableListOf()
            val filtered = ArrayList<ClickFlowService.TouchSample>(raw.size)
            filtered.add(raw.first())
            val minSq = minDistPx * minDistPx
            for (i in 1 until raw.lastIndex) {
                val prev = filtered.last()
                val cur = raw[i]
                val dx = cur.x - prev.x
                val dy = cur.y - prev.y
                val dt = cur.tMs - prev.tMs
                // 保留明显移动点或停顿点（≥120ms 的原地停顿保留以忠实还原停住）
                if (dx * dx + dy * dy >= minSq || dt >= 120L) {
                    filtered.add(cur)
                }
            }
            val last = raw.last()
            if (filtered.last().x != last.x || filtered.last().y != last.y || filtered.last().tMs != last.tMs) {
                filtered.add(last)
            }
            val picked = if (filtered.size <= maxPoints) {
                filtered
            } else {
                val out = ArrayList<ClickFlowService.TouchSample>(maxPoints)
                val step = (filtered.size - 1).toDouble() / (maxPoints - 1).toDouble()
                for (i in 0 until maxPoints - 1) {
                    out.add(filtered[(i * step).toInt().coerceIn(0, filtered.lastIndex)])
                }
                out.add(filtered.last())
                out
            }
            val result = ArrayList<PathSample>(picked.size)
            for (i in picked.indices) {
                val s = picked[i]
                val dt = if (i == 0) 0 else (s.tMs - picked[i - 1].tMs).toInt().coerceAtLeast(1)
                result.add(
                    PathSample(
                        x = (s.x / screenW).coerceIn(0f, 1f),
                        y = (s.y / screenH).coerceIn(0f, 1f),
                        dtMs = dt
                    )
                )
            }
            return result
        }

        /** 清理指向已删除坐标点/快照/录制轨迹/事件的悬空引用 */
        fun sanitizeReferences(flow: Flow) {
            val snapIds = flow.snapshots.map { it.id }.toSet()
            val pathIds = flow.recordedPaths.map { it.id }.toSet()
            val eventIds = flow.events.map { it.id }.toSet()
            fun validPoint(ref: String): Boolean {
                if (ref.isEmpty()) return false
                val abs = PointRefs.parseAbs(ref)
                if (abs != null) return flow.points.any { it.id == abs }
                val rel = PointRefs.parseRel(ref) ?: return false
                if (rel.first !in snapIds) return false
                return flow.snapshots.firstOrNull { it.id == rel.first }?.rels?.any { it.id == rel.second } == true
            }
            fun clean(cards: MutableList<Card>) {
                for (c in cards) {
                    if (c.ptA.isNotEmpty() && !validPoint(c.ptA)) c.ptA = ""
                    if (c.ptB.isNotEmpty() && !validPoint(c.ptB)) c.ptB = ""
                    if (c.ptPath.isNotEmpty()) {
                        c.ptPath.retainAll { validPoint(it) }
                        if (c.type == "drag") {
                            if (c.ptPath.size >= 2) {
                                if (c.segDurs.size != c.ptPath.size - 1) {
                                    c.segDurs = ArrayList(c.effectiveSegDurs(c.ptPath.size))
                                }
                                if (c.recPathId.isBlank()) {
                                    c.ptA = c.ptPath.first()
                                    c.ptB = c.ptPath.last()
                                    c.dur = c.segDurs.sum().coerceAtLeast(1)
                                }
                            } else {
                                c.segDurs.clear()
                                if (c.recPathId.isBlank()) {
                                    c.ptA = c.ptPath.firstOrNull() ?: ""
                                    c.ptB = ""
                                }
                            }
                        }
                    }
                    if (c.recPathId.isNotEmpty() && c.recPathId !in pathIds) c.recPathId = ""
                    if (c.snapId.isNotEmpty() && c.snapId !in snapIds) c.snapId = ""
                    if (c.eventId.isNotEmpty() && c.eventId !in eventIds) c.eventId = ""
                    clean(c.body)
                }
            }
            clean(flow.program)
            for (ev in flow.events) {
                for (item in ev.items) {
                    if (item.kind == "snap" && item.snapId.isNotEmpty() && item.snapId !in snapIds) {
                        item.snapId = ""
                    }
                }
            }
            for (s in flow.snapshots) {
                if (s.roiBound) {
                    if (!validPoint(s.roiA) || !validPoint(s.roiB)) {
                        s.roiBound = false; s.roiA = ""; s.roiB = ""
                    }
                }
            }
        }

        /**
         * 校验：把快照 snapId 的查找范围绑定到 refA/refB 两点后是否会形成循环依赖。
         * 依赖边：快照 → 其查找范围绑定的相对点所属快照（递归）。
         */
        fun wouldCreateRoiCycle(flow: Flow, snapId: String, refA: String, refB: String): Boolean {
            val byId = flow.snapshots.associateBy { it.id }
            val visiting = HashSet<String>()
            fun reaches(id: String): Boolean {
                if (id == snapId) return true
                if (!visiting.add(id)) return false
                val s = byId[id] ?: return false
                if (s.roiBound) {
                    for (ref in listOf(s.roiA, s.roiB)) {
                        val owner = PointRefs.parseRel(ref)?.first ?: continue
                        if (reaches(owner)) return true
                    }
                }
                return false
            }
            for (ref in listOf(refA, refB)) {
                val owner = PointRefs.parseRel(ref)?.first ?: continue
                if (reaches(owner)) return true
            }
            return false
        }
    }
}

/** 坐标点引用：绝对 "p:<pointId>"；相对 "r:<snapId>:<relId>" */
object PointRefs {
    private const val ABS = "p:"
    private const val REL = "r:"

    fun abs(id: String): String = "$ABS$id"
    fun rel(snapId: String, relId: String): String = "$REL$snapId:$relId"

    fun parseAbs(ref: String): String? =
        if (ref.startsWith(ABS)) ref.substring(ABS.length).takeIf { it.isNotEmpty() } else null

    fun parseRel(ref: String): Pair<String, String>? {
        if (!ref.startsWith(REL)) return null
        val rest = ref.substring(REL.length)
        val i = rest.indexOf(':')
        if (i <= 0 || i >= rest.length - 1) return null
        return rest.substring(0, i) to rest.substring(i + 1)
    }

    fun exists(flow: Flow, ref: String): Boolean {
        if (ref.isEmpty()) return false
        parseAbs(ref)?.let { id -> return flow.points.any { it.id == id } }
        val r = parseRel(ref) ?: return false
        val s = flow.snapshots.firstOrNull { it.id == r.first } ?: return false
        return s.rels.any { it.id == r.second }
    }

    /** 显示名：绝对点显示点名；相对点显示「某快照.点名」 */
    fun displayName(flow: Flow, ref: String): String {
        if (ref.isEmpty()) return "未绑定"
        parseAbs(ref)?.let { id ->
            val p = flow.points.firstOrNull { it.id == id }
            return p?.name?.takeIf { it.isNotBlank() } ?: "已删除坐标点"
        }
        val r = parseRel(ref)
        if (r != null) {
            val s = flow.snapshots.firstOrNull { it.id == r.first }
            val rp = s?.rels?.firstOrNull { it.id == r.second }
            if (rp != null) {
                val sn = s.name.takeIf { it.isNotBlank() } ?: s.id
                val rn = rp.name.takeIf { it.isNotBlank() } ?: "未命名点"
                return "$sn.$rn"
            }
        }
        return "已删除坐标点"
    }

    data class Option(val ref: String, val label: String)

    /** 仅绝对坐标点（普通点） */
    fun absPoints(flow: Flow): List<Option> =
        flow.points.map { p ->
            val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
            Option(abs(p.id), "「$nm」（绝对）")
        }

    /** 仅返回绝对点 + 已在当前分支/循环前文检测到的快照瞄准点 */
    fun scopedPoints(flow: Flow, allowedSnapIds: Set<String>): List<Option> {
        val out = ArrayList<Option>(absPoints(flow))
        if (allowedSnapIds.isNotEmpty()) {
            for (s in flow.snapshots) {
                if (s.id !in allowedSnapIds) continue
                val sn = s.name.takeIf { it.isNotBlank() } ?: s.id
                for (rp in s.rels) {
                    val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                    out.add(Option(rel(s.id, rp.id), "「$nm」（瞄准点·$sn）"))
                }
            }
        }
        return out
    }

    /** 校验某坐标点引用在给定已检测快照集合下是否合法可用 */
    fun isAllowedInScope(ref: String, allowedSnapIds: Set<String>): Boolean {
        if (ref.isBlank()) return false
        if (parseAbs(ref) != null) return true
        val rel = parseRel(ref) ?: return false
        return rel.first in allowedSnapIds
    }

    /** 所有可引用的坐标点（绝对 + 各快照的瞄准点，供采集层配置查找范围等非分支语境使用） */
    fun allPoints(flow: Flow): List<Option> {
        val out = ArrayList<Option>(absPoints(flow))
        for (s in flow.snapshots) {
            val sn = s.name.takeIf { it.isNotBlank() } ?: s.id
            for (rp in s.rels) {
                val nm = rp.name.takeIf { it.isNotBlank() } ?: rp.id
                out.add(Option(rel(s.id, rp.id), "「$nm」（相对·$sn）"))
            }
        }
        return out
    }
}

/**
 * 持久化：
 *  - 工作流程：filesDir/flows/current/flow.json + img/
 *  - 存档：filesDir/saves/<key>/flow.json + img/；_autobackup 是读档前自动备份
 *  - 当前绑定的存档 key 存在 SharedPreferences("cf_store")：绑定后每次 save() 自动同步回该存档
 */
class FlowStore(private val ctx: Context) {
    val dir: File = File(ctx.filesDir, "flows/current")
    val imgDir: File = File(dir, "img")
    private val flowFile: File = File(dir, "flow.json")
    private val savesDir: File = File(ctx.filesDir, "saves")
    private val funcsDir: File = File(ctx.filesDir, "funcs")
    private val globalSnapDir: File = File(ctx.filesDir, "snapshots_global")
    private val globalSnapImgDir: File = File(globalSnapDir, "img")
    private val globalSnapCatalogFile: File = File(globalSnapDir, "catalog.json")
    private val templatesDir: File = File(ctx.filesDir, "snap_templates")
    private val templatesFile: File = File(templatesDir, "templates.json")
    private val prefs = ctx.getSharedPreferences("cf_store", Context.MODE_PRIVATE)

    data class SaveInfo(val key: String, val name: String, val components: Int, val cards: Int, val savedAt: Long)
    data class FuncInfo(val id: String, val name: String, val components: Int, val cards: Int, val updatedAt: Long)

    companion object {
        const val AUTO_KEY = "_autobackup"
        const val PRE_FUNC_KEY = "_prefunc"

        /** 工作流程被整体替换（读档 / 新建 / 另存为 / 切换 func）时 +1，已打开的编程页据此重新载入 */
        @Volatile
        var generation: Int = 0
            private set

        fun countCards(cards: List<Card>): Int {
            var n = 0
            for (c in cards) {
                n++
                n += countCards(c.body)
            }
            return n
        }

        fun isReservedName(name: String): Boolean {
            val clean = name.trim()
            return clean == "." || clean == ".." || clean == AUTO_KEY || clean == PRE_FUNC_KEY
        }

        private fun isSafeKey(key: String): Boolean =
            key.isNotEmpty() && key != "." && key != ".." && !key.contains('/') && !key.contains('\\')

        private fun keyOf(name: String): String = URLEncoder.encode(name, "UTF-8")
    }

    val activeKey: String? get() = prefs.getString("active_key", null)
    val editingFuncId: String? get() = prefs.getString("editing_func_id", null)

    private fun setActive(key: String?) {
        prefs.edit().apply {
            if (key == null) remove("active_key") else putString("active_key", key)
        }.apply()
    }

    private fun setEditingFunc(funcId: String?, prevActiveKey: String? = null, savePrev: Boolean = false) {
        prefs.edit().apply {
            if (funcId == null) {
                remove("editing_func_id")
                remove("prev_active_key")
            } else {
                putString("editing_func_id", funcId)
                if (savePrev) {
                    if (prevActiveKey == null) remove("prev_active_key") else putString("prev_active_key", prevActiveKey)
                }
            }
        }.apply()
    }

    private fun assetCount(flow: Flow): Int = flow.points.size + flow.snapshots.size

    fun activeInfo(): SaveInfo? {
        if (editingFuncId != null) return null
        val k = activeKey ?: return null
        val f = File(File(savesDir, k), "flow.json")
        if (!f.exists()) return null
        return try {
            val flow = Flow.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
            SaveInfo(k, flow.name, assetCount(flow), countCards(flow.program), f.lastModified())
        } catch (_: Throwable) {
            null
        }
    }

    fun editingFuncInfo(): FuncInfo? {
        val fid = editingFuncId ?: return null
        return funcInfo(fid)
    }

    fun load(): Flow {
        imgDir.mkdirs()
        if (!flowFile.exists()) return Flow.initial("默认流程")
        return try {
            Flow.fromJson(JSONObject(flowFile.readText(Charsets.UTF_8)))
        } catch (t: Throwable) {
            Flow.initial("默认流程（读取失败: ${t.message}）")
        }
    }

    fun save(flow: Flow) {
        saveWorking(flow)
        val fid = editingFuncId
        if (fid != null) {
            writeBundle(funcDir(fid), flow, imgDir)
            return
        }
        val k = activeKey ?: return
        if (k != AUTO_KEY && k != PRE_FUNC_KEY) writeArchive(k, flow)
    }

    private fun saveWorking(flow: Flow) {
        imgDir.mkdirs()
        flowFile.writeText(flow.toJson().toString(2), Charsets.UTF_8)
    }

    fun newBlankWorking() {
        try {
            if (editingFuncId != null) {
                exitFuncEditing()
            }
            File(savesDir, PRE_FUNC_KEY).deleteRecursively()
            setActive(null)
            dir.deleteRecursively()
            generation++
        } catch (_: Throwable) {
        }
    }

    // ---------------- 存档 ----------------

    fun listSaves(): List<SaveInfo> {
        val out = ArrayList<SaveInfo>()
        val dirs = savesDir.listFiles() ?: return out
        for (d in dirs) {
            if (!d.isDirectory) continue
            if (d.name == PRE_FUNC_KEY || d.name.endsWith(".tmp") || d.name.endsWith(".bak")) continue
            val f = File(d, "flow.json")
            if (!f.exists()) continue
            try {
                val flow = Flow.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
                out.add(SaveInfo(d.name, flow.name, assetCount(flow), countCards(flow.program), f.lastModified()))
            } catch (_: Throwable) {
            }
        }
        out.sortByDescending { it.savedAt }
        return out
    }

    fun archiveExists(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || isReservedName(clean)) return false
        return File(File(savesDir, keyOf(clean)), "flow.json").exists()
    }

    fun archiveCurrent(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || isReservedName(clean)) return false
        return try {
            val flow = load()
            flow.name = clean
            val key = keyOf(clean)
            if (!writeArchive(key, flow)) return false
            setActive(key)
            saveWorking(flow)
            generation++
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun uniqueArchiveName(base: String): String {
        val clean = base.trim()
        if (clean.isEmpty()) return clean
        if (!isReservedName(clean) && !archiveExists(clean)) return clean
        var i = 1
        while (archiveExists("$clean($i)")) i++
        return "$clean($i)"
    }

    fun overwriteArchive(key: String): Boolean {
        if (key == AUTO_KEY || key == PRE_FUNC_KEY) return false
        val f = File(File(savesDir, key), "flow.json")
        if (!f.exists()) return false
        return try {
            val flow = load()
            val name = Flow.fromJson(JSONObject(f.readText(Charsets.UTF_8))).name
            flow.name = name
            if (!writeArchive(key, flow)) return false
            setActive(key)
            saveWorking(flow)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun renameArchive(key: String, newName: String): Boolean {
        if (key == AUTO_KEY || !isSafeKey(key)) return false
        val clean = newName.trim()
        if (clean.isEmpty() || isReservedName(clean)) return false
        val oldDir = File(savesDir, key)
        val oldFile = File(oldDir, "flow.json")
        if (!oldFile.exists()) return false
        val newKey = keyOf(clean)
        if (!isSafeKey(newKey)) return false
        val newDir = File(savesDir, newKey)
        if (newKey != key && File(newDir, "flow.json").exists()) return false
        return try {
            val flow = Flow.fromJson(JSONObject(oldFile.readText(Charsets.UTF_8)))
            flow.name = clean
            if (newKey != key && !oldDir.renameTo(newDir)) return false
            File(newDir, "flow.json").writeText(flow.toJson().toString(2), Charsets.UTF_8)
            if (activeKey == key) {
                setActive(newKey)
                saveWorking(flow)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun saveToActive(): Boolean {
        val k = activeKey ?: return false
        if (k == AUTO_KEY || k == PRE_FUNC_KEY) return false
        return writeArchive(k, load())
    }

    private fun writeArchive(key: String, flow: Flow): Boolean {
        if (!isSafeKey(key)) return false
        return writeBundle(File(savesDir, key), flow, imgDir)
    }

    private fun writeBundle(target: File, flow: Flow, srcImgDir: File): Boolean {
        val parent = target.parentFile ?: return false
        val name = target.name
        val tmp = File(parent, "$name.tmp")
        val bak = File(parent, "$name.bak")
        return try {
            parent.mkdirs()
            tmp.deleteRecursively()
            val img = File(tmp, "img").apply { mkdirs() }
            File(tmp, "flow.json").writeText(flow.toJson().toString(2), Charsets.UTF_8)
            for (s in flow.snapshots) {
                val files = LinkedHashSet<String>()
                if (s.file.isNotEmpty()) files.add(s.file)
                if (s.maskFile.isNotEmpty()) files.add(s.maskFile)
                files.addAll(s.extraFiles.filter { it.isNotEmpty() })
                for (fn in files) {
                    val src = File(srcImgDir, fn)
                    if (src.exists()) src.copyTo(File(img, fn), overwrite = true)
                }
            }
            bak.deleteRecursively()
            val hadOld = target.exists()
            if (hadOld && !target.renameTo(bak)) {
                tmp.deleteRecursively()
                return false
            }
            if (!tmp.renameTo(target)) {
                if (hadOld) bak.renameTo(target)
                tmp.deleteRecursively()
                return false
            }
            if (hadOld) bak.deleteRecursively()
            true
        } catch (_: Throwable) {
            try { tmp.deleteRecursively() } catch (_: Throwable) {}
            false
        }
    }

    fun loadArchive(key: String, backupCurrent: Boolean = true): Boolean {
        val d = File(savesDir, key)
        val srcFlow = File(d, "flow.json")
        if (!srcFlow.exists()) return false
        return try {
            val wasEditingFunc = editingFuncId != null
            if (wasEditingFunc) {
                save(load())
                setEditingFunc(null)
            }
            val preFuncDir = File(savesDir, PRE_FUNC_KEY)
            if (wasEditingFunc) {
                if (key != AUTO_KEY && key != PRE_FUNC_KEY && File(preFuncDir, "flow.json").exists()) {
                    val preFlow = try {
                        Flow.fromJson(JSONObject(File(preFuncDir, "flow.json").readText(Charsets.UTF_8)))
                    } catch (_: Throwable) {
                        null
                    }
                    if (preFlow != null && (preFlow.points.isNotEmpty() || preFlow.snapshots.isNotEmpty() || preFlow.program.isNotEmpty())) {
                        writeBundle(File(savesDir, AUTO_KEY), preFlow, File(preFuncDir, "img"))
                    }
                }
                if (key != PRE_FUNC_KEY) preFuncDir.deleteRecursively()
            } else if (backupCurrent) {
                val cur = load()
                if (key != AUTO_KEY && key != PRE_FUNC_KEY && (cur.points.isNotEmpty() || cur.snapshots.isNotEmpty() || cur.program.isNotEmpty())) {
                    writeArchive(AUTO_KEY, cur)
                }
            }
            imgDir.mkdirs()
            imgDir.listFiles()?.forEach { it.deleteRecursively() }
            File(d, "img").listFiles()?.forEach { if (it.isFile) it.copyTo(File(imgDir, it.name), overwrite = true) }
            flowFile.writeText(srcFlow.readText(Charsets.UTF_8), Charsets.UTF_8)
            setActive(if (key == AUTO_KEY || key == PRE_FUNC_KEY) null else key)
            generation++
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteArchive(key: String): Boolean {
        if (key == AUTO_KEY || key == PRE_FUNC_KEY) return false
        return try {
            val ok = File(savesDir, key).deleteRecursively()
            if (activeKey == key) setActive(null)
            ok
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------- 全局 func（所有脚本共用） ----------------

    fun funcDir(id: String): File = File(funcsDir, id)
    fun funcImgDir(id: String): File = File(funcDir(id), "img")

    fun funcInfo(id: String): FuncInfo? {
        if (!isSafeKey(id)) return null
        val f = File(funcDir(id), "flow.json")
        if (!f.exists()) return null
        return try {
            val flow = Flow.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
            FuncInfo(id, flow.name, assetCount(flow), countCards(flow.program), f.lastModified())
        } catch (_: Throwable) {
            null
        }
    }

    fun listFuncs(): List<FuncInfo> {
        val out = ArrayList<FuncInfo>()
        val dirs = funcsDir.listFiles() ?: return out
        for (d in dirs) {
            if (!d.isDirectory) continue
            if (d.name.endsWith(".tmp") || d.name.endsWith(".bak")) continue
            val f = File(d, "flow.json")
            if (!f.exists()) continue
            try {
                val flow = Flow.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
                out.add(FuncInfo(d.name, flow.name, assetCount(flow), countCards(flow.program), f.lastModified()))
            } catch (_: Throwable) {
            }
        }
        out.sortByDescending { it.updatedAt }
        return out
    }

    fun funcExistsName(name: String, excludeId: String? = null): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        return listFuncs().any { it.id != excludeId && it.name == clean }
    }

    fun uniqueFuncName(base: String): String {
        val clean = base.trim().ifEmpty { "func" }
        if (!funcExistsName(clean)) return clean
        var i = 1
        while (funcExistsName("$clean($i)")) i++
        return "$clean($i)"
    }

    private fun nextFuncId(): String {
        val used = (funcsDir.listFiles()?.map { it.name } ?: emptyList()).toSet()
        var i = 1
        while ("fn_$i" in used) i++
        return "fn_$i"
    }

    fun createFunc(rawName: String): FuncInfo? {
        val clean = rawName.trim()
        if (clean.isEmpty() || isReservedName(clean)) return null
        val unique = uniqueFuncName(clean)
        val id = nextFuncId()
        val f = Flow(name = unique, program = mutableListOf())
        val dir = funcDir(id)
        if (!writeBundle(dir, f, File(dir, "img"))) return null
        return funcInfo(id)
    }

    /** 把当前脚本（含坐标点、快照图库和积木流程）另存新建为一个全局 func */
    fun createFuncFromFlow(rawName: String, srcFlow: Flow, srcImgDir: File = imgDir): FuncInfo? {
        val clean = rawName.trim()
        if (clean.isEmpty() || isReservedName(clean)) return null
        val unique = uniqueFuncName(clean)
        val id = nextFuncId()
        val cloned = Flow.fromJson(JSONObject(srcFlow.toJson().toString()))
        cloned.name = unique
        val dir = funcDir(id)
        if (!writeBundle(dir, cloned, srcImgDir)) return null
        return funcInfo(id)
    }

    fun loadFunc(id: String): Flow? {
        if (!isSafeKey(id)) return null
        val f = File(funcDir(id), "flow.json")
        if (!f.exists()) return null
        return try {
            Flow.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
        } catch (_: Throwable) {
            null
        }
    }

    fun saveFunc(id: String, flow: Flow): Boolean {
        if (!isSafeKey(id)) return false
        val target = funcDir(id)
        val srcImg = if (editingFuncId == id) imgDir else funcImgDir(id)
        val ok = writeBundle(target, flow, srcImg)
        if (ok && editingFuncId == id) {
            saveWorking(flow)
            generation++
        }
        return ok
    }

    fun renameFunc(id: String, newName: String): Boolean {
        val clean = newName.trim()
        if (!isSafeKey(id) || clean.isEmpty() || isReservedName(clean)) return false
        if (funcExistsName(clean, excludeId = id)) return false
        val flow = loadFunc(id) ?: return false
        flow.name = clean
        return saveFunc(id, flow)
    }

    fun deleteFunc(id: String): Boolean {
        if (!isSafeKey(id)) return false
        if (editingFuncId == id) {
            restorePreFuncWorking(saveCurrentFunc = false)
        }
        return try {
            funcDir(id).deleteRecursively()
        } catch (_: Throwable) {
            false
        }
    }

    /** 把某个全局 func 载入工作区供悬浮编辑层采样（+点 / 采样 / 流程）；原脚本先暂存，退出时可恢复 */
    fun loadFuncForEditing(id: String): Boolean {
        if (!isSafeKey(id)) return false
        val d = funcDir(id)
        val srcFlow = File(d, "flow.json")
        if (!srcFlow.exists()) return false
        return try {
            val prevEditing = editingFuncId
            val cur = load()
            if (prevEditing != null) {
                writeBundle(funcDir(prevEditing), cur, imgDir)
            } else {
                val ak = activeKey
                if (ak != null && ak != AUTO_KEY && ak != PRE_FUNC_KEY) {
                    writeArchive(ak, cur)
                } else {
                    writeArchive(PRE_FUNC_KEY, cur)
                }
            }
            imgDir.mkdirs()
            imgDir.listFiles()?.forEach { it.deleteRecursively() }
            File(d, "img").listFiles()?.forEach { if (it.isFile) it.copyTo(File(imgDir, it.name), overwrite = true) }
            flowFile.writeText(srcFlow.readText(Charsets.UTF_8), Charsets.UTF_8)
            setEditingFunc(id, activeKey, savePrev = prevEditing == null)
            generation++
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun restorePreFuncWorking(saveCurrentFunc: Boolean): Boolean {
        val fid = editingFuncId ?: return false
        if (saveCurrentFunc) {
            val cur = load()
            writeBundle(funcDir(fid), cur, imgDir)
        }
        val prevKey = prefs.getString("prev_active_key", null)
        setEditingFunc(null)
        val preFuncDir = File(savesDir, PRE_FUNC_KEY)
        val restored = when {
            prevKey != null && prevKey != PRE_FUNC_KEY && File(File(savesDir, prevKey), "flow.json").exists() -> {
                val ok = loadArchive(prevKey, backupCurrent = false)
                preFuncDir.deleteRecursively()
                ok
            }
            File(preFuncDir, "flow.json").exists() -> {
                val ok = loadArchive(PRE_FUNC_KEY, backupCurrent = false)
                preFuncDir.deleteRecursively()
                ok
            }
            else -> {
                preFuncDir.deleteRecursively()
                setActive(null)
                dir.deleteRecursively()
                generation++
                true
            }
        }
        return restored
    }

    /** 结束 func 的悬浮编辑，保存回 FuncStore 并恢复进入前的脚本工作区 */
    fun exitFuncEditing(): Boolean = restorePreFuncWorking(saveCurrentFunc = true)

    /** 校验在 callerFuncId 中调用 targetFuncId 是否会形成递归闭环 */
    fun wouldCreateFuncCycle(callerFuncId: String, targetFuncId: String): Boolean {
        if (callerFuncId.isBlank() || targetFuncId.isBlank()) return false
        if (callerFuncId == targetFuncId) return true
        val visiting = HashSet<String>()
        fun scanCards(cards: List<Card>): Boolean {
            for (c in cards) {
                if (c.type == "func" && c.funcId.isNotEmpty()) {
                    if (c.funcId == callerFuncId) return true
                    if (visiting.add(c.funcId)) {
                        val sub = loadFunc(c.funcId)
                        if (sub != null && scanCards(sub.program)) return true
                    }
                }
                if (scanCards(c.body)) return true
            }
            return false
        }
        val target = loadFunc(targetFuncId) ?: return false
        visiting.add(targetFuncId)
        return scanCards(target.program)
    }

    // ---------------- 编号 / 素材文件 ----------------

    fun nextPointId(flow: Flow): String {
        val used = flow.points.map { it.id }.toSet()
        var i = 1
        while ("p$i" in used) i++
        return "p$i"
    }

    fun uniquePointName(flow: Flow): String {
        val used = flow.points.map { it.name }.toSet()
        var i = 1
        while ("点$i" in used) i++
        return "点$i"
    }

    fun nextSnapshotId(flow: Flow): String {
        val used = flow.snapshots.map { it.id }.toSet()
        var i = 1
        while ("s$i" in used) i++
        return "s$i"
    }

    fun uniqueSnapshotName(flow: Flow): String {
        val used = flow.snapshots.map { it.name }.toSet()
        var i = 1
        while ("快照$i" in used) i++
        return "快照$i"
    }

    fun nextRelId(snap: Snapshot): String {
        val used = snap.rels.map { it.id }.toSet()
        var i = 1
        while ("r$i" in used) i++
        return "r$i"
    }

    fun nextRelName(snap: Snapshot): String {
        val used = snap.rels.map { it.name }.toSet()
        for (ch in 'A'..'Z') {
            if (ch.toString() !in used) return ch.toString()
        }
        var i = 1
        while ("点$i" in used) i++
        return "点$i"
    }

    fun nextPathId(flow: Flow): String {
        val used = flow.recordedPaths.map { it.id }.toSet()
        var i = 1
        while ("path$i" in used) i++
        return "path$i"
    }

    fun uniquePathName(flow: Flow): String {
        val used = flow.recordedPaths.map { it.name }.toSet()
        var i = 1
        while ("轨迹$i" in used) i++
        return "轨迹$i"
    }

    fun newSnapshotFile(): String = "snap_${System.currentTimeMillis()}.png"

    fun saveSnapshot(bm: Bitmap, file: String) {
        imgDir.mkdirs()
        FileOutputStream(File(imgDir, file)).use { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun loadSnapshot(file: String): Bitmap? = loadSnapshotFrom(imgDir, file)

    fun loadSnapshotFrom(folder: File, file: String): Bitmap? =
        BitmapFactory.decodeFile(File(folder, file).absolutePath)

    fun loadGlobalSnapshotBitmap(file: String): Bitmap? =
        if (file.isBlank()) null else loadSnapshotFrom(globalSnapImgDir, file)

    // ---------------- 跨脚本全局快照库（需显式导入到脚本/func 后方可使用） ----------------

    fun listGlobalSnapshots(): List<GlobalSnapshotEntry> {
        if (!globalSnapCatalogFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(globalSnapCatalogFile.readText(Charsets.UTF_8))
            val list = ArrayList<GlobalSnapshotEntry>(arr.length())
            for (i in 0 until arr.length()) {
                list.add(GlobalSnapshotEntry.fromJson(arr.getJSONObject(i)))
            }
            list.sortedByDescending { it.updatedAt }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun writeGlobalSnapshots(entries: List<GlobalSnapshotEntry>) {
        globalSnapDir.mkdirs()
        globalSnapImgDir.mkdirs()
        val arr = JSONArray()
        entries.forEach { arr.put(it.toJson()) }
        globalSnapCatalogFile.writeText(arr.toString(2), Charsets.UTF_8)
    }

    private fun copySnapAssets(
        srcSnap: Snapshot,
        srcDir: File,
        dstDir: File,
        filePrefix: String
    ): Triple<String, String, MutableList<String>> {
        dstDir.mkdirs()
        fun copyOne(oldName: String, tag: String): String {
            if (oldName.isBlank()) return ""
            val src = File(srcDir, oldName)
            if (!src.exists()) return ""
            val newName = "${filePrefix}_${tag}_${System.nanoTime().toString(36)}.png"
            src.copyTo(File(dstDir, newName), overwrite = true)
            return newName
        }
        val main = copyOne(srcSnap.file, "main")
        val mask = copyOne(srcSnap.maskFile, "mask")
        val extras = mutableListOf<String>()
        srcSnap.extraFiles.forEachIndexed { idx, f ->
            val nf = copyOne(f, "ex$idx")
            if (nf.isNotEmpty()) extras.add(nf)
        }
        return Triple(main, mask, extras)
    }

    /** 将本地快照写入（或更新）全局快照库；不会自动注入其它脚本或 func */
    fun saveSnapshotToGlobal(
        snap: Snapshot,
        srcImgDir: File = imgDir,
        preferredGlobalId: String = snap.globalId
    ): GlobalSnapshotEntry {
        val list = listGlobalSnapshots().toMutableList()
        val existingIdx = if (preferredGlobalId.isNotBlank()) {
            list.indexOfFirst { it.id == preferredGlobalId }
        } else -1
        val gid = if (existingIdx >= 0) preferredGlobalId else {
            val used = list.map { it.id }.toSet()
            var i = 1
            while ("gs$i" in used) i++
            "gs$i"
        }
        val (mainFile, maskFile, extras) = copySnapAssets(snap, srcImgDir, globalSnapImgDir, "g_$gid")
        val copyFailed = snap.file.isNotBlank() && mainFile.isBlank()
        if (copyFailed) {
            if (maskFile.isNotBlank()) File(globalSnapImgDir, maskFile).delete()
            extras.forEach { File(globalSnapImgDir, it).delete() }
            if (existingIdx >= 0) {
                return list[existingIdx]
            }
        }
        if (existingIdx >= 0 && !copyFailed) {
            val old = list[existingIdx].snap
            listOfNotNull(old.file.ifBlank { null }, old.maskFile.ifBlank { null }).forEach {
                File(globalSnapImgDir, it).delete()
            }
            old.extraFiles.forEach { File(globalSnapImgDir, it).delete() }
        }
        val cloned = Snapshot.fromJson(snap.toJson()).apply {
            id = gid
            globalId = gid
            file = if (copyFailed) "" else mainFile
            this.maskFile = if (copyFailed) "" else maskFile
            this.extraFiles = if (copyFailed) mutableListOf() else extras
            // ROI 绑定跨脚本坐标点无法直接跨环境解析，保留固定查找框
            roiBound = false
            roiA = ""
            roiB = ""
        }
        snap.globalId = gid
        val entry = GlobalSnapshotEntry(id = gid, snap = cloned, updatedAt = System.currentTimeMillis())
        if (existingIdx >= 0) list[existingIdx] = entry else list.add(0, entry)
        writeGlobalSnapshots(list)
        return entry
    }

    /** 显式将全局库中的快照导入当前脚本 / func（避免未经导入污染其它编程环境） */
    fun importGlobalSnapshotIntoFlow(
        globalId: String,
        targetFlow: Flow,
        targetImgDir: File = imgDir
    ): Snapshot? {
        val entry = listGlobalSnapshots().firstOrNull { it.id == globalId } ?: return null
        val localId = nextSnapshotId(targetFlow)
        val rawName = entry.snap.name.ifBlank { uniqueSnapshotName(targetFlow) }
        val usedNames = targetFlow.snapshots.map { it.name }.toSet()
        var uniqueNm = rawName
        var idx = 1
        while (uniqueNm in usedNames) {
            uniqueNm = "$rawName($idx)"; idx++
        }
        val (mainFile, maskFile, extras) = copySnapAssets(entry.snap, globalSnapImgDir, targetImgDir, "imp_$localId")
        if (entry.snap.file.isNotBlank() && mainFile.isBlank()) {
            if (maskFile.isNotBlank()) File(targetImgDir, maskFile).delete()
            extras.forEach { File(targetImgDir, it).delete() }
            return null
        }
        val imported = Snapshot.fromJson(entry.snap.toJson()).apply {
            id = localId
            name = uniqueNm
            this.globalId = entry.id
            file = mainFile
            this.maskFile = maskFile
            this.extraFiles = extras
            roiBound = false
            roiA = ""
            roiB = ""
        }
        targetFlow.snapshots.add(imported)
        return imported
    }

    fun deleteGlobalSnapshot(globalId: String): Boolean {
        val list = listGlobalSnapshots().toMutableList()
        val removed = list.firstOrNull { it.id == globalId } ?: return false
        list.removeAll { it.id == globalId }
        val s = removed.snap
        if (s.file.isNotBlank()) File(globalSnapImgDir, s.file).delete()
        if (s.maskFile.isNotBlank()) File(globalSnapImgDir, s.maskFile).delete()
        s.extraFiles.forEach { File(globalSnapImgDir, it).delete() }
        writeGlobalSnapshots(list)
        return true
    }

    fun batchUpdateGlobalThresholds(globalIds: Set<String>, newThreshold: Float): Int {
        val clamped = newThreshold.coerceIn(0.5f, 1f)
        val list = listGlobalSnapshots().toMutableList()
        var cnt = 0
        for (e in list) {
            if (e.id in globalIds) {
                e.snap.threshold = clamped
                e.updatedAt = System.currentTimeMillis()
                cnt++
            }
        }
        if (cnt > 0) writeGlobalSnapshots(list)
        return cnt
    }

    // ---------------- 快照模板（定死采样区间 + 比对查找区间 + 预设相对坐标点） ----------------

    fun listSnapshotTemplates(): List<SnapshotTemplate> {
        if (!templatesFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(templatesFile.readText(Charsets.UTF_8))
            val out = ArrayList<SnapshotTemplate>(arr.length())
            for (i in 0 until arr.length()) {
                out.add(SnapshotTemplate.fromJson(arr.getJSONObject(i)))
            }
            out.sortedByDescending { it.updatedAt }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun writeSnapshotTemplates(list: List<SnapshotTemplate>) {
        templatesDir.mkdirs()
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        templatesFile.writeText(arr.toString(2), Charsets.UTF_8)
    }

    fun nextTemplateId(): String {
        val used = listSnapshotTemplates().map { it.id }.toSet()
        var i = 1
        while ("tpl$i" in used) i++
        return "tpl$i"
    }

    fun uniqueTemplateName(base: String = "模板"): String {
        val clean = base.trim().ifEmpty { "模板" }
        val used = listSnapshotTemplates().map { it.name }.toSet()
        if (clean !in used) return clean
        var i = 1
        while ("$clean$i" in used) i++
        return "$clean$i"
    }

    fun saveSnapshotTemplate(tpl: SnapshotTemplate): SnapshotTemplate {
        val list = listSnapshotTemplates().toMutableList()
        if (tpl.id.isBlank()) tpl.id = nextTemplateId()
        if (tpl.name.isBlank()) tpl.name = uniqueTemplateName()
        tpl.updatedAt = System.currentTimeMillis()
        val idx = list.indexOfFirst { it.id == tpl.id }
        if (idx >= 0) list[idx] = tpl else list.add(0, tpl)
        writeSnapshotTemplates(list)
        return tpl
    }

    fun createTemplateFromSnapshot(name: String, snap: Snapshot): SnapshotTemplate {
        val tpl = SnapshotTemplate(
            id = nextTemplateId(),
            name = uniqueTemplateName(name),
            tx = snap.tx.coerceIn(0f, 1f),
            ty = snap.ty.coerceIn(0f, 1f),
            tw = snap.tw.coerceIn(0.02f, 1f),
            th = snap.th.coerceIn(0.02f, 1f),
            rx = snap.rx.coerceIn(0f, 1f),
            ry = snap.ry.coerceIn(0f, 1f),
            rw = snap.rw.coerceIn(0.02f, 1f),
            rh = snap.rh.coerceIn(0.02f, 1f),
            threshold = snap.threshold.coerceIn(0.5f, 1f),
            rels = snap.rels.map { it.copy() }.toMutableList()
        )
        return saveSnapshotTemplate(tpl)
    }

    fun deleteSnapshotTemplate(id: String): Boolean {
        val list = listSnapshotTemplates().toMutableList()
        val removed = list.removeAll { it.id == id }
        if (removed) writeSnapshotTemplates(list)
        return removed
    }

    // ---------------- 变量 / 事件 / 游标 命名助手 ----------------

    fun nextVarId(flow: Flow): String {
        val used = flow.variables.map { it.id }.toSet()
        var i = 1
        while ("v$i" in used) i++
        return "v$i"
    }

    fun uniqueVarName(flow: Flow, base: String = "计数"): String {
        val clean = base.trim().ifEmpty { "计数" }
        val used = flow.variables.map { it.name }.toSet()
        if (clean !in used) return clean
        var i = 1
        while ("$clean$i" in used) i++
        return "$clean$i"
    }

    fun nextEventId(flow: Flow): String {
        val used = flow.events.map { it.id }.toSet()
        var i = 1
        while ("ev$i" in used) i++
        return "ev$i"
    }

    fun uniqueEventName(flow: Flow, base: String = "事件"): String {
        val clean = base.trim().ifEmpty { "事件" }
        val used = flow.events.map { it.name }.toSet()
        if (clean !in used) return clean
        var i = 1
        while ("$clean$i" in used) i++
        return "$clean$i"
    }

    fun uniqueCursorName(flow: Flow, base: String = "标签"): String {
        val used = HashSet<String>()
        fun scan(cards: List<Card>) {
            for (c in cards) {
                if (c.type == "cursor" && c.jumpLabel.isNotBlank()) used.add(c.jumpLabel)
                scan(c.body)
            }
        }
        scan(flow.program)
        val clean = base.trim().ifEmpty { "标签" }
        if (clean !in used) return clean
        var i = 1
        while ("$clean$i" in used) i++
        return "$clean$i"
    }
}
