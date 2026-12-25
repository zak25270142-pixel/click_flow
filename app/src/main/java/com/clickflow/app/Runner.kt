package com.clickflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 流水线运行引擎（坐标点 + 快照识别模型）：
 *  - 积木顺序执行；if/elif/else 为同层连续的分支链：if 后跟 0~n 个 elif，末尾可有 0~1 个 else，
 *    从上往下求值，首个成立的分支执行其唯一卡槽，随后跳过整条链；都不成立且无 else 则整条链跳过
 *  - 条件：检测到/未检测到 某快照（阈值 = 该积木的覆盖阈值 >0，否则快照阈值）；坐标点未绑定/找不到快照 → 不成立
 *  - while：可选快照条件 + 次数上限 + 时间上限 + 每轮最少间隔；属性全空 = while 1
 *  - delayUntil：轮询直到快照条件成立，可设最大等待时间（0=不限）与轮询间隔（默认 100ms）
 *  - 点击/拖动：引用坐标点；绝对点=固定整屏坐标；相对点=所属快照匹配落点左上角 + (dx,dy)
 *  - 相对点解析时若所属快照不在本次缓存中，会重新查找该快照（其查找范围若是绑定两点则递归解析，防环靠编辑期 DAG 校验）
 *  - 任何点击/拖动/延时后清空快照匹配缓存（屏幕可能已变）；条件求值每次重新捕获
 */
class FlowRunner(
    private val svc: ClickFlowService,
    private val flow: Flow,
    private val store: FlowStore,
    private val listener: Listener
) {
    interface Listener {
        fun onLog(line: String)
        fun onRunning(running: Boolean)
        fun onActive(compId: String?)
    }

    private enum class Sig { NONE, BREAK, CONTINUE, STOP }

    private data class Find(val snap: Snapshot, val conf: Float, val left: Int, val top: Int)

    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default)
    private val snapCache = HashMap<String, Bitmap>()

    /** 当前屏幕下各快照最近一次成功匹配（任何操作后清空） */
    private val matchCache = HashMap<String, Find?>()
    /** locate 递归保护（防脏数据循环依赖） */
    private val resolving = HashSet<String>()

    val isRunning: Boolean get() = job?.isActive == true

    fun start() {
        if (isRunning) return
        job = scope.launch {
            listener.onRunning(true)
            log("▶ 开始: ${flow.name}")
            try {
                matchCache.clear()
                resolving.clear()
                execList(flow.program)
                log("■ 流程结束")
            } catch (c: CancellationException) {
                log("⏸ 暂停：整体打断，下次从头开始")
            } catch (t: Throwable) {
                android.util.Log.e("ClickFlow", "runner error", t)
                log("✗ 出错: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                listener.onActive(null)
                listener.onRunning(false)
            }
        }
    }

    fun stopNow() {
        job?.cancel()
    }

    private fun log(s: String) = listener.onLog(s)

    private suspend fun checkActive() {
        val j = kotlin.coroutines.coroutineContext[Job]
        if (j?.isActive != true) throw CancellationException("paused")
    }

    private fun clearCache() = matchCache.clear()

    // ---------------- 执行 ----------------

    private suspend fun execList(cards: List<Card>): Sig {
        var i = 0
        while (i < cards.size) {
            checkActive()
            val c = cards[i]
            if (c.type == "if") {
                // 收集同层分支链：if + 连续 elif + 可选 else
                val j = CardRules.chainEnd(cards, i)
                var sig = Sig.NONE
                var matched = false
                for (k in i until j) {
                    val b = cards[k]
                    if (b.type == "else") {
                        log("else → 执行")
                        matched = true
                        sig = execList(b.body)
                        break
                    }
                    val ok = evalCond(b)
                    if (ok) {
                        log("${b.type} ${condText(b)} → 成立")
                        matched = true
                        sig = execList(b.body)
                        break
                    } else {
                        log("${b.type} ${condText(b)} → 不成立")
                    }
                }
                if (!matched) log("分支链无命中（无 else），跳过")
                if (sig != Sig.NONE) return sig
                i = j
                continue
            }
            if (c.type == "elif" || c.type == "else") {
                log("✗ 孤立的 ${c.type} 积木（前面没有 if），已跳过")
                i++
                continue
            }
            val sig = execCard(c)
            if (sig != Sig.NONE) return sig
            i++
        }
        return Sig.NONE
    }

    private suspend fun execCard(card: Card): Sig {
        when (card.type) {
            "delay" -> {
                if (card.ms > 0) {
                    delay(card.ms.toLong())
                    clearCache()
                }
                return Sig.NONE
            }

            "tap" -> {
                val name = PointRefs.displayName(flow, card.ptA)
                val (sw, sh) = screenSize()
                val p = resolvePoint(card.ptA, sw.roundToInt(), sh.roundToInt())
                if (p == null) {
                    log("✗ 点击［$name］：坐标点无法解析（未绑定或依赖的快照未找到）")
                    return Sig.NONE
                }
                val (jx, jy) = jitterPoint(card.jitter.toFloat())
                val hold = card.dur.coerceAtLeast(1).toLong()
                val x = (p.first + jx).coerceIn(0f, sw - 1f)
                val y = (p.second + jy).coerceIn(0f, sh - 1f)
                svc.tap(x, y, hold)
                delay(hold)
                clearCache()
                log("点击［$name］ @(${x.roundToInt()},${y.roundToInt()}) · ${hold}ms")
                return Sig.NONE
            }

            "drag" -> {
                val nameA = PointRefs.displayName(flow, card.ptA)
                val nameB = PointRefs.displayName(flow, card.ptB)
                val (sw, sh) = screenSize()
                val fw = sw.roundToInt(); val fh = sh.roundToInt()
                val a = resolvePoint(card.ptA, fw, fh)
                val b = resolvePoint(card.ptB, fw, fh)
                if (a == null || b == null) {
                    log("✗ 拖动［$nameA］->［$nameB］：坐标点无法解析（未绑定或依赖的快照未找到）")
                    return Sig.NONE
                }
                val dur = card.dur.coerceAtLeast(1).toLong()
                svc.swipe(a.first, a.second, b.first, b.second, dur)
                delay(dur)
                clearCache()
                log("拖动［$nameA］->［$nameB］ (${a.first.roundToInt()},${a.second.roundToInt()}) → (${b.first.roundToInt()},${b.second.roundToInt()}) · ${dur}ms")
                return Sig.NONE
            }

            "while" -> {
                val t0 = System.currentTimeMillis()
                var rounds = 0
                val hasCond = card.snapId.isNotBlank()
                val limits = card.maxRounds > 0 || card.maxTimeMs > 0
                if (!hasCond && !limits) {
                    log("while 1：无限循环（靠 break 或停止键退出）")
                } else {
                    log("while 开始：${whileTitle(card)}")
                }
                while (true) {
                    checkActive()
                    if (card.maxRounds > 0 && rounds >= card.maxRounds) {
                        log("while 达到循环次数上限 ${card.maxRounds}，退出")
                        break
                    }
                    if (card.maxTimeMs > 0 && System.currentTimeMillis() - t0 >= card.maxTimeMs) {
                        log("while 达到运行时间上限 ${card.maxTimeMs}ms，退出")
                        break
                    }
                    if (hasCond) {
                        val ok = evalCond(card)
                        if (!ok) {
                            log("while ${condText(card)} 不成立，退出（共 $rounds 轮）")
                            break
                        }
                    }
                    rounds++
                    val sig = execList(card.body)
                    if (sig == Sig.BREAK) {
                        log("while 收到 break（共 $rounds 轮）")
                        break
                    }
                    if (sig == Sig.STOP) break
                    if (card.intervalMs > 0) {
                        delay(card.intervalMs.toLong())
                        clearCache()
                    }
                }
                return Sig.NONE
            }

            "delayUntil" -> {
                if (card.snapId.isBlank()) {
                    log("✗ DelayUntil：未绑定快照")
                    return Sig.NONE
                }
                val t0 = System.currentTimeMillis()
                val iv = if (card.intervalMs > 0) card.intervalMs.toLong() else 100L
                while (true) {
                    checkActive()
                    val ok = evalCond(card)
                    if (ok) {
                        log("等待直到 ${condText(card)} → 成立（等待 ${System.currentTimeMillis() - t0}ms）")
                        break
                    }
                    if (card.maxTimeMs > 0 && System.currentTimeMillis() - t0 >= card.maxTimeMs) {
                        log("等待直到 ${condText(card)} → 超时 ${card.maxTimeMs}ms，继续")
                        break
                    }
                    delay(iv)
                    clearCache()
                }
                return Sig.NONE
            }

            "break" -> return Sig.BREAK
            "continue" -> return Sig.CONTINUE
            else -> {
                log("✗ 未知卡片类型 ${card.type}")
                return Sig.NONE
            }
        }
    }

    // ---------------- 条件 / 快照查找 ----------------

    private suspend fun evalCond(card: Card): Boolean {
        if (card.snapId.isBlank()) return false
        val snap = flow.snapshots.firstOrNull { it.id == card.snapId } ?: return false
        val th = if (card.thresholdOverride > 0f) card.thresholdOverride else snap.threshold
        val found = locate(snap, fresh = true, threshold = th) != null
        return if (card.notFound) !found else found
    }

    private fun condText(card: Card): String {
        val snap = flow.snapshots.firstOrNull { it.id == card.snapId }
        val nm = snap?.name?.takeIf { it.isNotBlank() } ?: "未绑定快照"
        return (if (card.notFound) "未检测到" else "检测到") + "［$nm］"
    }

    private fun whileTitle(card: Card): String {
        val parts = ArrayList<String>()
        if (card.snapId.isNotBlank()) parts.add(condText(card))
        if (card.maxRounds > 0) parts.add("循环次数<${card.maxRounds}")
        if (card.maxTimeMs > 0) parts.add("运行时间<${formatMs(card.maxTimeMs)}")
        if (card.intervalMs > 0) parts.add("每轮间隔≥${formatMs(card.intervalMs)}")
        return if (parts.isEmpty()) "while 1" else parts.joinToString(" 且 ")
    }

    private fun formatMs(ms: Int): String =
        if (ms % 1000 == 0) "${ms / 1000}s" else "${ms}ms"

    /**
     * 查找某快照：ROI = 固定框 或 绑定两点围成的矩形；命中阈值 threshold。
     * fresh=true 总是重新截图查找并刷新缓存；fresh=false 优先用当前屏幕缓存。
     * 成功且 conf>=threshold 才返回并写入缓存，否则缓存 null 返回 null。
     */
    private suspend fun locate(snap: Snapshot, fresh: Boolean, threshold: Float): Find? {
        if (!fresh && matchCache.containsKey(snap.id)) return matchCache[snap.id]
        if (!resolving.add(snap.id)) return null
        try {
            val tpl = if (snap.file.isNotEmpty()) getSnap(snap.file) else null
            if (tpl == null) {
                if (!fresh) matchCache[snap.id] = null
                return null
            }
            checkActive()
            val frame = svc.capture()
            if (frame == null) {
                log("✗ 截图失败：${svc.captureFailReason()}")
                return null
            }
            checkActive()
            val fw = frame.width
            val fh = frame.height
            val roi = resolveRoi(snap, fw, fh)
            if (roi == null) {
                frame.recycle()
                matchCache[snap.id] = null
                return null
            }
            val finder = TemplateFinder(frame)
            val masks = svc.maskedRects()
            val m = finder.find(tpl, roi, masks, threshold)
            frame.recycle()
            val f = if (m != null && m.conf >= threshold) Find(snap, m.conf, m.left, m.top) else null
            matchCache[snap.id] = f
            return f
        } finally {
            resolving.remove(snap.id)
        }
    }

    private suspend fun resolveRoi(snap: Snapshot, fw: Int, fh: Int): Rect? {
        if (!snap.roiBound) {
            val l = Math.round(snap.rx * fw)
            val t = Math.round(snap.ry * fh)
            val w = Math.round(snap.rw * fw).coerceAtLeast(1)
            val h = Math.round(snap.rh * fh).coerceAtLeast(1)
            return Rect(l, t, l + w, t + h)
        }
        val a = resolvePoint(snap.roiA, fw, fh) ?: return null
        val b = resolvePoint(snap.roiB, fw, fh) ?: return null
        val l = min(a.first, b.first).roundToInt()
        val t = min(a.second, b.second).roundToInt()
        val r = max(a.first, b.first).roundToInt()
        val bt = max(a.second, b.second).roundToInt()
        if (r <= l || bt <= t) return null
        return Rect(l, t, r, bt)
    }

    /** 解析坐标点引用 → 整屏 px；无法解析（未绑定/快照未找到）返回 null */
    private suspend fun resolvePoint(ref: String, fw: Int, fh: Int): Pair<Float, Float>? {
        if (ref.isBlank()) return null
        val absId = PointRefs.parseAbs(ref)
        if (absId != null) {
            val p = flow.points.firstOrNull { it.id == absId } ?: return null
            return (p.x * fw).coerceIn(0f, (fw - 1).toFloat()) to (p.y * fh).coerceIn(0f, (fh - 1).toFloat())
        }
        val rel = PointRefs.parseRel(ref) ?: return null
        val owner = flow.snapshots.firstOrNull { it.id == rel.first } ?: return null
        val rp = owner.rel(rel.second) ?: return null
        val f = locate(owner, fresh = false, threshold = owner.threshold) ?: return null
        val x = (f.left + rp.dx).coerceIn(0f, (fw - 1).toFloat())
        val y = (f.top + rp.dy).coerceIn(0f, (fh - 1).toFloat())
        return x to y
    }

    private fun getSnap(file: String): Bitmap? {
        snapCache[file]?.let { return it }
        val b = store.loadSnapshot(file) ?: return null
        snapCache[file] = b
        return b
    }

    private fun screenSize(): Pair<Float, Float> {
        val (w, h) = svc.displaySize()
        return w.toFloat() to h.toFloat()
    }

    private fun jitterPoint(radiusPx: Float): Pair<Float, Float> {
        if (radiusPx <= 0f) return 0f to 0f
        val ang = Random.nextDouble(0.0, Math.PI * 2)
        val r = sqrt(Random.nextDouble(0.0, 1.0)).toFloat() * radiusPx
        return (cos(ang) * r).toFloat() to (sin(ang) * r).toFloat()
    }
}
