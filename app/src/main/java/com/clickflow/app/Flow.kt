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
    var rels: MutableList<RelPoint> = mutableListOf()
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
                roiB = o.optString("roiB", "")
            )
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
 *  - drag：拖动 ptA → ptB；dur=滑动时长 ms(≥1)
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
    var dur: Int = 40,
    var jitter: Int = 0,
    var blocking: Boolean = true,
    var snapId: String = "",
    var notFound: Boolean = false,
    var thresholdOverride: Float = 0f,
    var maxRounds: Int = 0,
    var maxTimeMs: Int = 0,
    var intervalMs: Int = 0,
    var ms: Int = 500,
    var body: MutableList<Card> = mutableListOf()
) {
    fun fresh(): Card = copy(body = mutableListOf())

    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("ptA", ptA); put("ptB", ptB)
        put("dur", dur); put("jitter", jitter); put("blocking", blocking)
        put("snapId", snapId); put("notFound", notFound)
        put("thresholdOverride", thresholdOverride.toDouble())
        put("maxRounds", maxRounds); put("maxTimeMs", maxTimeMs); put("intervalMs", intervalMs)
        put("ms", ms)
        val arr = JSONArray()
        body.forEach { arr.put(it.toJson()) }
        put("body", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): Card {
            val c = Card(
                type = o.optString("type", "delay"),
                ptA = o.optString("ptA", ""),
                ptB = o.optString("ptB", ""),
                dur = o.optInt("dur", 40),
                jitter = o.optInt("jitter", 0),
                blocking = o.optBoolean("blocking", true),
                snapId = o.optString("snapId", ""),
                notFound = o.optBoolean("notFound", false),
                thresholdOverride = o.optDouble("thresholdOverride", 0.0).toFloat(),
                maxRounds = o.optInt("maxRounds", 0),
                maxTimeMs = o.optInt("maxTimeMs", 0),
                intervalMs = o.optInt("intervalMs", 0),
                ms = o.optInt("ms", 500)
            )
            if (c.dur < 1) c.dur = if (c.type == "drag") 300 else 40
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
    var program: MutableList<Card> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("name", name)
        val ps = JSONArray(); points.forEach { ps.put(it.toJson()) }; put("points", ps)
        val ss = JSONArray(); snapshots.forEach { ss.put(it.toJson()) }; put("snapshots", ss)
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
            val pg = o.optJSONArray("program")
            if (pg != null) for (i in 0 until pg.length()) f.program.add(Card.fromJson(pg.getJSONObject(i)))
            return f
        }

        /** 清理指向已删除坐标点/快照的悬空引用 */
        fun sanitizeReferences(flow: Flow) {
            val snapIds = flow.snapshots.map { it.id }.toSet()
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
                    if (c.snapId.isNotEmpty() && c.snapId !in snapIds) c.snapId = ""
                    clean(c.body)
                }
            }
            clean(flow.program)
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

    /** 显示名：只显示点名；空/悬空给占位 */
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
            if (rp != null) return rp.name.takeIf { it.isNotBlank() } ?: "未命名点"
        }
        return "已删除坐标点"
    }

    data class Option(val ref: String, val label: String)

    /** 所有可引用的坐标点（绝对 + 各快照的相对点） */
    fun allPoints(flow: Flow): List<Option> {
        val out = ArrayList<Option>()
        for (p in flow.points) {
            val nm = p.name.takeIf { it.isNotBlank() } ?: p.id
            out.add(Option(abs(p.id), "「$nm」（绝对）"))
        }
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
    private val prefs = ctx.getSharedPreferences("cf_store", Context.MODE_PRIVATE)

    data class SaveInfo(val key: String, val name: String, val components: Int, val cards: Int, val savedAt: Long)

    companion object {
        const val AUTO_KEY = "_autobackup"

        /** 工作流程被整体替换（读档 / 新建 / 另存为）时 +1，已打开的编程页据此重新载入 */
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

        private fun keyOf(name: String): String = URLEncoder.encode(name, "UTF-8")
    }

    val activeKey: String? get() = prefs.getString("active_key", null)

    private fun setActive(key: String?) {
        prefs.edit().apply {
            if (key == null) remove("active_key") else putString("active_key", key)
        }.apply()
    }

    private fun assetCount(flow: Flow): Int = flow.points.size + flow.snapshots.size

    fun activeInfo(): SaveInfo? {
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
        val k = activeKey ?: return
        if (k != AUTO_KEY) writeArchive(k, flow)
    }

    private fun saveWorking(flow: Flow) {
        imgDir.mkdirs()
        flowFile.writeText(flow.toJson().toString(2), Charsets.UTF_8)
    }

    fun newBlankWorking() {
        try {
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

    fun archiveExists(name: String): Boolean = File(File(savesDir, keyOf(name.trim())), "flow.json").exists()

    fun archiveCurrent(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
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
        if (!archiveExists(clean)) return clean
        var i = 1
        while (archiveExists("$clean($i)")) i++
        return "$clean($i)"
    }

    fun overwriteArchive(key: String): Boolean {
        if (key == AUTO_KEY) return false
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
        if (key == AUTO_KEY) return false
        val clean = newName.trim()
        if (clean.isEmpty()) return false
        val oldDir = File(savesDir, key)
        val oldFile = File(oldDir, "flow.json")
        if (!oldFile.exists()) return false
        val newKey = keyOf(clean)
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
        if (k == AUTO_KEY) return false
        return writeArchive(k, load())
    }

    private fun writeArchive(key: String, flow: Flow): Boolean {
        return try {
            val d = File(savesDir, key)
            d.deleteRecursively()
            val img = File(d, "img").apply { mkdirs() }
            File(d, "flow.json").writeText(flow.toJson().toString(2), Charsets.UTF_8)
            for (s in flow.snapshots) {
                if (s.file.isEmpty()) continue
                val src = File(imgDir, s.file)
                if (src.exists()) src.copyTo(File(img, s.file), overwrite = true)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun loadArchive(key: String): Boolean {
        val d = File(savesDir, key)
        val srcFlow = File(d, "flow.json")
        if (!srcFlow.exists()) return false
        return try {
            val cur = load()
            if (key != AUTO_KEY && (cur.points.isNotEmpty() || cur.snapshots.isNotEmpty() || cur.program.isNotEmpty())) {
                writeArchive(AUTO_KEY, cur)
            }
            imgDir.mkdirs()
            imgDir.listFiles()?.forEach { it.deleteRecursively() }
            File(d, "img").listFiles()?.forEach { if (it.isFile) it.copyTo(File(imgDir, it.name), overwrite = true) }
            flowFile.writeText(srcFlow.readText(Charsets.UTF_8), Charsets.UTF_8)
            setActive(if (key == AUTO_KEY) null else key)
            generation++
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteArchive(key: String): Boolean {
        if (key == AUTO_KEY) return false
        return try {
            val ok = File(savesDir, key).deleteRecursively()
            if (activeKey == key) setActive(null)
            ok
        } catch (_: Throwable) {
            false
        }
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

    fun newSnapshotFile(): String = "snap_${System.currentTimeMillis()}.png"

    fun saveSnapshot(bm: Bitmap, file: String) {
        imgDir.mkdirs()
        FileOutputStream(File(imgDir, file)).use { bm.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun loadSnapshot(file: String): Bitmap? = BitmapFactory.decodeFile(File(imgDir, file).absolutePath)
}
