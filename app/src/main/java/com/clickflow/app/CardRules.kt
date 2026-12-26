package com.clickflow.app

/**
 * 纯逻辑规则（不依赖 Android，可在电脑 JVM 上直接测试）：
 *  - 分支链分组：if 后连续 elif、末尾可选 else
 *  - 拖入/移出合法性（elif 仅接 if 下方；else 仅接 if/elif 下方且为链尾；不能插进链中间；不能拖进自身后代）
 *  - 积木样板默认值
 */
object CardRules {

    fun isBranchStarter(type: String): Boolean = type == "if" || type == "clickIf"
    fun isBranchMiddle(type: String): Boolean = type == "elif" || type == "elseClickIf"
    fun isBranchEnd(type: String): Boolean = type == "else" || type == "elseClick"
    fun isBranchHead(type: String): Boolean = isBranchStarter(type) || isBranchMiddle(type)
    fun isBranchTail(type: String): Boolean = isBranchMiddle(type) || isBranchEnd(type)

    fun isAttachedBranchTail(card: Card): Boolean = !card.detached && isBranchTail(card.type)

    /** 从 start（应为 if 或 clickIf）开始，返回分支链结束后的下标（exclusive） */
    fun chainEnd(cards: List<Card>, start: Int): Int {
        if (start !in cards.indices || !isBranchStarter(cards[start].type)) return (start + 1).coerceAtMost(cards.size)
        var j = start + 1
        while (j < cards.size && !cards[j].detached && isBranchMiddle(cards[j].type)) j++
        if (j < cards.size && !cards[j].detached && isBranchEnd(cards[j].type)) j++
        return j
    }

    /** 查找包含 idx 或紧接在 idx 之前的分支链起始下标，不存在返回 -1 */
    fun findChainStartForDrop(list: List<Card>, idx: Int): Int {
        for (i in list.indices) {
            if (isBranchStarter(list[i].type)) {
                val end = chainEnd(list, i)
                if (idx in (i + 1)..end) return i
            }
        }
        return -1
    }

    /**
     * 把分支尾积木（elif/elseClickIf/else/elseClick）拖入 sim 的 rawIdx 时，计算最终插入下标：
     *  - elif / elseClickIf：精确插入目标位置（可插在 if - elif - elif 中间），若位于末尾 else/elseClick 之后则前移一格
     *  - else / elseClick：若拖入 if - elif - elif 中间或末尾，自动并入该分支链末尾（保证分支可达）
     * 返回 Pair(实际插入下标, 是否自动调整到链尾)
     */
    fun normalizeBranchDropIndex(sim: List<Card>, rawIdx: Int, card: Card): Pair<Int, Boolean> {
        val idx = rawIdx.coerceIn(0, sim.size)
        if (!isBranchTail(card.type)) return idx to false
        val chainStart = findChainStartForDrop(sim, idx)
        if (chainStart < 0) return idx to false
        val end = chainEnd(sim, chainStart)
        val hasEnd = end > chainStart + 1 && isBranchEnd(sim[end - 1].type) && !sim[end - 1].detached
        return if (isBranchEnd(card.type)) {
            val target = end
            target to (target != idx)
        } else {
            val target = if (hasEnd && idx == end) end - 1 else idx
            target to (target != idx)
        }
    }

    /** 删除/移出 [start, start + count) 是否会留下孤立的已接入分支尾积木 */
    fun chainRemovalOk(list: List<Card>, start: Int, count: Int): Boolean {
        if (count <= 0 || start < 0 || start + count > list.size) return false
        val next = list.getOrNull(start + count) ?: return true
        if (!isAttachedBranchTail(next)) return true
        val prev = list.getOrNull(start - 1) ?: return false
        if (!isBranchHead(prev.type) || prev.detached) return false
        return true
    }

    /** 删除/移出该位置单个积木是否会留下孤立的已接入分支尾积木 */
    fun removalOk(list: List<Card>, idx: Int): Boolean {
        if (idx !in list.indices) return false
        val card = list[idx]
        val next = list.getOrNull(idx + 1)
        if (isBranchStarter(card.type)) {
            if (next != null && isAttachedBranchTail(next)) return false
        } else if (isBranchMiddle(card.type) && !card.detached) {
            if (next != null && isAttachedBranchTail(next)) {
                val prev = list.getOrNull(idx - 1)
                if (prev == null || !isBranchHead(prev.type) || prev.detached) return false
            }
        }
        return true
    }

    /** targetList 是否是 card 自身的 body 或其后代卡槽 */
    fun isOwnDescendant(card: Card, targetList: List<Card>): Boolean {
        if (card.body === targetList) return true
        fun scan(cards: List<Card>): Boolean {
            for (c in cards) {
                if (c.body === targetList) return true
                if (scan(c.body)) return true
            }
            return false
        }
        return scan(card.body)
    }

    /** card 插入 list 的 index 位置是否合法 */
    fun insertOk(list: List<Card>, index: Int, card: Card): Boolean {
        if (isOwnDescendant(card, list)) return false
        val idx = index.coerceIn(0, list.size)
        val prev = list.getOrNull(idx - 1)
        val next = list.getOrNull(idx)
        // 不能把非分支尾积木插进分支头与其后续已接入分支尾之间（会打断链）
        if (prev != null && next != null && isBranchHead(prev.type) && !prev.detached && isAttachedBranchTail(next) && !isBranchTail(card.type)) {
            return false
        }
        // 已拆出的游离分支尾可暂存任意非链内打断位置，或直接拖入任意分支链中间重组
        if (isBranchTail(card.type)) {
            if (card.detached) return true
            val inChain = prev != null && isBranchHead(prev.type) && !prev.detached
            return when {
                isBranchMiddle(card.type) -> inChain
                isBranchEnd(card.type) -> {
                    if (!inChain) return false
                    // 允许拖入 if - elif - elif 的中间（normalizeBranchDropIndex 会并入链尾），仅阻止已有 else/elseClick 重复尾
                    val chainStart = findChainStartForDrop(list, idx)
                    if (chainStart < 0) return false
                    val end = chainEnd(list, chainStart)
                    val hasExistingEnd = end > chainStart + 1 && isBranchEnd(list[end - 1].type) && !list[end - 1].detached
                    !hasExistingEnd
                }
                else -> true
            }
        }
        return true
    }

    /**
     * 计算 card 所处分支/循环前文已检测到的快照 ID 集合：
     *  - 外层包含的 if / elif / while（需 notFound == false 且已绑定快照）
     *  - 同一执行块及祖先块前文的 delayUntil（需 notFound == false 且已绑定快照）
     *  - 若 card 本身是 clickIf / elseClickIf，额外包含其自身检测的 snapId
     */
    fun availableDetectedSnapIds(flow: Flow, card: Card, overrideSnapId: String? = null): Set<String> {
        val out = LinkedHashSet<String>()
        fun scan(list: List<Card>, inherited: Set<String>): Boolean {
            val local = LinkedHashSet(inherited)
            for (c in list) {
                if (c === card) {
                    out.addAll(local)
                    val selfId = overrideSnapId ?: c.snapId
                    if ((c.type == "clickIf" || c.type == "elseClickIf") && selfId.isNotBlank()) {
                        out.add(selfId)
                    }
                    return true
                }
                val childScope = if ((c.type == "if" || c.type == "elif" || c.type == "while") &&
                    !c.notFound && c.snapId.isNotBlank()
                ) {
                    LinkedHashSet(local).apply { add(c.snapId) }
                } else {
                    local
                }
                if (scan(c.body, childScope)) return true
                if (c.type == "delayUntil" && !c.notFound && c.snapId.isNotBlank()) {
                    local.add(c.snapId)
                }
            }
            return false
        }
        scan(flow.program, emptySet())
        return out
    }

    /** 计算在 targetList 的 insertIndex 位置前文已检测到的快照 ID 集合（用于拖入/追加默认点选择） */
    fun availableDetectedSnapIdsForList(flow: Flow, targetList: List<Card>, insertIndex: Int = targetList.size): Set<String> {
        val out = LinkedHashSet<String>()
        fun scan(list: List<Card>, inherited: Set<String>): Boolean {
            val local = LinkedHashSet(inherited)
            if (list === targetList) {
                val limit = insertIndex.coerceIn(0, list.size)
                for (i in 0 until limit) {
                    val c = list[i]
                    if (c.type == "delayUntil" && !c.notFound && c.snapId.isNotBlank()) {
                        local.add(c.snapId)
                    }
                }
                out.addAll(local)
                return true
            }
            for (c in list) {
                val childScope = if ((c.type == "if" || c.type == "elif" || c.type == "while") &&
                    !c.notFound && c.snapId.isNotBlank()
                ) {
                    LinkedHashSet(local).apply { add(c.snapId) }
                } else {
                    local
                }
                if (scan(c.body, childScope)) return true
                if (c.type == "delayUntil" && !c.notFound && c.snapId.isNotBlank()) {
                    local.add(c.snapId)
                }
            }
            return false
        }
        scan(flow.program, emptySet())
        return out
    }

    /** 检查某积木是否引用了前文尚未检测到的瞄准点，若是则返回所属快照 ID 列表 */
    fun outOfScopeRelSnapIds(flow: Flow, card: Card): List<String> {
        val refs = when (card.type) {
            "tap", "multiTap" -> listOf(card.ptA)
            "drag", "path" -> if (card.recPathId.isNotBlank()) emptyList() else card.effectiveDragPoints()
            "clickIf", "elseClickIf" -> if (card.dragMode) listOf(card.ptA, card.ptB) else listOf(card.ptA)
            "elseClick" -> if (card.dragMode) listOf(card.ptA, card.ptB) else listOf(card.ptA)
            else -> emptyList()
        }
        if (refs.isEmpty()) return emptyList()
        val allowed = availableDetectedSnapIds(flow, card)
        val bad = ArrayList<String>()
        for (ref in refs) {
            val snapId = PointRefs.parseRel(ref)?.first ?: continue
            if (snapId !in allowed && snapId !in bad) bad.add(snapId)
        }
        return bad
    }

    /** 样板区拖出积木的初始默认值 */
    fun defaultCard(
        type: String,
        flow: Flow,
        ctx: android.content.Context,
        allowedSnapIds: Set<String> = emptySet()
    ): Card = defaultCard(type, flow, AppPrefs.getDefaults(ctx), allowedSnapIds)

    /** 样板区拖出积木的初始默认值 */
    fun defaultCard(
        type: String,
        flow: Flow,
        defs: AppPrefs.Defaults = AppPrefs.Defaults(),
        allowedSnapIds: Set<String> = emptySet()
    ): Card {
        val scopedPts = PointRefs.scopedPoints(flow, allowedSnapIds)
        val absPts = PointRefs.absPoints(flow)
        return when (type) {
            "delay" -> Card(type = "delay", ms = defs.delayMs)
            "tap" -> Card(
                type = "tap",
                ptA = scopedPts.firstOrNull()?.ref ?: "",
                dur = defs.tapDur,
                jitter = defs.tapJitter,
                blocking = defs.tapBlocking
            )
            "drag", "path" -> {
                val initPts = mutableListOf<String>()
                val p0 = scopedPts.getOrNull(0)?.ref ?: ""
                val p1 = scopedPts.getOrNull(1)?.ref ?: p0
                if (p0.isNotBlank()) initPts.add(p0)
                if (p1.isNotBlank()) initPts.add(p1)
                val segDur = defs.dragDur.coerceAtLeast(1)
                Card(
                    type = "drag",
                    ptA = p0,
                    ptB = p1,
                    ptPath = initPts,
                    segDurs = if (initPts.size >= 2) mutableListOf(segDur) else mutableListOf(),
                    dur = segDur
                )
            }
            "func" -> Card(type = "func")
            "if", "elif" -> Card(type = type, snapId = flow.snapshots.firstOrNull()?.id ?: "", notFound = false, thresholdOverride = 0f)
            "else" -> Card(type = "else")
            "delayUntil" -> Card(
                type = "delayUntil",
                snapId = flow.snapshots.firstOrNull()?.id ?: "",
                notFound = false,
                thresholdOverride = 0f,
                maxTimeMs = defs.untilMaxMs,
                intervalMs = defs.untilIntervalMs
            )
            "while" -> Card(
                type = "while",
                maxRounds = defs.whileMaxRounds,
                maxTimeMs = defs.whileMaxTimeMs,
                intervalMs = defs.whileIntervalMs
            )
            "multiTap" -> Card(
                type = "multiTap",
                ptA = scopedPts.firstOrNull()?.ref ?: "",
                repeatCount = defs.multiTapCount,
                intervalMs = defs.multiTapInterval,
                dur = defs.tapDur,
                jitter = defs.tapJitter,
                blocking = defs.tapBlocking
            )
            "clickIf", "elseClickIf" -> {
                val snap = flow.snapshots.firstOrNull { it.rels.isNotEmpty() } ?: flow.snapshots.firstOrNull()
                val relA = snap?.rels?.firstOrNull()?.let { PointRefs.rel(snap.id, it.id) }
                    ?: scopedPts.firstOrNull()?.ref
                    ?: absPts.firstOrNull()?.ref
                    ?: ""
                val relB = snap?.rels?.getOrNull(1)?.let { PointRefs.rel(snap.id, it.id) } ?: relA
                Card(
                    type = type,
                    snapId = snap?.id ?: "",
                    ptA = relA,
                    ptB = relB,
                    dragMode = false,
                    dur = defs.tapDur,
                    jitter = defs.tapJitter,
                    blocking = defs.tapBlocking
                )
            }
            "elseClick" -> Card(
                type = "elseClick",
                ptA = scopedPts.firstOrNull()?.ref ?: "",
                ptB = scopedPts.getOrNull(1)?.ref ?: scopedPts.firstOrNull()?.ref ?: "",
                dragMode = false,
                dur = defs.tapDur,
                jitter = defs.tapJitter,
                blocking = defs.tapBlocking
            )
            "break" -> Card(type = "break")
            "continue" -> Card(type = "continue")
            else -> Card(type = type)
        }
    }
}
