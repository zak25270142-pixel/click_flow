package com.clickflow.app

/**
 * 纯逻辑规则（不依赖 Android，可在电脑 JVM 上直接测试）：
 *  - 分支链分组：if 后连续 elif、末尾可选 else
 *  - 拖入/移出合法性（elif 仅接 if 下方；else 仅接 if/elif 下方且为链尾；不能插进链中间；不能拖进自身后代）
 *  - 积木样板默认值
 */
object CardRules {

    fun isBranchHead(type: String): Boolean = type == "if" || type == "elif"
    fun isBranchTail(type: String): Boolean = type == "elif" || type == "else"

    /** 从 start（应为 if）开始，返回分支链结束后的下标（exclusive） */
    fun chainEnd(cards: List<Card>, start: Int): Int {
        var j = start + 1
        while (j < cards.size && cards[j].type == "elif") j++
        if (j < cards.size && cards[j].type == "else") j++
        return j
    }

    /** 删除/移出该位置是否会留下孤立的 elif / else，或把后续分支并到前一条链上 */
    fun removalOk(list: List<Card>, idx: Int): Boolean {
        if (idx !in list.indices) return false
        val card = list[idx]
        val next = list.getOrNull(idx + 1)
        if (card.type == "if") {
            // if 永远是链头，后面还跟着 elif/else 时不能单独移走
            if (next != null && isBranchTail(next.type)) return false
        } else if (card.type == "elif") {
            // elif 后面还跟着 elif/else 时，只有前面是 if/elif（同一条链的中间）才能移走
            if (next != null && isBranchTail(next.type)) {
                val prev = list.getOrNull(idx - 1)
                if (prev == null || !isBranchHead(prev.type)) return false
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
        // 不能把非分支尾积木插进 if/elif 与其后续 elif/else 之间（会打断链）
        if (prev != null && next != null && isBranchHead(prev.type) && isBranchTail(next.type) && !isBranchTail(card.type)) return false
        return when (card.type) {
            "elif" -> prev != null && isBranchHead(prev.type)
            "else" -> prev != null && isBranchHead(prev.type) && !(next != null && isBranchTail(next.type))
            else -> true
        }
    }

    /** 样板区拖出积木的初始默认值 */
    fun defaultCard(type: String, flow: Flow, ctx: android.content.Context): Card =
        defaultCard(type, flow, AppPrefs.getDefaults(ctx))

    /** 样板区拖出积木的初始默认值 */
    fun defaultCard(type: String, flow: Flow, defs: AppPrefs.Defaults = AppPrefs.Defaults()): Card {
        val pts = PointRefs.allPoints(flow)
        return when (type) {
            "delay" -> Card(type = "delay", ms = defs.delayMs, jitter = defs.delayJitter)
            "tap" -> Card(
                type = "tap",
                ptA = pts.firstOrNull()?.ref ?: "",
                dur = defs.tapDur,
                jitter = defs.tapJitter,
                blocking = defs.tapBlocking
            )
            "drag" -> Card(
                type = "drag",
                ptA = pts.getOrNull(0)?.ref ?: "",
                ptB = pts.getOrNull(1)?.ref ?: pts.getOrNull(0)?.ref ?: "",
                dur = defs.dragDur,
                jitter = defs.dragJitter,
                blocking = defs.dragBlocking
            )
            "path" -> {
                val initPts = mutableListOf<String>()
                pts.getOrNull(0)?.ref?.let { initPts.add(it) }
                val second = pts.getOrNull(1)?.ref ?: pts.getOrNull(0)?.ref
                if (second != null) initPts.add(second)
                Card(
                    type = "path",
                    ptPath = initPts,
                    dur = defs.dragDur.coerceAtLeast(300)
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
                ptA = pts.firstOrNull()?.ref ?: "",
                repeatCount = defs.multiTapCount,
                intervalMs = defs.multiTapInterval,
                dur = defs.tapDur,
                jitter = defs.tapJitter,
                blocking = defs.tapBlocking
            )
            "clickIf" -> {
                val snap = flow.snapshots.firstOrNull { it.rels.isNotEmpty() } ?: flow.snapshots.firstOrNull()
                val relA = snap?.rels?.firstOrNull()?.let { PointRefs.rel(snap.id, it.id) } ?: pts.firstOrNull()?.ref ?: ""
                val relB = snap?.rels?.getOrNull(1)?.let { PointRefs.rel(snap.id, it.id) } ?: relA
                Card(
                    type = "clickIf",
                    snapId = snap?.id ?: "",
                    ptA = relA,
                    ptB = relB,
                    dragMode = false,
                    dur = defs.tapDur,
                    jitter = defs.tapJitter,
                    blocking = defs.tapBlocking
                )
            }
            "break" -> Card(type = "break")
            "continue" -> Card(type = "continue")
            else -> Card(type = type)
        }
    }
}
