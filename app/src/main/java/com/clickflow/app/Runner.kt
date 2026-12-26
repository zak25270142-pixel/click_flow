package com.clickflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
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
 *  - 点击/拖动/轨迹：引用坐标点；绝对点=固定整屏坐标；相对点=所属快照匹配落点的模板中心 + (dx,dy)
 *  - func：调用全局子流程（从 FuncStore 加载其独立的坐标点、快照图库和积木流程），带递归/深度保护
 *  - 任何点击/拖动/轨迹/延时后清空快照匹配缓存（屏幕可能已变）；条件求值每次重新捕获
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
    private data class ExecCtx(
        val flow: Flow,
        val imgDir: File,
        val ctxKey: String,
        val scopedHits: MutableMap<String, Find> = HashMap()
    ) {
        fun fork(extraHit: Find? = null): ExecCtx {
            val copy = HashMap(scopedHits)
            if (extraHit != null) copy[extraHit.snap.id] = extraHit
            return ExecCtx(flow, imgDir, ctxKey, copy)
        }
    }

    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default)
    private val bgJobs = java.util.Collections.synchronizedList(ArrayList<Job>())
    private val snapCache = HashMap<Pair<String, String>, Bitmap>()
    private val funcFlowCache = HashMap<String, Flow?>()
    private val funcStack = ArrayList<String>()

    /** 当前屏幕缓存帧：同一轮连续条件判断复用同一张截图；动作/延时/循环间隔后由 clearCache 释放 */
    private var cachedFrame: Bitmap? = null
    private var cachedMasks: List<Rect> = emptyList()
    /** 同一帧复用的查找器（整屏灰度金字塔只在截新帧时构建一次，别每个条件都重建） */
    private var cachedFinder: TemplateFinder? = null
    /** 帧序号：同一帧上的多次识别结果在可视化层归为一组同时显示 */
    private var frameSeq = 0
    private var cachedFrameSeq = 0
    /** 非阻塞点击暂存：相邻的非阻塞点击合并成一次多指同时点击，遇到其它积木/本轮结束/满 4 个时一起发出 */
    private data class PendingTap(val x: Float, val y: Float, val hold: Long, val label: String, val isRel: Boolean = false)
    private val pendingTaps = ArrayList<PendingTap>()

    /** 当前屏幕下各快照最近一次匹配（按 上下文+快照ID+阈值 缓存，避免 func 与主流程 ID 冲突） */
    private val matchCache = HashMap<Triple<String, String, Float>, Find?>()
    /** locate 递归保护（防脏数据循环依赖） */
    private val resolving = HashSet<Pair<String, String>>()

    val isRunning: Boolean get() = job?.isActive == true

    fun start() {
        if (isRunning) return
        val rootCtx = ExecCtx(flow, store.imgDir, "")
        val initialFuncId = store.editingFuncId
        job = scope.launch {
            listener.onRunning(true)
            log("▶ 开始: ${flow.name}")
            try {
                clearCache()
                pendingTaps.clear()
                resolving.clear()
                funcFlowCache.clear()
                funcStack.clear()
                if (!initialFuncId.isNullOrBlank()) funcStack.add(initialFuncId)
                execList(flow.program, rootCtx)
                flushPendingTaps()
                log("■ 流程结束")
            } catch (c: CancellationException) {
                log("⏸ 暂停：整体打断，下次从头开始")
            } catch (t: Throwable) {
                android.util.Log.e("ClickFlow", "runner error", t)
                log("✗ 出错: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                cancelBgJobs()
                pendingTaps.clear()
                funcStack.clear()
                clearCache()
                listener.onActive(null)
                listener.onRunning(false)
            }
        }
    }

    fun stopNow() {
        cancelBgJobs()
        job?.cancel()
    }

    private fun cancelBgJobs() {
        synchronized(bgJobs) {
            bgJobs.forEach { it.cancel() }
            bgJobs.clear()
        }
    }

    private fun log(s: String) = listener.onLog(s)

    private suspend fun checkActive() {
        val j = kotlin.coroutines.coroutineContext[Job]
        if (j?.isActive != true) throw CancellationException("paused")
    }

    private fun clearCache() {
        matchCache.clear()
        cachedFinder = null
        cachedFrame?.let { try { it.recycle() } catch (_: Throwable) {} }
        cachedFrame = null
        cachedMasks = emptyList()
    }

    /** 把暂存的非阻塞点击一起发出（同一手势多笔 = 同时点多处）；不等待、不清帧缓存（未阻塞） */
    private fun flushPendingTaps() {
        if (pendingTaps.isEmpty()) return
        val batch = pendingTaps.toList()
        pendingTaps.clear()
        val pts = batch.map { Triple(it.x, it.y, it.hold) }
        val ok = svc.tapMany(pts)
        if (!ok) log("✗ 多指点击派发失败（×${batch.size}）")
        for (t in batch) {
            svc.flashTap(t.x, t.y, t.isRel)
            val tag = if (batch.size > 1) " · 同时×${batch.size}" else " · 不阻塞"
            log("点击［${t.label}］ @(${t.x.roundToInt()},${t.y.roundToInt()}) · ${t.hold}ms$tag")
        }
    }

    // ---------------- 执行 ----------------

    private suspend fun execList(cards: List<Card>, ctx: ExecCtx): Sig {
        var i = 0
        while (i < cards.size) {
            checkActive()
            val c = cards[i]
            // 相邻的非阻塞点击攒成一批同时发出；遇到其它积木先把手头这批发掉
            if (!(c.type == "tap" && !c.blocking)) flushPendingTaps()
            if (CardRules.isBranchStarter(c.type)) {
                // 收集同层分支链：if / clickIf 后跟 0~n 个 elif / elseClickIf，末尾可选 0~1 个 else / elseClick
                val j = CardRules.chainEnd(cards, i)
                var sig = Sig.NONE
                var matched = false
                for (k in i until j) {
                    val b = cards[k]
                    when (b.type) {
                        "else" -> {
                            log("else → 执行")
                            matched = true
                            sig = execList(b.body, ctx.fork())
                            break
                        }
                        "elseClick" -> {
                            matched = true
                            execClickOrDragCard(b, ctx)
                            break
                        }
                        "clickIf", "elseClickIf" -> {
                            val snap = b.snapId.takeIf { it.isNotBlank() }
                                ?.let { id -> ctx.flow.snapshots.firstOrNull { it.id == id } }
                            if (snap == null) {
                                log("✗ ${if (b.type == "clickIf") "click if" else "else click if"}：未绑定快照或快照不存在")
                            } else {
                                val th = if (b.thresholdOverride > 0f) b.thresholdOverride else snap.threshold
                                val snapName = snap.name.takeIf { it.isNotBlank() } ?: snap.id
                                val hit = locate(snap, fresh = true, threshold = th, ctx = ctx)
                                if (hit != null) {
                                    matched = true
                                    execClickOrDragCard(b, ctx.fork(hit), condLabel = "检测到［$snapName］")
                                    break
                                } else {
                                    log("${if (b.type == "clickIf") "click if" else "else click if"} 检测到［$snapName］ → 未检测到")
                                }
                            }
                        }
                        else -> {
                            val (ok, hit) = evalCondWithHit(b, ctx)
                            if (ok) {
                                log("${b.type} ${condText(b, ctx)} → 成立")
                                matched = true
                                val passedHit = if (!b.notFound) hit else null
                                sig = execList(b.body, ctx.fork(passedHit))
                                break
                            } else {
                                log("${b.type} ${condText(b, ctx)} → 不成立")
                            }
                        }
                    }
                }
                if (!matched) log("分支链无命中（无 else），跳过")
                if (sig != Sig.NONE) { flushPendingTaps(); return sig }
                i = j
                continue
            }
            if (CardRules.isBranchTail(c.type)) {
                val hint = if (c.detached) "已拆出、未接入分支链" else "前面没有分支头"
                log("✗ 孤立的 ${c.type} 积木（$hint），已跳过")
                i++
                continue
            }
            val sig = execCard(c, ctx)
            if (sig != Sig.NONE) { flushPendingTaps(); return sig }
            i++
        }
        flushPendingTaps()
        return Sig.NONE
    }

    private suspend fun execCard(card: Card, ctx: ExecCtx): Sig {
        when (card.type) {
            "delay" -> {
                if (card.ms > 0) {
                    delay(card.ms.toLong())
                    clearCache()
                }
                return Sig.NONE
            }

            "tap" -> {
                val name = PointRefs.displayName(ctx.flow, card.ptA)
                val (sw, sh) = screenSize()
                val p = resolvePoint(card.ptA, sw.roundToInt(), sh.roundToInt(), ctx)
                if (p == null) {
                    log("✗ 点击［$name］：坐标点无法解析（未绑定或前文未检测到所属快照）")
                    return Sig.NONE
                }
                val (jx, jy) = jitterPoint(card.jitter.toFloat())
                val hold = card.dur.coerceAtLeast(1).toLong()
                val x = (p.first + jx).coerceIn(0f, (sw - 1f).coerceAtLeast(0f))
                val y = (p.second + jy).coerceIn(0f, (sh - 1f).coerceAtLeast(0f))
                val isRel = PointRefs.parseRel(card.ptA) != null
                if (!card.blocking) {
                    pendingTaps.add(PendingTap(x, y, hold, name, isRel))
                    if (pendingTaps.size >= 4) flushPendingTaps()
                    return Sig.NONE
                }
                val ok = svc.tap(x, y, hold)
                if (!ok) log("✗ 点击派发失败［$name］")
                svc.flashTap(x, y, isRel)
                delay(hold)
                clearCache()
                log("点击［$name］ @(${x.roundToInt()},${y.roundToInt()}) · ${hold}ms")
                return Sig.NONE
            }

            "drag", "path" -> {
                val (sw, sh) = screenSize()
                val fw = sw.roundToInt(); val fh = sh.roundToInt()
                if (card.recPathId.isNotBlank()) {
                    val rp = ctx.flow.recordedPaths.firstOrNull { it.id == card.recPathId }
                    if (rp == null || rp.samples.size < 2) {
                        log("✗ 拖动：录制轨迹不存在或采样点不足（请重新绑定录轨）")
                        return Sig.NONE
                    }
                    val pts = rp.samples.map { (it.x * sw) to (it.y * sh) }
                    val durs = rp.samples.drop(1).map { it.dtMs.coerceAtLeast(1).toLong() }
                    val totalDur = durs.sum().coerceAtLeast(1L)
                    val ok = svc.swipeTimedPath(pts, durs)
                    if (!ok) log("✗ 拖动派发失败［录轨:${rp.name}］")
                    else svc.flashDrag(pts, durs)
                    delay(totalDur)
                    clearCache()
                    log("拖动［录轨:${rp.name}］ · ${pts.size}点 · ${totalDur}ms")
                    return Sig.NONE
                }
                val refs = card.effectiveDragPoints()
                if (refs.size < 2) {
                    log("✗ 拖动：至少需要 2 个坐标点")
                    return Sig.NONE
                }
                val resolved = ArrayList<Pair<Float, Float>>(refs.size)
                val names = ArrayList<String>(refs.size)
                for (ref in refs) {
                    val nm = PointRefs.displayName(ctx.flow, ref)
                    val pt = resolvePoint(ref, fw, fh, ctx)
                    if (pt == null) {
                        log("✗ 拖动：坐标点［$nm］无法解析（未绑定或前文未检测到所属快照）")
                        return Sig.NONE
                    }
                    resolved.add(pt)
                    names.add(nm)
                }
                val durs = card.effectiveSegDurs(resolved.size).map { it.coerceAtLeast(1).toLong() }
                val totalDur = durs.sum().coerceAtLeast(1L)
                val ok = svc.swipeTimedPath(resolved, durs)
                if (!ok) log("✗ 拖动派发失败［${names.joinToString(" → ")}］")
                else svc.flashDrag(resolved, durs)
                delay(totalDur)
                clearCache()
                val segHint = if (durs.size in 2..5) " (${durs.joinToString("+")}ms)" else ""
                log("拖动［${names.joinToString(" → ")}］ · ${totalDur}ms$segHint")
                return Sig.NONE
            }

            "func" -> {
                val fid = card.funcId
                if (fid.isBlank()) {
                    log("✗ func：未绑定子流程")
                    return Sig.NONE
                }
                if (fid in funcStack || funcStack.size >= 16) {
                    log("✗ func［$fid］：检测到循环调用或嵌套超限（≥16），已跳过")
                    return Sig.NONE
                }
                val fnFlow = funcFlowCache.getOrPut(fid) { store.loadFunc(fid) }
                if (fnFlow == null) {
                    log("✗ func［$fid］：找不到或已删除，已跳过")
                    return Sig.NONE
                }
                log("▶ 调用 func［${fnFlow.name}］")
                funcStack.add(fid)
                try {
                    val fnCtx = ExecCtx(fnFlow, store.funcImgDir(fid), fid)
                    execList(fnFlow.program, fnCtx)
                } finally {
                    funcStack.removeAt(funcStack.lastIndex)
                }
                log("◀ 返回 func［${fnFlow.name}］")
                return Sig.NONE
            }

            "multiTap" -> {
                val name = PointRefs.displayName(ctx.flow, card.ptA)
                val (sw, sh) = screenSize()
                val p = resolvePoint(card.ptA, sw.roundToInt(), sh.roundToInt(), ctx)
                if (p == null) {
                    log("✗ 连点［$name］：坐标点无法解析（未绑定或前文未检测到所属快照）")
                    return Sig.NONE
                }
                val count = card.repeatCount.coerceAtLeast(1)
                val hold = card.dur.coerceAtLeast(1).toLong()
                val iv = card.intervalMs.coerceAtLeast(0).toLong()
                val isRel = PointRefs.parseRel(card.ptA) != null
                if (card.blocking) {
                    for (idx in 0 until count) {
                        checkActive()
                        val (jx, jy) = jitterPoint(card.jitter.toFloat())
                        val x = (p.first + jx).coerceIn(0f, (sw - 1f).coerceAtLeast(0f))
                        val y = (p.second + jy).coerceIn(0f, (sh - 1f).coerceAtLeast(0f))
                        val ok = svc.tap(x, y, hold)
                        if (!ok) log("✗ 连点第 ${idx + 1}/$count 次派发失败［$name］")
                        svc.flashTap(x, y, isRel)
                        delay(hold)
                        if (idx < count - 1 && iv > 0L) delay(iv)
                    }
                    clearCache()
                    log("连点［$name］ ×$count · 间隔 ${iv}ms · ${hold}ms")
                } else {
                    val gap = iv.coerceAtLeast(1L)
                    val step = hold + gap
                    val maxPerGesture = android.accessibilityservice.GestureDescription.getMaxStrokeCount().coerceIn(1, 10)
                    val strokes = ArrayList<ClickFlowService.TimedTap>(count)
                    for (idx in 0 until count) {
                        val (jx, jy) = jitterPoint(card.jitter.toFloat())
                        val x = (p.first + jx).coerceIn(0f, (sw - 1f).coerceAtLeast(0f))
                        val y = (p.second + jy).coerceIn(0f, (sh - 1f).coerceAtLeast(0f))
                        strokes.add(ClickFlowService.TimedTap(x, y, idx * step, hold))
                    }
                    val totalSpan = (count - 1) * step + hold
                    if (count <= maxPerGesture && totalSpan <= 60_000L) {
                        val ok = svc.tapSequence(strokes)
                        if (!ok) log("✗ 连点派发失败［$name］（×$count）")
                        svc.flashTap(p.first, p.second, isRel)
                    } else {
                        val chunks = strokes.chunked(maxPerGesture)
                        val j = scope.launch {
                            try {
                                for ((ci, batch) in chunks.withIndex()) {
                                    if (!isRunning) break
                                    val base = batch.first().startMs
                                    val relBatch = batch.map { it.copy(startMs = it.startMs - base) }
                                    svc.tapSequence(relBatch)
                                    svc.flashTap(relBatch.first().x, relBatch.first().y, isRel)
                                    if (ci < chunks.lastIndex) {
                                        val nextBase = chunks[ci + 1].first().startMs
                                        delay((nextBase - base).coerceAtLeast(1L))
                                    }
                                }
                            } catch (_: CancellationException) {
                            }
                        }
                        bgJobs.add(j)
                    }
                    clearCache()
                    log("连点［$name］ ×$count · 间隔 ${iv}ms · ${hold}ms（不阻塞）")
                }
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
                    log("while 开始：${whileTitle(card, ctx)}")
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
                    var iterHit: Find? = null
                    if (hasCond) {
                        val (ok, hit) = evalCondWithHit(card, ctx)
                        if (!ok) {
                            log("while ${condText(card, ctx)} 不成立，退出（共 $rounds 轮）")
                            break
                        }
                        if (!card.notFound) iterHit = hit
                    }
                    val roundStart = System.currentTimeMillis()
                    rounds++
                    val sig = execList(card.body, ctx.fork(iterHit))
                    if (sig == Sig.BREAK) {
                        log("while 收到 break（共 $rounds 轮）")
                        break
                    }
                    if (sig == Sig.STOP) break
                    if (card.intervalMs > 0) {
                        val remain = card.intervalMs.toLong() - (System.currentTimeMillis() - roundStart)
                        if (remain > 0L) delay(remain)
                    } else if (!hasCond && card.body.isEmpty()) {
                        // 空体无限循环避免占满 CPU 影响停止响应
                        delay(16L)
                    } else {
                        kotlinx.coroutines.yield()
                    }
                    // 每轮结束清缓存，避免无动作/无间隔的循环下一轮一直复用旧截图
                    clearCache()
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
                    val (ok, hit) = evalCondWithHit(card, ctx)
                    if (ok) {
                        if (!card.notFound && hit != null) {
                            ctx.scopedHits[hit.snap.id] = hit
                        }
                        log("等待直到 ${condText(card, ctx)} → 成立（等待 ${System.currentTimeMillis() - t0}ms）")
                        break
                    }
                    if (card.maxTimeMs > 0 && System.currentTimeMillis() - t0 >= card.maxTimeMs) {
                        log("等待直到 ${condText(card, ctx)} → 超时 ${card.maxTimeMs}ms，继续")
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

    private suspend fun execClickOrDragCard(card: Card, ctx: ExecCtx, condLabel: String = "") {
        val (sw, sh) = screenSize()
        val fw = sw.roundToInt(); val fh = sh.roundToInt()
        val head = when (card.type) {
            "clickIf" -> "click if"
            "elseClickIf" -> "else click if"
            else -> "else click"
        }
        val tag = if (condLabel.isNotEmpty()) "$head $condLabel → " else "$head "
        if (card.dragMode) {
            val nameA = PointRefs.displayName(ctx.flow, card.ptA)
            val nameB = PointRefs.displayName(ctx.flow, card.ptB)
            val a = resolvePoint(card.ptA, fw, fh, ctx)
            val b = resolvePoint(card.ptB, fw, fh, ctx)
            if (a == null || b == null) {
                log("✗ ${tag}拖动［$nameA］->［$nameB］：坐标点无法解析（未绑定或前文未检测到所属快照）")
                return
            }
            val dur = card.dur.coerceAtLeast(1).toLong()
            val ok = svc.swipe(a.first, a.second, b.first, b.second, dur)
            if (!ok) log("✗ $head 拖动派发失败［$nameA］->［$nameB］")
            else svc.flashDrag(listOf(a, b), listOf(dur))
            delay(dur)
            clearCache()
            log("${tag}拖动［$nameA］->［$nameB］ (${a.first.roundToInt()},${a.second.roundToInt()}) → (${b.first.roundToInt()},${b.second.roundToInt()}) · ${dur}ms")
        } else {
            val nameA = PointRefs.displayName(ctx.flow, card.ptA)
            val p = resolvePoint(card.ptA, fw, fh, ctx)
            if (p == null) {
                log("✗ ${tag}点击［$nameA］：坐标点无法解析（未绑定或前文未检测到所属快照）")
                return
            }
            val (jx, jy) = jitterPoint(card.jitter.toFloat())
            val hold = card.dur.coerceAtLeast(1).toLong()
            val x = (p.first + jx).coerceIn(0f, (sw - 1f).coerceAtLeast(0f))
            val y = (p.second + jy).coerceIn(0f, (sh - 1f).coerceAtLeast(0f))
            val isRel = PointRefs.parseRel(card.ptA) != null
            if (!card.blocking) {
                pendingTaps.add(PendingTap(x, y, hold, nameA, isRel))
                if (pendingTaps.size >= 4) flushPendingTaps()
                return
            }
            val ok = svc.tap(x, y, hold)
            if (!ok) log("✗ $head 点击派发失败［$nameA］")
            svc.flashTap(x, y, isRel)
            delay(hold)
            clearCache()
            log("${tag}点击［$nameA］ @(${x.roundToInt()},${y.roundToInt()}) · ${hold}ms")
        }
    }

    // ---------------- 条件 / 快照查找 ----------------

    private suspend fun evalCondWithHit(card: Card, ctx: ExecCtx): Pair<Boolean, Find?> {
        if (card.snapId.isBlank()) return false to null
        val snap = ctx.flow.snapshots.firstOrNull { it.id == card.snapId } ?: return false to null
        val th = if (card.thresholdOverride > 0f) card.thresholdOverride else snap.threshold
        val hit = locate(snap, fresh = true, threshold = th, ctx = ctx)
        val ok = if (card.notFound) hit == null else hit != null
        return ok to hit
    }

    private fun condText(card: Card, ctx: ExecCtx): String {
        val snap = ctx.flow.snapshots.firstOrNull { it.id == card.snapId }
        val nm = snap?.name?.takeIf { it.isNotBlank() } ?: "未绑定快照"
        return (if (card.notFound) "未检测到" else "检测到") + "［$nm］"
    }

    private fun whileTitle(card: Card, ctx: ExecCtx): String {
        val parts = ArrayList<String>()
        if (card.snapId.isNotBlank()) parts.add(condText(card, ctx))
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
    private suspend fun locate(snap: Snapshot, fresh: Boolean, threshold: Float, ctx: ExecCtx): Find? {
        val cacheKey = Triple(ctx.ctxKey, snap.id, threshold)
        if (!fresh && matchCache.containsKey(cacheKey)) return matchCache[cacheKey]
        val resolveKey = ctx.ctxKey to snap.id
        if (!resolving.add(resolveKey)) return null
        try {
            val tpl = if (snap.file.isNotEmpty()) getSnap(snap.file, ctx.imgDir) else null
            if (tpl == null) {
                if (!fresh) matchCache[cacheKey] = null
                return null
            }
            checkActive()
            var capMs = 0L
            var buildMs = 0L
            var frame = cachedFrame
            if (frame == null) {
                val c0 = System.currentTimeMillis()
                frame = svc.capture()
                capMs = System.currentTimeMillis() - c0
                if (frame == null) {
                    log("✗ 截图失败：${svc.captureFailReason()}")
                    return null
                }
                cachedFrame = frame
                cachedMasks = svc.maskedRects()
                val b0 = System.currentTimeMillis()
                cachedFinder = TemplateFinder(frame)
                buildMs = System.currentTimeMillis() - b0
                frameSeq++
                cachedFrameSeq = frameSeq
            }
            checkActive()
            val fw = frame.width
            val fh = frame.height
            val roi = resolveRoi(snap, fw, fh, ctx)
            if (roi == null) {
                matchCache[cacheKey] = null
                return null
            }
            val finder = cachedFinder ?: TemplateFinder(frame).also { cachedFinder = it }
            val tplMask = if (snap.dynMode == DynamicSnapshotAnalyzer.MODE_MASK && snap.maskFile.isNotBlank()) {
                getSnap(snap.maskFile, ctx.imgDir)
            } else null
            val extraTpls = if (snap.dynMode == DynamicSnapshotAnalyzer.MODE_KEYFRAMES && snap.extraFiles.isNotEmpty()) {
                snap.extraFiles.mapNotNull { ef -> getSnap(ef, ctx.imgDir) }
            } else emptyList()
            val f0 = System.currentTimeMillis()
            val m = finder.findMulti(tpl, extraTpls, tplMask, roi, cachedMasks, threshold)
            val findMs = System.currentTimeMillis() - f0
            val f: Find?
            if (m != null && m.conf >= threshold) {
                svc.flashLocate(true, m.left, m.top, tpl.width, tpl.height, roi, cachedFrameSeq)
                f = Find(snap, m.conf, m.left, m.top)
            } else {
                svc.flashLocate(false, 0, 0, 0, 0, roi, cachedFrameSeq)
                f = null
            }
            val nm = snap.name.takeIf { it.isNotBlank() } ?: snap.id
            val dynTag = when (snap.dynMode) {
                DynamicSnapshotAnalyzer.MODE_MASK -> " · 掩码"
                DynamicSnapshotAnalyzer.MODE_KEYFRAMES -> " · ${extraTpls.size + 1}帧"
                else -> ""
            }
            val res = if (f != null) "命中 ${String.format(java.util.Locale.US, "%.2f", f.conf)}" else "未命中"
            log("⏱ 识别［$nm］$dynTag 截图 ${capMs}ms · 建索引 ${buildMs}ms · 查找 ${findMs}ms · $res · 框 ${roi.width()}×${roi.height()}")
            matchCache[cacheKey] = f
            return f
        } finally {
            resolving.remove(resolveKey)
        }
    }

    private suspend fun resolveRoi(snap: Snapshot, fw: Int, fh: Int, ctx: ExecCtx): Rect? {
        if (!snap.roiBound) {
            val l = Math.round(snap.rx * fw)
            val t = Math.round(snap.ry * fh)
            val w = Math.round(snap.rw * fw).coerceAtLeast(1)
            val h = Math.round(snap.rh * fh).coerceAtLeast(1)
            return Rect(l, t, l + w, t + h)
        }
        val a = resolvePoint(snap.roiA, fw, fh, ctx) ?: return null
        val b = resolvePoint(snap.roiB, fw, fh, ctx) ?: return null
        val l = min(a.first, b.first).roundToInt()
        val t = min(a.second, b.second).roundToInt()
        val r = max(a.first, b.first).roundToInt()
        val bt = max(a.second, b.second).roundToInt()
        if (r <= l || bt <= t) return null
        return Rect(l, t, r, bt)
    }

    /** 解析坐标点引用 → 整屏 px；瞄准点仅当当前分支/循环前文已检测到所属快照时才可解析 */
    private suspend fun resolvePoint(ref: String, fw: Int, fh: Int, ctx: ExecCtx): Pair<Float, Float>? {
        if (ref.isBlank()) return null
        val absId = PointRefs.parseAbs(ref)
        if (absId != null) {
            val p = ctx.flow.points.firstOrNull { it.id == absId } ?: return null
            return (p.x * fw).coerceIn(0f, (fw - 1).toFloat()) to (p.y * fh).coerceIn(0f, (fh - 1).toFloat())
        }
        val rel = PointRefs.parseRel(ref) ?: return null
        val owner = ctx.flow.snapshots.firstOrNull { it.id == rel.first } ?: return null
        val rp = owner.rel(rel.second) ?: return null
        val f = ctx.scopedHits[rel.first] ?: return null
        val tpl = getSnap(owner.file, ctx.imgDir) ?: return null
        val x = (f.left + tpl.width / 2f + rp.dx).coerceIn(0f, (fw - 1).toFloat())
        val y = (f.top + tpl.height / 2f + rp.dy).coerceIn(0f, (fh - 1).toFloat())
        return x to y
    }

    private fun getSnap(file: String, imgDir: File): Bitmap? {
        val key = imgDir.absolutePath to file
        snapCache[key]?.let { return it }
        val b = store.loadSnapshotFrom(imgDir, file) ?: return null
        snapCache[key] = b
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
