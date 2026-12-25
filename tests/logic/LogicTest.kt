import com.clickflow.app.*

private var pass = 0
private var fail = 0
private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS  $name") } else { fail++; println("FAIL  $name") }
}
private fun cards(vararg t: String): MutableList<Card> = t.map { Card(type = it) }.toMutableList()

fun main() {
    // ---------- 分支链分组 ----------
    val c1 = cards("while", "if", "elif", "elif", "else", "delay", "if", "elif")
    check("chain if+elif+elif+else 结束于 5", CardRules.chainEnd(c1, 1) == 5)
    check("chain if+elif 无 else 结束于 8", CardRules.chainEnd(c1, 6) == 8)
    val c2 = cards("if", "delay", "else")
    check("else 不跨过 delay 连到 if", CardRules.chainEnd(c2, 0) == 1)

    // ---------- 拖入规则 ----------
    val ifCard = Card(type = "if")
    val delayCard = Card(type = "delay")
    var l = mutableListOf(ifCard)
    check("elif 可接 if 下方", CardRules.insertOk(l, 1, Card(type = "elif")))
    check("elif 不能接在 delay 后", !CardRules.insertOk(mutableListOf(delayCard), 1, Card(type = "elif")))
    check("else 可接 if 下方", CardRules.insertOk(l, 1, Card(type = "else")))
    check("else 不能接 delay 后", !CardRules.insertOk(mutableListOf(delayCard), 1, Card(type = "else")))
    val chain = mutableListOf(Card(type = "if"), Card(type = "elif"))
    check("else 可接 elif 下方", CardRules.insertOk(chain, 2, Card(type = "else")))
    val chainWithElse = mutableListOf(Card(type = "if"), Card(type = "else"))
    check("else 后不能再插 elif", !CardRules.insertOk(chainWithElse, 2, Card(type = "elif")))
    check("else 后不能再插 else", !CardRules.insertOk(chainWithElse, 2, Card(type = "else")))
    check("delay 不能插进 if 与 elif 之间", !CardRules.insertOk(mutableListOf(Card(type = "if"), Card(type = "elif")), 1, delayCard))
    check("delay 不能插进 if 与 else 之间", !CardRules.insertOk(mutableListOf(Card(type = "if"), Card(type = "else")), 1, delayCard))
    check("delay 可插在链后", CardRules.insertOk(mutableListOf(Card(type = "if"), Card(type = "else")), 2, delayCard))
    check("elif 不能插在 else 后", !CardRules.insertOk(chainWithElse, 2, Card(type = "elif")))
    check("elif 可插在 if/else 之间（链 if+elif+else）", CardRules.insertOk(chainWithElse, 1, Card(type = "elif")))

    // ---------- 移出规则 ----------
    val r1 = cards("if", "elif", "else")
    check("不能移走 if 留下 elif/else", !CardRules.removalOk(r1, 0))
    check("可以移走 elif（if 后直接 else 仍合法）", CardRules.removalOk(r1, 1))
    check("可以移走 else", CardRules.removalOk(r1, 2))
    check("孤立的 elif 可直接移走", CardRules.removalOk(cards("elif", "delay"), 0))
    check("if 紧跟在上一条链后也不能移走（会吞掉后续 elif/else）", !CardRules.removalOk(cards("if", "elif", "if", "elif", "else"), 2))
    check("if 紧跟 if 后也不能移走（后续 else 会并到前一条链）", !CardRules.removalOk(cards("if", "if", "else"), 1))
    check("链中间的 elif 可以移走", CardRules.removalOk(cards("if", "elif", "elif", "else"), 2))
    check("链头 if 后面不是分支尾时可移走", CardRules.removalOk(cards("if", "delay"), 0))
    check("新链 elif 后面不是分支尾时可移走", CardRules.removalOk(cards("if", "elif", "delay"), 1))

    // ---------- 不能拖进自身后代 ----------
    val w = Card(type = "while")
    val innerIf = Card(type = "if")
    val deep = Card(type = "delay")
    innerIf.body.add(deep)
    w.body.add(innerIf)
    check("拖进自身直接卡槽被拒", !CardRules.insertOk(w.body, 0, w))
    check("拖进自身深层后代卡槽被拒", !CardRules.insertOk(deep.body, 0, w))
    val other = Card(type = "delay")
    check("拖进无关卡槽允许", CardRules.insertOk(w.body, 0, other))

    // ---------- 坐标点引用 ----------
    val flow = Flow.initial("t")
    flow.points.add(Point("p1", "开始", 0.2f, 0.3f))
    flow.snapshots.add(Snapshot(id = "s1", name = "登录按钮", file = "a.png",
        rels = mutableListOf(RelPoint("r1", "A", 10f, 20f), RelPoint("r2", "B", -5f, 8f))))
    flow.snapshots.add(Snapshot(id = "s2", name = "确认", file = "b.png",
        rels = mutableListOf(RelPoint("r1", "X", 30f, 40f))))
    val refAbs = PointRefs.abs("p1")
    val refRel = PointRefs.rel("s1", "r2")
    check("abs parse", PointRefs.parseAbs(refAbs) == "p1")
    check("rel parse", PointRefs.parseRel(refRel) == ("s1" to "r2"))
    check("display abs", PointRefs.displayName(flow, refAbs) == "开始")
    check("display rel", PointRefs.displayName(flow, refRel) == "B")
    check("display dead", PointRefs.displayName(flow, PointRefs.rel("s9", "r1")) == "已删除坐标点")
    check("allPoints 3 绝对+3 相对", PointRefs.allPoints(flow).size == 4)
    check("initial 流程默认 while 1", Flow.initial().program.size == 1 && Flow.initial().program[0].type == "while")

    // ---------- 查找范围防循环 ----------
    check("绑定自身相对点 → 循环", Flow.wouldCreateRoiCycle(flow, "s1", PointRefs.rel("s1", "r1"), PointRefs.rel("s1", "r2")))
    check("s2 绑定 s1 的相对点（无环）", !Flow.wouldCreateRoiCycle(flow, "s2", PointRefs.rel("s1", "r1"), PointRefs.rel("s1", "r2")))
    // s1 的查找范围改为依赖 s2 的相对点；然后 s2 再依赖 s1 → 环
    flow.snapshots[0].roiBound = true
    flow.snapshots[0].roiA = PointRefs.rel("s2", "r1")
    flow.snapshots[0].roiB = refAbs
    check("s1←s2 后再让 s2←s1 → 检出环", Flow.wouldCreateRoiCycle(flow, "s2", PointRefs.rel("s1", "r1"), refAbs))
    check("s2 绑定 s1 相对点（此时 s1 已依赖 s2）→ 检出环", Flow.wouldCreateRoiCycle(flow, "s2", refAbs, PointRefs.rel("s1", "r1")))

    // ---------- 悬空引用清理 ----------
    val f2 = Flow.initial()
    f2.points.add(Point("p1", "点1", 0.5f, 0.5f))
    f2.snapshots.add(Snapshot(id = "s1", name = "s1", file = "a.png", rels = mutableListOf(RelPoint("r1", "A"))))
    val tap = Card(type = "tap", ptA = PointRefs.abs("p1"))
    val drag = Card(type = "drag", ptA = PointRefs.rel("s1", "r1"), ptB = PointRefs.rel("s2", "r1"))
    val cond = Card(type = "if", snapId = "s2")
    val w2 = Card(type = "while", body = mutableListOf(tap, drag, cond))
    f2.program = mutableListOf(w2)
    f2.snapshots[0].roiBound = true; f2.snapshots[0].roiA = PointRefs.abs("p1"); f2.snapshots[0].roiB = PointRefs.rel("s9", "r1")
    Flow.sanitizeReferences(f2)
    check("悬空 ptB 清空", drag.ptB.isEmpty() && drag.ptA == PointRefs.rel("s1", "r1"))
    check("悬空条件 snapId 清空", cond.snapId.isEmpty())
    check("悬空 roi 绑定退回固定框", !f2.snapshots[0].roiBound)
    check("有效绝对点保留", tap.ptA == PointRefs.abs("p1"))

    // ---------- 默认样板 ----------
    val f3 = Flow.initial()
    f3.points.add(Point("p1", "A", 0.1f, 0.1f)); f3.points.add(Point("p2", "B", 0.9f, 0.9f))
    f3.snapshots.add(Snapshot(id = "s1", name = "快照1", file = "x.png"))
    val dt = CardRules.defaultCard("tap", f3)
    val dd = CardRules.defaultCard("drag", f3)
    val di = CardRules.defaultCard("elif", f3)
    val dw = CardRules.defaultCard("while", f3)
    val du = CardRules.defaultCard("delayUntil", f3)
    check("tap 默认取第一个点 dur40", dt.ptA == PointRefs.abs("p1") && dt.dur == 40)
    check("tap 默认阻塞", dt.blocking)
    check("drag 默认两点 dur300", dd.ptA == PointRefs.abs("p1") && dd.ptB == PointRefs.abs("p2") && dd.dur == 300)
    check("elif 默认绑第一个快照", di.snapId == "s1")
    check("while 默认全空 while1", dw.snapId.isEmpty() && dw.maxRounds == 0 && dw.maxTimeMs == 0 && dw.intervalMs == 0)
    check("delayUntil 默认快照+间隔200", du.snapId == "s1" && du.intervalMs == 200)

    println("==== $pass passed, $fail failed ====")
    if (fail > 0) kotlin.system.exitProcess(1)
}
