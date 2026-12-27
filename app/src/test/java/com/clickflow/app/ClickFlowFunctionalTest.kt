package com.clickflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClickFlowFunctionalTest {

    private fun context(): Context = RuntimeEnvironment.getApplication()

    // ---------------- Flow JSON & 序列化 ----------------

    @Test
    fun `flow json round trip preserves points snapshots cards and fixes zero dur`() {
        val f = Flow.initial("测试流程")
        f.points.add(Point("p1", "确定", 0.25f, 0.75f))
        f.snapshots.add(
            Snapshot(
                id = "s1",
                name = "弹窗",
                file = "snap_1.png",
                threshold = 0.9f,
                roiBound = true,
                rx = 0.1f, ry = 0.2f, rw = 0.5f, rh = 0.3f,
                tx = 0.1f, ty = 0.2f, tw = 0.5f, th = 0.3f,
                roiA = PointRefs.abs("p1"),
                roiB = PointRefs.abs("p1"),
                rels = mutableListOf(RelPoint("r1", "关闭", 12.5f, -8f))
            )
        )
        f.program = mutableListOf(
            Card(
                type = "while",
                maxRounds = 3,
                intervalMs = 200,
                body = mutableListOf(
                    Card(type = "if", snapId = "s1", thresholdOverride = 0.92f, body = mutableListOf(
                        Card(type = "tap", ptA = PointRefs.rel("s1", "r1"), dur = 0, jitter = 5, blocking = false)
                    )),
                    Card(type = "else", body = mutableListOf(
                        Card(type = "drag", ptA = PointRefs.abs("p1"), ptB = PointRefs.abs("p1"), dur = 0)
                    ))
                )
            )
        )

        val restored = Flow.fromJson(JSONObject(f.toJson().toString()))
        assertEquals("测试流程", restored.name)
        assertEquals(1, restored.points.size)
        assertEquals(1, restored.snapshots.size)
        assertEquals("关闭", restored.snapshots[0].rels[0].name)
        assertEquals(12.5f, restored.snapshots[0].rels[0].dx, 0.001f)
        val whileCard = restored.program[0]
        assertEquals(3, whileCard.maxRounds)
        val tapCard = whileCard.body[0].body[0]
        assertEquals(40, tapCard.dur) // dur < 1 corrected for tap
        assertFalse(tapCard.blocking)
        val dragCard = whileCard.body[1].body[0]
        assertEquals(300, dragCard.dur) // dur < 1 corrected for drag
    }

    @Test
    fun `old version flow resets to initial while 1`() {
        val legacy = JSONObject().put("version", 2).put("name", "旧流程")
        val f = Flow.fromJson(legacy)
        assertEquals("旧流程", f.name)
        assertEquals(1, f.program.size)
        assertEquals("while", f.program[0].type)
    }

    // ---------------- FlowStore 存档与安全边界 ----------------

    @Test
    fun `flowStore rejects reserved names and path traversal`() {
        val store = FlowStore(context())
        assertTrue(FlowStore.isReservedName("."))
        assertTrue(FlowStore.isReservedName(".."))
        assertTrue(FlowStore.isReservedName(FlowStore.AUTO_KEY))
        assertFalse(store.archiveCurrent(".."))
        assertFalse(store.archiveCurrent("."))
        assertFalse(store.archiveCurrent(FlowStore.AUTO_KEY))
        assertFalse(store.archiveExists(".."))
        assertFalse(store.archiveExists(FlowStore.AUTO_KEY))
        assertEquals("_autobackup(1)", store.uniqueArchiveName(FlowStore.AUTO_KEY))
        assertEquals("..(1)", store.uniqueArchiveName(".."))
    }

    @Test
    fun `flowStore archive save load rename overwrite delete lifecycle works`() {
        val store = FlowStore(context())
        val f = Flow.initial("初始")
        f.points.add(Point("p1", "点A", 0.5f, 0.5f))
        store.save(f)

        assertTrue(store.archiveCurrent("脚本A"))
        assertTrue(store.archiveExists("脚本A"))
        assertEquals("脚本A", store.activeInfo()?.name)
        val keyA = store.activeKey!!

        // Rename to reserved name must fail and keep original intact
        assertFalse(store.renameArchive(keyA, ".."))
        assertFalse(store.renameArchive(keyA, FlowStore.AUTO_KEY))
        assertTrue(store.archiveExists("脚本A"))

        // Rename normally
        assertTrue(store.renameArchive(keyA, "脚本B"))
        assertFalse(store.archiveExists("脚本A"))
        assertTrue(store.archiveExists("脚本B"))
        val keyB = store.activeKey!!
        assertEquals("脚本B", store.activeInfo()?.name)

        // Unique name increments suffix
        assertEquals("脚本B(1)", store.uniqueArchiveName("脚本B"))

        // Modify working flow and overwrite archive
        val f2 = store.load()
        f2.points.add(Point("p2", "点B", 0.2f, 0.2f))
        store.save(f2)
        assertTrue(store.overwriteArchive(keyB))
        assertEquals(2, store.activeInfo()?.components)

        // Delete archive clears active binding
        assertTrue(store.deleteArchive(keyB))
        assertNull(store.activeKey)
        assertFalse(store.archiveExists("脚本B"))
    }

    @Test
    fun `flowStore loadArchive backs up current working flow and restores images`() {
        val store = FlowStore(context())
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.RED)
        store.saveSnapshot(bmp, "t1.png")

        val f1 = Flow.initial("档案1")
        f1.snapshots.add(Snapshot(id = "s1", name = "红块", file = "t1.png"))
        store.save(f1)
        assertTrue(store.archiveCurrent("档案1"))
        val key1 = store.activeKey!!

        store.newBlankWorking()
        val f2 = Flow.initial("临时修改")
        f2.points.add(Point("p9", "临时点", 0.1f, 0.9f))
        store.save(f2)

        assertTrue(store.loadArchive(key1))
        assertEquals("档案1", store.load().name)
        assertNotNull(store.loadSnapshot("t1.png"))
        // _autobackup should contain 临时修改
        val auto = store.listSaves().firstOrNull { it.key == FlowStore.AUTO_KEY }
        assertNotNull(auto)
        assertEquals("临时修改", auto?.name)
    }

    // ---------------- CardRules & Cycle / Sanitize ----------------

    @Test
    fun `cardRules branch chains insertion removal and cycle checks`() {
        val cards = mutableListOf(Card(type = "if"), Card(type = "elif"), Card(type = "else"))
        assertEquals(3, CardRules.chainEnd(cards, 0))
        assertFalse(CardRules.removalOk(cards, 0))
        assertTrue(CardRules.removalOk(cards, 1))
        assertTrue(CardRules.removalOk(cards, 2))
        assertFalse(CardRules.insertOk(cards, 1, Card(type = "delay")))
        assertFalse(CardRules.insertOk(cards, 3, Card(type = "elif")))
        assertTrue(CardRules.insertOk(cards, 2, Card(type = "elif")))

        val flow = Flow.initial("t")
        flow.snapshots.add(Snapshot(id = "s1", name = "S1", rels = mutableListOf(RelPoint("r1", "A"))))
        flow.snapshots.add(Snapshot(id = "s2", name = "S2", rels = mutableListOf(RelPoint("r1", "B"))))
        assertTrue(Flow.wouldCreateRoiCycle(flow, "s1", PointRefs.rel("s1", "r1"), ""))
        flow.snapshots[0].roiBound = true
        flow.snapshots[0].roiA = PointRefs.rel("s2", "r1")
        flow.snapshots[0].roiB = PointRefs.rel("s2", "r1")
        assertTrue(Flow.wouldCreateRoiCycle(flow, "s2", PointRefs.rel("s1", "r1"), ""))
    }

    // ---------------- TemplateFinder 图像识别 ----------------

    private fun drawPattern(size: Int, bg: Int, fg: Int, accent: Int): Bitmap {
        val bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        c.drawColor(bg)
        val p = Paint()
        p.color = fg
        c.drawRect(size * 0.15f, size * 0.15f, size * 0.85f, size * 0.45f, p)
        p.color = accent
        c.drawCircle(size * 0.5f, size * 0.72f, size * 0.18f, p)
        return bm
    }

    @Test
    fun `templateFinder finds exact and masked pattern inside ROI and misses outside ROI`() {
        val frame = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(frame)
        c.drawColor(Color.rgb(240, 240, 245))
        val tpl = drawPattern(48, Color.rgb(30, 60, 120), Color.rgb(240, 200, 40), Color.rgb(220, 60, 60))
        c.drawBitmap(tpl, 100f, 110f, null)

        val finder = TemplateFinder(frame)

        // Exact full-screen match
        val m1 = finder.find(tpl, Rect(0, 0, 240, 240), emptyList(), 0.85f)
        assertNotNull(m1)
        assertEquals(100, m1!!.left)
        assertEquals(110, m1.top)
        assertTrue(m1.conf >= 0.99f)

        // Outside ROI: must not hit threshold
        val mMiss = finder.find(tpl, Rect(0, 0, 90, 90), emptyList(), 0.85f)
        assertTrue("Expected miss outside ROI, got $mMiss", mMiss == null || mMiss.conf < 0.85f)

        // With partial overlay mask covering a corner of the target, still finds it accurately
        val masked = finder.find(tpl, Rect(80, 90, 180, 180), listOf(Rect(100, 110, 116, 126)), 0.85f)
        assertNotNull(masked)
        assertEquals(100, masked!!.left)
        assertEquals(110, masked.top)
        assertTrue("Expected high masked confidence, got $masked", masked.conf >= 0.95f)
    }

    @Test
    fun `templateFinder handles flat solid template and oversized template safely`() {
        val frame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.WHITE)
        val p = Paint().apply { color = Color.rgb(10, 120, 250) }
        Canvas(frame).drawRect(40f, 40f, 80f, 80f, p)

        val tpl = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        tpl.eraseColor(Color.rgb(10, 120, 250))

        val finder = TemplateFinder(frame)
        val m = finder.find(tpl, Rect(30, 30, 90, 90), emptyList(), 0.85f)
        assertNotNull(m)
        assertTrue("Expected high flat template confidence, got $m", m!!.conf >= 0.99f)

        val bigTpl = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        assertNull(finder.find(bigTpl, Rect(0, 0, 120, 120), emptyList(), 0.85f))
        assertNull(finder.find(tpl, Rect(0, 0, 0, 0), emptyList(), 0.85f))
    }

    // ---------------- Activity UI 冒烟测试 ----------------

    @Test
    fun `mainActivity launches and shows disabled start button when accessibility is off`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = controller.get()
        val btnStart = act.findViewById<Button>(R.id.btnStart)
        val btnAcc = act.findViewById<Button>(R.id.btnAccessibility)
        val tvStatus = act.findViewById<TextView>(R.id.tvStatus)

        assertFalse(btnStart.isEnabled)
        assertEquals("开启无障碍服务", btnAcc.text.toString())
        assertTrue(tvStatus.text.toString().contains("未开启"))
        controller.pause().stop().destroy()
    }

    @Test
    fun `archiveActivity guideActivity and programmingActivity launch cleanly`() {
        val archive = Robolectric.buildActivity(ArchiveActivity::class.java).setup()
        assertEquals("0 个", archive.get().findViewById<TextView>(R.id.tvCount).text.toString())
        archive.pause().stop().destroy()

        val guide = Robolectric.buildActivity(GuideActivity::class.java).setup()
        assertNotNull(guide.get().findViewById<Button>(R.id.btnShotTest))
        guide.pause().stop().destroy()

        val prog = Robolectric.buildActivity(ProgrammingActivity::class.java).setup()
        assertNotNull(prog.get())
        prog.pause().stop().destroy()

        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        assertNotNull(settings.get())
        settings.pause().stop().destroy()
    }

    @Test
    fun `appPrefs persists theme scale and component defaults into cardRules`() {
        val ctx = context()
        AppPrefs.setThemeMode(ctx, AppPrefs.THEME_DARK)
        assertEquals(AppPrefs.THEME_DARK, AppPrefs.getThemeMode(ctx))
        assertTrue(AppPrefs.isDark(ctx))

        AppPrefs.setBarScale(ctx, 0.85f)
        assertEquals(0.85f, AppPrefs.getBarScale(ctx), 0.001f)

        val custom = AppPrefs.Defaults(
            tapDur = 90,
            tapJitter = 12,
            tapBlocking = false,
            dragDur = 450,
            delayMs = 1200,
            untilMaxMs = 8000,
            untilIntervalMs = 350,
            whileMaxRounds = 5,
            whileMaxTimeMs = 15000,
            whileIntervalMs = 250,
            multiTapCount = 9,
            multiTapInterval = 80,
            snapThreshold = 0.92f
        )
        AppPrefs.saveDefaults(ctx, custom)
        val flow = Flow.initial("defaults")
        flow.points.add(Point("p1", "点1", 0.5f, 0.5f))
        flow.snapshots.add(
            Snapshot(
                id = "s1",
                name = "弹窗",
                rels = mutableListOf(RelPoint("r1", "关闭", 10f, 10f), RelPoint("r2", "滑到", 40f, 10f))
            )
        )

        val tap = CardRules.defaultCard("tap", flow, ctx)
        assertEquals(90, tap.dur)
        assertEquals(12, tap.jitter)
        assertFalse(tap.blocking)

        val drag = CardRules.defaultCard("drag", flow, ctx)
        assertEquals(450, drag.dur)

        val delay = CardRules.defaultCard("delay", flow, ctx)
        assertEquals(1200, delay.ms)

        val until = CardRules.defaultCard("delayUntil", flow, ctx)
        assertEquals(8000, until.maxTimeMs)
        assertEquals(350, until.intervalMs)

        val w = CardRules.defaultCard("while", flow, ctx)
        assertEquals(5, w.maxRounds)
        assertEquals(15000, w.maxTimeMs)
        assertEquals(250, w.intervalMs)

        val mt = CardRules.defaultCard("multiTap", flow, ctx)
        assertEquals(PointRefs.abs("p1"), mt.ptA)
        assertEquals(9, mt.repeatCount)
        assertEquals(80, mt.intervalMs)
        assertEquals(90, mt.dur)
        assertEquals(12, mt.jitter)
        assertFalse(mt.blocking)

        val cif = CardRules.defaultCard("clickIf", flow, ctx)
        assertEquals("s1", cif.snapId)
        assertEquals(PointRefs.rel("s1", "r1"), cif.ptA)
        assertEquals(PointRefs.rel("s1", "r2"), cif.ptB)
        assertFalse(cif.dragMode)
        assertEquals(90, cif.dur)
        assertFalse(cif.blocking)

        // Reset clean
        AppPrefs.resetDefaults(ctx)
        AppPrefs.setThemeMode(ctx, AppPrefs.THEME_LIGHT)
        AppPrefs.setBarScale(ctx, 1.0f)
    }

    @Test
    fun `multiTap and clickIf json round trip and reference sanitization work`() {
        val f = Flow.initial("新积木测试")
        f.points.add(Point("p1", "主点", 0.3f, 0.7f))
        f.snapshots.add(
            Snapshot(
                id = "s1",
                name = "领奖",
                rels = mutableListOf(RelPoint("r1", "领取", 15f, -10f), RelPoint("r2", "拖到", 80f, -10f))
            )
        )
        f.program = mutableListOf(
            Card(
                type = "while",
                body = mutableListOf(
                    Card(
                        type = "multiTap",
                        ptA = PointRefs.abs("p1"),
                        repeatCount = 12,
                        intervalMs = 35,
                        dur = 0,
                        jitter = 4,
                        blocking = false
                    ),
                    Card(
                        type = "clickIf",
                        snapId = "s1",
                        ptA = PointRefs.rel("s1", "r1"),
                        dragMode = false,
                        dur = 0,
                        jitter = 3,
                        blocking = false,
                        thresholdOverride = 0.91f
                    ),
                    Card(
                        type = "clickIf",
                        snapId = "s1",
                        ptA = PointRefs.rel("s1", "r1"),
                        ptB = PointRefs.rel("s1", "r2"),
                        dragMode = true,
                        dur = 0
                    )
                )
            )
        )

        val restored = Flow.fromJson(JSONObject(f.toJson().toString()))
        val body = restored.program[0].body
        assertEquals(3, body.size)

        val mt = body[0]
        assertEquals("multiTap", mt.type)
        assertEquals(12, mt.repeatCount)
        assertEquals(35, mt.intervalMs)
        assertEquals(40, mt.dur)
        assertEquals(4, mt.jitter)
        assertFalse(mt.blocking)

        val cifClick = body[1]
        assertEquals("clickIf", cifClick.type)
        assertEquals("s1", cifClick.snapId)
        assertFalse(cifClick.dragMode)
        assertEquals(40, cifClick.dur)
        assertEquals(3, cifClick.jitter)
        assertFalse(cifClick.blocking)
        assertEquals(0.91f, cifClick.thresholdOverride, 0.001f)

        val cifDrag = body[2]
        assertEquals("clickIf", cifDrag.type)
        assertTrue(cifDrag.dragMode)
        assertEquals(300, cifDrag.dur)
        assertEquals(PointRefs.rel("s1", "r2"), cifDrag.ptB)

        // Removing s1 clears snapId & rel point refs cleanly
        restored.snapshots.clear()
        Flow.sanitizeReferences(restored)
        assertEquals("", restored.program[0].body[1].snapId)
        assertEquals("", restored.program[0].body[1].ptA)
        assertEquals("", restored.program[0].body[2].ptB)
        assertEquals(PointRefs.abs("p1"), restored.program[0].body[0].ptA)
    }

    @Test
    fun `path and func json round trip and sanitizeReferences clean ptPath`() {
        val f = Flow.initial("轨迹与func测试")
        f.points.add(Point("p1", "起", 0.1f, 0.2f))
        f.points.add(Point("p2", "中", 0.5f, 0.5f))
        f.points.add(Point("p3", "终", 0.9f, 0.8f))
        f.program = mutableListOf(
            Card(
                type = "while",
                body = mutableListOf(
                    Card(
                        type = "path",
                        ptPath = mutableListOf(PointRefs.abs("p1"), PointRefs.abs("p2"), PointRefs.abs("p3")),
                        dur = 0
                    ),
                    Card(
                        type = "func",
                        funcId = "fn_abc123"
                    )
                )
            )
        )

        val restored = Flow.fromJson(JSONObject(f.toJson().toString()))
        val dragCard = restored.program[0].body[0]
        assertEquals("drag", dragCard.type) // legacy "path" auto-normalized to unified "drag"
        assertEquals(listOf(PointRefs.abs("p1"), PointRefs.abs("p2"), PointRefs.abs("p3")), dragCard.ptPath)
        assertEquals(listOf(150, 150), dragCard.segDurs)
        assertEquals(300, dragCard.dur) // dur < 1 fixed to 300 and evenly split across 2 segments

        val funcCard = restored.program[0].body[1]
        assertEquals("func", funcCard.type)
        assertEquals("fn_abc123", funcCard.funcId)

        // Delete p2 and verify ptPath filters out deleted point while keeping segDurs aligned
        restored.points.removeAll { it.id == "p2" }
        Flow.sanitizeReferences(restored)
        assertEquals(listOf(PointRefs.abs("p1"), PointRefs.abs("p3")), restored.program[0].body[0].ptPath)
        assertEquals(1, restored.program[0].body[0].segDurs.size)
    }

    @Test
    fun `global func lifecycle edits images safely and shares across scripts with cycle check`() {
        val store = FlowStore(context())
        // Clean any leftovers
        store.listFuncs().forEach { store.deleteFunc(it.id) }
        store.exitFuncEditing()

        // Prepare main script & archive
        val scriptA = Flow.initial("脚本A")
        scriptA.points.add(Point("p1", "主点", 0.2f, 0.3f))
        store.save(scriptA)
        assertTrue(store.archiveCurrent("脚本A"))
        val keyA = store.activeKey!!

        // Create two global funcs
        val fn1 = store.createFunc("每日签到")
        val fn2 = store.createFunc("子检查")
        assertNotNull(fn1)
        assertNotNull(fn2)
        assertEquals(2, store.listFuncs().size)
        assertEquals("每日签到(1)", store.uniqueFuncName("每日签到"))

        // Edit fn1 in working slot via loadFuncForEditing
        assertTrue(store.loadFuncForEditing(fn1!!.id))
        assertEquals(fn1.id, store.editingFuncId)
        // Save snapshot while editing func -> synced into func img dir on save()
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.GREEN)
        store.saveSnapshot(bmp, "fn_snap.png")

        val workingFunc = store.load()
        workingFunc.points.add(Point("fp1", "签到按钮", 0.8f, 0.9f))
        workingFunc.snapshots.add(Snapshot(id = "fs1", name = "签到图", file = "fn_snap.png"))
        workingFunc.program = mutableListOf(
            Card(type = "tap", ptA = PointRefs.abs("fp1"), dur = 60),
            Card(type = "func", funcId = fn2!!.id)
        )
        store.save(workingFunc)
        assertNotNull(store.loadSnapshotFrom(store.funcImgDir(fn1.id), "fn_snap.png"))

        // Cycle checks: fn1 -> fn2 exists, so fn2 -> fn1 and fn1 -> fn1 would cycle
        val fn2Flow = store.loadFunc(fn2.id)
        assertNotNull(fn2Flow)
        assertTrue(store.wouldCreateFuncCycle(fn1.id, fn1.id))
        assertTrue(store.wouldCreateFuncCycle(fn2.id, fn1.id))
        assertFalse(store.wouldCreateFuncCycle("", fn1.id))

        // Exit func editing restores scriptA & its active archive key
        assertTrue(store.exitFuncEditing())
        assertNull(store.editingFuncId)
        assertEquals(keyA, store.activeKey)
        assertEquals("脚本A", store.load().name)

        // Both 脚本A and a separate 脚本B can reference fn1
        val loadedA = store.load()
        loadedA.program = mutableListOf(Card(type = "func", funcId = fn1.id))
        store.save(loadedA)

        store.newBlankWorking()
        val scriptB = Flow.initial("脚本B")
        scriptB.program = mutableListOf(Card(type = "func", funcId = fn1.id))
        store.save(scriptB)

        val persistedFn1 = store.loadFunc(fn1.id)!!
        assertEquals(1, persistedFn1.points.size)
        assertEquals("签到按钮", persistedFn1.points[0].name)

        // Rename & delete func
        assertTrue(store.renameFunc(fn1.id, "新版签到"))
        assertEquals("新版签到", store.funcInfo(fn1.id)?.name)
        assertTrue(store.deleteFunc(fn1.id))
        assertNull(store.funcInfo(fn1.id))
        assertTrue(store.deleteFunc(fn2.id))
    }

    @Test
    fun `func exit switch and delete never leak _prefunc or pollute _autobackup`() {
        val store = FlowStore(context())
        store.listFuncs().forEach { store.deleteFunc(it.id) }
        store.listSaves().filter { it.key != FlowStore.AUTO_KEY }.forEach { store.deleteArchive(it.key) }
        store.newBlankWorking()

        val fn = store.createFunc("共享子流")!!

        // 1. Unbound draft -> loadFuncForEditing -> _prefunc hidden from listSaves & overwriteArchive rejected
        val draft = Flow.initial("未绑定草稿")
        draft.points.add(Point("p1", "草稿点", 0.4f, 0.4f))
        store.save(draft)

        assertTrue(store.loadFuncForEditing(fn.id))
        val fnFlow = store.load()
        fnFlow.points.add(Point("fp1", "func点", 0.1f, 0.1f))
        store.save(fnFlow)

        assertFalse(store.listSaves().any { it.key == FlowStore.PRE_FUNC_KEY })
        assertFalse(store.overwriteArchive(FlowStore.PRE_FUNC_KEY))

        // Delete active editing func -> restores unbound draft cleanly without leaving blank-but-bound state
        assertTrue(store.deleteFunc(fn.id))
        assertNull(store.editingFuncId)
        assertNull(store.activeKey)
        assertEquals("未绑定草稿", store.load().name)
        assertEquals(1, store.load().points.size)
        assertFalse(java.io.File(context().filesDir, "saves/${FlowStore.PRE_FUNC_KEY}").exists())

        // 2. Bound archive A -> edit func2 -> switch to archive B -> _autobackup must NOT hold func2
        val fn2 = store.createFunc("子流2")!!
        val scriptA = Flow.initial("脚本A")
        scriptA.points.add(Point("pa", "A点", 0.2f, 0.2f))
        store.save(scriptA)
        assertTrue(store.archiveCurrent("脚本A"))
        val keyA = store.activeKey!!

        store.newBlankWorking()
        val scriptB = Flow.initial("脚本B")
        scriptB.points.add(Point("pb", "B点", 0.8f, 0.8f))
        store.save(scriptB)
        assertTrue(store.archiveCurrent("脚本B"))
        val keyB = store.activeKey!!

        assertTrue(store.loadArchive(keyA))
        val oldBackupContent = "脚本B" // from loading A over B
        assertEquals(oldBackupContent, store.listSaves().firstOrNull { it.key == FlowStore.AUTO_KEY }?.name)

        assertTrue(store.loadFuncForEditing(fn2.id))
        val fn2Flow = store.load()
        fn2Flow.points.add(Point("fp2", "func2点", 0.5f, 0.5f))
        store.save(fn2Flow)

        // exitFuncEditing restores A and MUST NOT overwrite _autobackup with fn2
        assertTrue(store.exitFuncEditing())
        assertEquals(keyA, store.activeKey)
        assertEquals("脚本A", store.load().name)
        assertEquals(oldBackupContent, store.listSaves().firstOrNull { it.key == FlowStore.AUTO_KEY }?.name)

        // Switching from unbound draft + func editing directly to archive B saves draft into _autobackup (never func2)
        store.newBlankWorking()
        val unbound2 = Flow.initial("草稿2")
        unbound2.points.add(Point("pu", "U点", 0.3f, 0.3f))
        store.save(unbound2)
        assertTrue(store.loadFuncForEditing(fn2.id))
        assertTrue(store.loadArchive(keyB))
        assertEquals(keyB, store.activeKey)
        assertEquals("草稿2", store.listSaves().firstOrNull { it.key == FlowStore.AUTO_KEY }?.name)
        assertFalse(java.io.File(context().filesDir, "saves/${FlowStore.PRE_FUNC_KEY}").exists())

        store.deleteFunc(fn2.id)
    }

    @Test
    fun `templateFinder distinguishes solid color target from luminance-matched gray distractors`() {
        val frame = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.WHITE)
        val c = Canvas(frame)
        val lumaGray = Color.rgb(76, 76, 76) // same gray luma as pure red (255*77 >> 8 == 76)
        val grayPaint = Paint().apply { color = lumaGray }
        // Place 6 gray distractors (> TOP_K = 5)
        for (i in 0 until 6) {
            val left = 10f + i * 45f
            c.drawRect(left, 20f, left + 32f, 52f, grayPaint)
        }
        val redPaint = Paint().apply { color = Color.rgb(255, 0, 0) }
        c.drawRect(220f, 120f, 252f, 152f, redPaint)

        val tpl = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        tpl.eraseColor(Color.rgb(255, 0, 0))

        val finder = TemplateFinder(frame)
        val m = finder.find(tpl, Rect(0, 0, 320, 200), emptyList(), 0.90f)
        assertNotNull(m)
        assertEquals(220, m!!.left)
        assertEquals(120, m.top)
        assertTrue("Expected high RGB solid match, got $m", m.conf >= 0.99f)
    }

    @Test
    fun `cardRules covers deep descendant and branch edge cases`() {
        val w = Card(type = "while")
        val innerIf = Card(type = "if")
        val deep = Card(type = "delay")
        innerIf.body.add(deep)
        w.body.add(innerIf)
        assertFalse(CardRules.insertOk(w.body, 0, w))
        assertFalse(CardRules.insertOk(deep.body, 0, w))
        assertTrue(CardRules.insertOk(w.body, 0, Card(type = "delay")))

        val ifIfElse = mutableListOf(Card(type = "if"), Card(type = "if"), Card(type = "else"))
        assertFalse(CardRules.removalOk(ifIfElse, 1))
        val elifDelay = mutableListOf(Card(type = "elif"), Card(type = "delay"))
        assertTrue(CardRules.removalOk(elifDelay, 0))

        val f = Flow.initial()
        f.points.add(Point("p1", "A", 0.1f, 0.1f))
        f.points.add(Point("p2", "B", 0.9f, 0.9f))
        f.snapshots.add(Snapshot(id = "s1", name = "快照1", file = "x.png"))
        val drag = CardRules.defaultCard("drag", f)
        assertEquals(PointRefs.abs("p1"), drag.ptA)
        assertEquals(PointRefs.abs("p2"), drag.ptB)
        assertEquals(300, drag.dur)
        val du = CardRules.defaultCard("delayUntil", f)
        assertEquals("s1", du.snapId)
        assertEquals(200, du.intervalMs)
    }

    @Test
    fun `analyzeForwardedGesture distinguishes controlled drag, paused stop, flick, tap and long press`() {
        val dp = 3f
        // 1. Short tap
        val tap = ClickFlowService.analyzeForwardedGesture(
            listOf(
                ClickFlowService.TouchSample(100f, 200f, 0L),
                ClickFlowService.TouchSample(102f, 201f, 65L)
            ),
            moved = false,
            density = dp
        )
        assertTrue(tap is ClickFlowService.ForwardedPlan.Tap)
        assertEquals(65L, (tap as ClickFlowService.ForwardedPlan.Tap).durationMs)

        // 2. Long press
        val hold = ClickFlowService.analyzeForwardedGesture(
            listOf(
                ClickFlowService.TouchSample(100f, 200f, 0L),
                ClickFlowService.TouchSample(101f, 200f, 620L)
            ),
            moved = false,
            density = dp
        )
        assertTrue(hold is ClickFlowService.ForwardedPlan.Tap)
        assertEquals(620L, (hold as ClickFlowService.ForwardedPlan.Tap).durationMs)

        // 3. Long controlled drag ending slowly -> fast sweep + 110ms stationary settle (no overshoot fling)
        val slowDragSamples = listOf(
            ClickFlowService.TouchSample(500f, 1800f, 0L),
            ClickFlowService.TouchSample(500f, 1200f, 400L),
            ClickFlowService.TouchSample(500f, 400f, 900L),
            ClickFlowService.TouchSample(500f, 388f, 1020L)
        )
        val slowPlan = ClickFlowService.analyzeForwardedGesture(slowDragSamples, moved = true, density = dp)
        assertTrue("Expected ControlledDrag, got $slowPlan", slowPlan is ClickFlowService.ForwardedPlan.ControlledDrag)
        slowPlan as ClickFlowService.ForwardedPlan.ControlledDrag
        assertTrue(slowPlan.sweepDurationMs in 130L..320L)
        assertEquals(110L, slowPlan.holdMs)

        // 4. Fast drag followed by a 80ms pause with tiny jitter before lift -> must STILL be ControlledDrag
        val pausedAfterFast = listOf(
            ClickFlowService.TouchSample(500f, 1500f, 0L),
            ClickFlowService.TouchSample(500f, 600f, 100L),
            ClickFlowService.TouchSample(500f, 595f, 140L),
            ClickFlowService.TouchSample(500f, 597f, 185L)
        )
        val pausedPlan = ClickFlowService.analyzeForwardedGesture(pausedAfterFast, moved = true, density = dp)
        assertTrue("Expected ControlledDrag after settle pause, got $pausedPlan", pausedPlan is ClickFlowService.ForwardedPlan.ControlledDrag)

        // 5. Continuous fast flick -> Fling matched to release speed
        val flickSamples = listOf(
            ClickFlowService.TouchSample(500f, 1400f, 0L),
            ClickFlowService.TouchSample(500f, 1100f, 30L),
            ClickFlowService.TouchSample(500f, 700f, 60L),
            ClickFlowService.TouchSample(500f, 350f, 85L)
        )
        val flingPlan = ClickFlowService.analyzeForwardedGesture(flickSamples, moved = true, density = dp)
        assertTrue("Expected Fling, got $flingPlan", flingPlan is ClickFlowService.ForwardedPlan.Fling)
        flingPlan as ClickFlowService.ForwardedPlan.Fling
        assertTrue(flingPlan.durationMs in 90L..380L)
    }

    @Test
    fun `popupCardLayout centers card and keeps header and footer fixed while inner body scrolls`() {
        val ctx = context()
        fun buildCard(contentH: Int, maxCardH: Int): Triple<FrameLayout, PopupCardLayout, BoundedScrollView> {
            val root = FrameLayout(ctx).apply { setPadding(20, 60, 20, 40) }
            val card = PopupCardLayout(ctx, maxCardH).apply { setPadding(24, 20, 24, 20) }
            val head = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 80)
            }
            val body = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = contentH
            }
            val scroll = BoundedScrollView(ctx, maxCardH).apply {
                addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val foot = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 90)
            }
            card.scrollBody = scroll
            card.addView(head)
            card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(foot)
            root.addView(card, FrameLayout.LayoutParams(600, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            return Triple(root, card, scroll)
        }

        // Case A: Tall overflowing form inside 900px screen -> caps at maxCardH (650), keeps head & foot visible, centers vertically
        val (rootTall, cardTall, scrollTall) = buildCard(contentH = 1400, maxCardH = 650)
        rootTall.measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        rootTall.layout(0, 0, 800, 1200)
        assertEquals(650, cardTall.measuredHeight)
        assertEquals(440, scrollTall.measuredHeight) // 650 - (20+20 pad + 80 head + 90 foot) = 440
        // Centered vertically within padded (top=60, bottom=1160) -> midpoint 610, card center = 610
        val paddedCenterY = (60 + (1200 - 40)) / 2
        val cardCenterY = (cardTall.top + cardTall.bottom) / 2
        assertEquals(paddedCenterY, cardCenterY)
        assertTrue(cardTall.top >= 60)
        assertTrue(cardTall.bottom <= 1160)

        // Case B: Short form -> hugs content tightly
        val (rootShort, cardShort, scrollShort) = buildCard(contentH = 180, maxCardH = 650)
        rootShort.measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        rootShort.layout(0, 0, 800, 1200)
        assertEquals(180, scrollShort.measuredHeight)
        assertEquals(20 + 20 + 80 + 180 + 90, cardShort.measuredHeight)

        // Case C: Shrunk viewport (e.g. soft keyboard open leaving 500px total height -> 400px padded) -> adapts cleanly without clipping
        rootTall.measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(500, MeasureSpec.EXACTLY))
        rootTall.layout(0, 0, 800, 500)
        assertEquals(400, cardTall.measuredHeight)
        assertEquals(190, scrollTall.measuredHeight) // 400 - 210 = 190
        assertTrue(cardTall.top >= 60)
        assertTrue(cardTall.bottom <= 460)
    }

    @Test
    fun `branch chain rules support clickIf elseClickIf elseClick combinations`() {
        val c1 = Card(type = "clickIf", snapId = "s1", ptA = PointRefs.rel("s1", "r1"))
        val c2 = Card(type = "elseClickIf", snapId = "s2", ptA = PointRefs.rel("s2", "r2"), dragMode = true, ptB = PointRefs.rel("s2", "r2"), dur = 0)
        val c3 = Card(type = "elseClick", ptA = PointRefs.abs("p1"), dragMode = true, ptB = PointRefs.abs("p2"), dur = 0)
        val f = Flow(name = "分支测试", program = mutableListOf(c1, c2, c3))
        val restored = Flow.fromJson(JSONObject(f.toJson().toString()))
        assertEquals(3, restored.program.size)
        assertEquals(300, restored.program[1].dur)
        assertEquals(300, restored.program[2].dur)

        // chainEnd spans clickIf + elseClickIf + elseClick atomically
        assertEquals(3, CardRules.chainEnd(restored.program, 0))

        // Insertion & removal rules
        assertFalse(CardRules.removalOk(restored.program, 0))
        assertTrue(CardRules.removalOk(restored.program, 1))
        assertTrue(CardRules.removalOk(restored.program, 2))
        assertTrue(CardRules.chainRemovalOk(restored.program, 0, 3))
        assertFalse(CardRules.insertOk(restored.program, 1, Card(type = "tap")))
        assertFalse(CardRules.insertOk(restored.program, 3, Card(type = "elseClickIf")))
        assertTrue(CardRules.insertOk(restored.program, 2, Card(type = "elseClickIf")))

        // Mixed if -> elseClickIf -> elseClick chain
        val mixed = mutableListOf(Card(type = "if"), Card(type = "elseClickIf"), Card(type = "elseClick"))
        assertEquals(3, CardRules.chainEnd(mixed, 0))
        assertFalse(CardRules.removalOk(mixed, 0))
        assertTrue(CardRules.insertOk(mutableListOf(Card(type = "if"), Card(type = "elif")), 2, Card(type = "elseClick")))
        assertTrue(CardRules.insertOk(mutableListOf(Card(type = "clickIf")), 1, Card(type = "elif")))
    }

    @Test
    fun `aim point scoping allows relative points only after prior detection in current branch or loop`() {
        val f = Flow(
            name = "瞄准点作用域",
            points = mutableListOf(Point("p1", "绝对点A", 0.5f, 0.5f)),
            snapshots = mutableListOf(
                Snapshot(id = "s1", name = "弹窗1", file = "s1.png", rels = mutableListOf(RelPoint("r1", "瞄点1", 10f, 0f))),
                Snapshot(id = "s2", name = "弹窗2", file = "s2.png", rels = mutableListOf(RelPoint("r2", "瞄点2", -10f, 0f)))
            )
        )

        val relS1 = PointRefs.rel("s1", "r1")
        val relS2 = PointRefs.rel("s2", "r2")

        val tapBefore = Card(type = "tap", ptA = relS1)
        val ifFoundS1 = Card(type = "if", snapId = "s1", notFound = false)
        val tapInsideIf = Card(type = "tap", ptA = relS1)
        val nestedWhile = Card(type = "while", snapId = "s2", notFound = false)
        val tapInsideNestedWhile = Card(type = "tap", ptA = relS2)
        ifFoundS1.body.addAll(listOf(tapInsideIf, nestedWhile))
        nestedWhile.body.add(tapInsideNestedWhile)

        val ifNotFoundS1 = Card(type = "if", snapId = "s1", notFound = true)
        val tapInsideNotFound = Card(type = "tap", ptA = relS1)
        ifNotFoundS1.body.add(tapInsideNotFound)

        val clickIfSelf = Card(type = "clickIf", snapId = "s1", ptA = relS1)
        val elseClickAfterClickIf = Card(type = "elseClick", ptA = relS1) // cannot use s1 when clickIf missed

        val waitS2 = Card(type = "delayUntil", snapId = "s2", notFound = false)
        val tapAfterWait = Card(type = "tap", ptA = relS2)
        val outerAfterBranch = Card(type = "tap", ptA = relS1) // s1 was only inside if/clickIf, out of scope here

        f.program = mutableListOf(
            tapBefore,
            ifFoundS1,
            ifNotFoundS1,
            clickIfSelf,
            elseClickAfterClickIf,
            outerAfterBranch,
            waitS2,
            tapAfterWait
        )

        assertEquals(emptySet<String>(), CardRules.availableDetectedSnapIds(f, tapBefore))
        assertEquals(listOf("s1"), CardRules.outOfScopeRelSnapIds(f, tapBefore))

        assertEquals(setOf("s1"), CardRules.availableDetectedSnapIds(f, tapInsideIf))
        assertEquals(emptyList<String>(), CardRules.outOfScopeRelSnapIds(f, tapInsideIf))

        assertEquals(setOf("s1", "s2"), CardRules.availableDetectedSnapIds(f, tapInsideNestedWhile))
        assertEquals(emptySet<String>(), CardRules.availableDetectedSnapIds(f, tapInsideNotFound))
        assertEquals(listOf("s1"), CardRules.outOfScopeRelSnapIds(f, tapInsideNotFound))

        assertEquals(setOf("s1"), CardRules.availableDetectedSnapIds(f, clickIfSelf))
        assertEquals(emptyList<String>(), CardRules.outOfScopeRelSnapIds(f, clickIfSelf))

        // Failed if/clickIf branch must NOT leak its snapId into elseClick
        assertEquals(emptySet<String>(), CardRules.availableDetectedSnapIds(f, elseClickAfterClickIf))
        assertEquals(listOf("s1"), CardRules.outOfScopeRelSnapIds(f, elseClickAfterClickIf))

        // outerAfterBranch is before waitS2 and after if/clickIf ended
        assertEquals(emptySet<String>(), CardRules.availableDetectedSnapIds(f, outerAfterBranch))

        // After delayUntil(s2), s2 is available to subsequent siblings
        assertEquals(setOf("s2"), CardRules.availableDetectedSnapIds(f, tapAfterWait))
        assertEquals(emptyList<String>(), CardRules.outOfScopeRelSnapIds(f, tapAfterWait))

        // Scoped point options exclude undetected rel points & defaultCard never picks out-of-scope rel points
        val unScopedOpts = PointRefs.scopedPoints(f, CardRules.availableDetectedSnapIds(f, tapBefore))
        assertEquals(listOf(PointRefs.abs("p1")), unScopedOpts.map { it.ref })
        val flowNoAbs = Flow(snapshots = f.snapshots)
        val defaultOutTap = CardRules.defaultCard("tap", flowNoAbs, allowedSnapIds = emptySet())
        assertEquals("", defaultOutTap.ptA)
        val defaultInTap = CardRules.defaultCard("tap", flowNoAbs, allowedSnapIds = setOf("s1"))
        assertEquals(relS1, defaultInTap.ptA)
    }

    @Test
    fun `programming activity renders click if inline layout and new branch cards`() {
        val ctx = context()
        val store = FlowStore(ctx)
        val flow = Flow(
            name = "排版冒烟",
            points = mutableListOf(Point("p1", "点A", 0.3f, 0.3f), Point("p2", "点B", 0.7f, 0.7f)),
            snapshots = mutableListOf(
                Snapshot(id = "s1", name = "确定框", file = "s1.png", rels = mutableListOf(RelPoint("r1", "确认", 0f, 0f)))
            ),
            program = mutableListOf(
                Card(type = "clickIf", snapId = "s1", ptA = PointRefs.rel("s1", "r1")),
                Card(type = "elseClickIf", snapId = "s1", ptA = PointRefs.abs("p1"), ptB = PointRefs.abs("p2"), dragMode = true),
                Card(type = "elseClick", ptA = PointRefs.abs("p1")),
                Card(type = "tap", ptA = PointRefs.rel("s1", "r1")) // out-of-scope warning
            )
        )
        store.save(flow)

        val act = Robolectric.buildActivity(ProgrammingActivity::class.java).setup().get()
        val texts = collectTexts(act.window.decorView)
        assertTrue(texts.contains("click"))
        assertTrue(texts.contains("if 检测到"))
        assertTrue(texts.contains("确定框"))
        assertTrue(texts.contains("else drag"))
        assertTrue(texts.contains("else click"))
        assertTrue(texts.any { it.contains("瞄准点未在前文检测") })
        assertTrue(texts.contains("新建为 func"))
        assertTrue(texts.contains("完成"))
        assertFalse(texts.contains("末尾区域 · 拖到此处追加"))
        assertNull(findViewByTag(act.window.decorView, "bottom_drop_zone"))
        val rootList = findViewByTag(act.window.decorView, "script_root_list")
        assertNotNull(rootList)
        assertTrue("Expected generous bottom padding on script list", rootList!!.paddingBottom >= (150 * act.resources.displayMetrics.density).toInt())
        assertTrue(countViewsOfType<ScratchBranchChainLayout>(act.window.decorView) >= 1)
        assertTrue(countViewsOfType<ScratchActionIconView>(act.window.decorView) >= 3)
        val detachBtn = findViewByTag(act.window.decorView, "detach_arm_btn")
        assertNotNull(detachBtn)
    }

    @Test
    fun `detached branch tails serialize cleanly and normalize mid-chain recombination`() {
        val cIf = Card(type = "if", snapId = "s1")
        val cElif1 = Card(type = "elif", snapId = "s2")
        val cElif2 = Card(type = "elif", snapId = "s3")
        val cDetachedElse = Card(type = "elseClick", ptA = PointRefs.abs("p1"), detached = true)

        val f = Flow(name = "拆出重组", program = mutableListOf(cIf, cElif1, cElif2, cDetachedElse))
        val restored = Flow.fromJson(JSONObject(f.toJson().toString()))
        assertFalse(restored.program[1].detached)
        assertTrue(restored.program[3].detached)

        // chainEnd stops before detached card
        assertEquals(3, CardRules.chainEnd(restored.program, 0))
        // detached card does not block removal of preceding block
        assertTrue(CardRules.removalOk(restored.program, 2))
        // detached tail can be placed standalone anywhere
        assertTrue(CardRules.insertOk(listOf(Card(type = "tap")), 1, Card(type = "elseClick", detached = true)))

        // Mid-chain drop normalization:
        val chain = listOf(Card(type = "if"), Card(type = "elif"), Card(type = "elif"))
        // elif / elseClickIf dropped at index 2 stays at index 2 (middle)
        val (midPos, midAdj) = CardRules.normalizeBranchDropIndex(chain, 2, Card(type = "elseClickIf"))
        assertEquals(2, midPos)
        assertFalse(midAdj)
        // else / elseClick dropped at index 1 or 2 moves to end (index 3)
        val (endPos, endAdj) = CardRules.normalizeBranchDropIndex(chain, 1, Card(type = "elseClick"))
        assertEquals(3, endPos)
        assertTrue(endAdj)
        assertTrue(CardRules.insertOk(chain, 1, Card(type = "elseClick")))
        // Existing attached else prevents duplicate else
        val closedChain = listOf(Card(type = "if"), Card(type = "elif"), Card(type = "else"))
        assertFalse(CardRules.insertOk(closedChain, 1, Card(type = "elseClick")))
        val (beforeElsePos, beforeElseAdj) = CardRules.normalizeBranchDropIndex(closedChain, 3, Card(type = "elseClickIf"))
        assertEquals(2, beforeElsePos)
        assertTrue(beforeElseAdj)
    }

    @Test
    fun `flowStore createFuncFromFlow clones script and snapshots without mutating source`() {
        val store = FlowStore(context())
        store.listFuncs().forEach { store.deleteFunc(it.id) }
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLUE)
        store.saveSnapshot(bmp, "src_snap.png")

        val src = Flow(
            name = "主脚本",
            points = mutableListOf(Point("p1", "主点", 0.5f, 0.5f)),
            snapshots = mutableListOf(Snapshot(id = "s1", name = "蓝块", file = "src_snap.png")),
            program = mutableListOf(Card(type = "tap", ptA = PointRefs.abs("p1"), dur = 80))
        )
        val info = store.createFuncFromFlow("复用脚本", src, store.imgDir)
        assertNotNull(info)
        val loaded = store.loadFunc(info!!.id)!!
        assertEquals("复用脚本", loaded.name)
        assertEquals(1, loaded.points.size)
        assertEquals(1, loaded.snapshots.size)
        assertNotNull(store.loadSnapshotFrom(store.funcImgDir(info.id), "src_snap.png"))

        // Mutating source flow does not mutate created func
        src.points.clear()
        val reloaded = store.loadFunc(info.id)!!
        assertEquals(1, reloaded.points.size)
        store.deleteFunc(info.id)
    }

    @Test
    fun `scratchBranchChainLayout merges mixed container and leaf arms and computes intra-arm drop offsets`() {
        val ctx = context()
        val chain = ScratchBranchChainLayout(
            context = ctx,
            dp = 2f,
            fillColor = ProgrammingActivity.COL_BRANCH,
            strokeColor = 0xFFC2410C.toInt()
        )
        val h0 = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 60) }
        val p0 = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40) }
        val h1 = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50) }
        val h2 = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50) }
        chain.addArm(h0, p0)
        chain.addArm(h1, null)
        chain.addArm(h2, null)
        chain.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        chain.layout(0, 0, 400, chain.measuredHeight)

        assertEquals(3, chain.arms.size)
        assertEquals(0, chain.intraArmInsertOffset(10f))
        assertEquals(1, chain.intraArmInsertOffset(115f))
        assertEquals(2, chain.intraArmInsertOffset(165f))
        assertEquals(3, chain.intraArmInsertOffset(190f))
        assertEquals(h1.top.toFloat(), chain.intraArmSeamY(1), 0.1f)
        assertEquals(h2.top.toFloat(), chain.intraArmSeamY(2), 0.1f)
    }

    @Test
    fun `unified drag migrates legacy fields preserves segDurs and supports recorded path`() {
        val f = Flow.initial("统一拖动")
        f.points.add(Point("p1", "起", 0.1f, 0.2f))
        f.points.add(Point("p2", "中", 0.5f, 0.5f))
        f.points.add(Point("p3", "终", 0.9f, 0.8f))
        f.recordedPaths.add(
            RecordedPath(
                id = "path1",
                name = "画Z字",
                samples = mutableListOf(
                    PathSample(0.1f, 0.2f, 0),
                    PathSample(0.8f, 0.2f, 120),
                    PathSample(0.2f, 0.8f, 340),
                    PathSample(0.9f, 0.8f, 180)
                )
            )
        )
        // Legacy 2-point drag (no ptPath/segDurs)
        val legacyDrag = Card(type = "drag", ptA = PointRefs.abs("p1"), ptB = PointRefs.abs("p3"), dur = 420)
        // Multi-point drag with variable segment intervals
        val varDrag = Card(
            type = "drag",
            ptPath = mutableListOf(PointRefs.abs("p1"), PointRefs.abs("p2"), PointRefs.abs("p3")),
            segDurs = mutableListOf(120, 680),
            dur = 800
        )
        // Recorded path drag
        val recDrag = Card(type = "drag", recPathId = "path1", dur = 640)
        f.program = mutableListOf(legacyDrag, varDrag, recDrag)

        val restored = Flow.fromJson(JSONObject(f.toJson().toString()))
        assertEquals(1, restored.recordedPaths.size)
        assertEquals(640, restored.recordedPaths[0].totalDurationMs())

        val rLegacy = restored.program[0]
        assertEquals("drag", rLegacy.type)
        assertEquals(listOf(PointRefs.abs("p1"), PointRefs.abs("p3")), rLegacy.effectiveDragPoints())
        assertEquals(listOf(420), rLegacy.effectiveSegDurs())

        val rVar = restored.program[1]
        assertEquals(listOf(120, 680), rVar.segDurs)
        assertEquals(800, rVar.dur)

        val rRec = restored.program[2]
        assertEquals("path1", rRec.recPathId)

        // Removing recorded path clears dangling recPathId
        restored.recordedPaths.clear()
        Flow.sanitizeReferences(restored)
        assertEquals("", restored.program[2].recPathId)
    }

    @Test
    fun `simplifyPathSamples preserves start end pauses and caps points`() {
        val raw = ArrayList<ClickFlowService.TouchSample>()
        var t = 1000L
        raw.add(ClickFlowService.TouchSample(100f, 200f, t))
        // Dense move segment
        for (i in 1..120) {
            t += 10L
            raw.add(ClickFlowService.TouchSample(100f + i * 5f, 200f, t))
        }
        // Pause beat >= 120ms
        t += 260L
        raw.add(ClickFlowService.TouchSample(700f, 200f, t))
        // Final swipe down
        t += 80L
        raw.add(ClickFlowService.TouchSample(700f, 500f, t))

        val simplified = Flow.simplifyPathSamples(raw, screenW = 1000f, screenH = 1000f, minDistPx = 8f, maxPoints = 40)
        assertTrue(simplified.size in 3..40)
        assertEquals(0.1f, simplified.first().x, 0.001f)
        assertEquals(0.7f, simplified.last().x, 0.001f)
        assertEquals(0.5f, simplified.last().y, 0.001f)
        assertTrue("Expected pause >= 260ms preserved", simplified.any { it.dtMs >= 250 })
        val totalDt = simplified.drop(1).sumOf { it.dtMs }
        val rawDt = (raw.last().tMs - raw.first().tMs).toInt()
        assertEquals(rawDt, totalDt)
    }

    @Test
    fun `buildTimedStrokeStages keeps exact manual segments and coalesces dense recordings around pauses`() {
        val manualPts = listOf(0f to 0f, 100f to 0f, 100f to 200f, 300f to 200f)
        val manualDurs = listOf(150L, 600L, 250L)
        val manualStages = ClickFlowService.buildTimedStrokeStages(manualPts, manualDurs)
        assertEquals(3, manualStages.size)
        assertEquals(listOf(150L, 600L, 250L), manualStages.map { it.durationMs })

        // Dense recording with a 300ms pause in the middle
        val densePts = ArrayList<Pair<Float, Float>>()
        val denseDurs = ArrayList<Long>()
        densePts.add(0f to 0f)
        for (i in 1..20) {
            densePts.add((i * 10f) to 0f)
            denseDurs.add(20L)
        }
        densePts.add(200f to 0f)
        denseDurs.add(300L) // pause
        for (i in 1..20) {
            densePts.add(200f to (i * 10f))
            denseDurs.add(25L)
        }
        val stages = ClickFlowService.buildTimedStrokeStages(densePts, denseDurs, maxStages = 12)
        assertTrue("Expected <= 12 stages, got ${stages.size}", stages.size <= 12)
        assertTrue("Expected pause stage preserved", stages.any { it.durationMs == 300L })
        assertEquals(denseDurs.sum(), stages.sumOf { it.durationMs })
    }

    @Test
    fun `programming activity unifies drag palette and renders recorded path label`() {
        val store = FlowStore(context())
        val flow = Flow(
            name = "统一拖动UI",
            points = mutableListOf(Point("p1", "起", 0.2f, 0.2f), Point("p2", "终", 0.8f, 0.8f)),
            recordedPaths = mutableListOf(
                RecordedPath(
                    id = "path1",
                    name = "绕圈",
                    samples = mutableListOf(PathSample(0.2f, 0.2f, 0), PathSample(0.8f, 0.8f, 500))
                )
            ),
            program = mutableListOf(
                Card(type = "drag", recPathId = "path1", dur = 500)
            )
        )
        store.save(flow)

        val act = Robolectric.buildActivity(ProgrammingActivity::class.java).setup().get()
        val texts = collectTexts(act.window.decorView)
        assertTrue(texts.contains("拖动"))
        assertFalse("Separate 'path' palette item should be merged into 拖动", texts.contains("path"))
        assertTrue(texts.any { it.contains("录轨·绕圈") })
    }

    @Test
    fun `dynamicSnapshotAnalyzer chooses static mask or keyframes accurately`() {
        val w = 20
        val h = 10
        val total = w * h

        // 1. Fully static burst -> MODE_STATIC
        val base = IntArray(total) { i -> if ((i % w) < 10) Color.rgb(30, 80, 200) else Color.rgb(240, 240, 240) }
        val staticRes = DynamicSnapshotAnalyzer.analyzePixels(w, h, List(10) { base.copyOf() })
        assertEquals(DynamicSnapshotAnalyzer.MODE_STATIC, staticRes.dynMode)
        assertNull(staticRes.maskPixels)

        // 2. 75% static + 25% glowing shimmer stripe -> MODE_MASK
        val maskFrames = (0 until 12).map { fi ->
            IntArray(total) { i ->
                val x = i % w
                if (x >= 15) {
                    val v = if (fi % 2 == 0) 255 else 20
                    Color.rgb(v, v, 0)
                } else base[i]
            }
        }
        val maskRes = DynamicSnapshotAnalyzer.analyzePixels(w, h, maskFrames)
        assertEquals(DynamicSnapshotAnalyzer.MODE_MASK, maskRes.dynMode)
        assertNotNull(maskRes.maskPixels)
        assertTrue(maskRes.staticRatio in 0.70f..0.80f)
        // Left static pixel kept (alpha 255), right dynamic pixel ignored (alpha 0)
        assertEquals(255, Color.alpha(maskRes.maskPixels!![0]))
        assertEquals(0, Color.alpha(maskRes.maskPixels!![17]))

        // 3. Whole button cycles between distinct colors -> MODE_KEYFRAMES
        val colors = listOf(
            Color.rgb(230, 40, 40),
            Color.rgb(40, 210, 80),
            Color.rgb(40, 90, 235),
            Color.rgb(235, 200, 30)
        )
        val kfFrames = (0 until 16).map { fi ->
            val col = colors[fi % colors.size]
            IntArray(total) { col }
        }
        val kfRes = DynamicSnapshotAnalyzer.analyzePixels(w, h, kfFrames, maxKeyframes = 6)
        assertEquals(DynamicSnapshotAnalyzer.MODE_KEYFRAMES, kfRes.dynMode)
        assertTrue("Expected 3..4 distinct keyframes, got ${kfRes.keyframeIndices.size}", kfRes.keyframeIndices.size in 3..4)
    }

    @Test
    fun `snapshot json round trips dynamic mask and extra keyframe fields`() {
        val snap = Snapshot(
            id = "s1",
            name = "闪光按钮",
            file = "s1_main.png",
            maskFile = "s1_mask.png",
            extraFiles = mutableListOf("s1_alt1.png", "s1_alt2.png"),
            dynMode = DynamicSnapshotAnalyzer.MODE_KEYFRAMES,
            dynFrames = 28
        )
        val restored = Snapshot.fromJson(snap.toJson())
        assertEquals("s1_mask.png", restored.maskFile)
        assertEquals(listOf("s1_alt1.png", "s1_alt2.png"), restored.extraFiles)
        assertEquals(DynamicSnapshotAnalyzer.MODE_KEYFRAMES, restored.dynMode)
        assertEquals(28, restored.dynFrames)
    }

    @Test
    fun `templateFinder mask ignores dynamic region and findMulti matches alternate keyframe`() {
        val fw = 120
        val fh = 80
        val tw = 32
        val th = 24
        val tx = 44
        val ty = 28

        // Build textured button template (24x32) with dynamic top-right glow quadrant
        val tpl = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val mask = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val screen = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888)
        screen.eraseColor(Color.rgb(25, 25, 30))
        for (y in 0 until th) {
            for (x in 0 until tw) {
                val baseCol = if ((x / 4 + y / 4) % 2 == 0) Color.rgb(40, 120, 220) else Color.rgb(230, 235, 245)
                val isDyn = x >= 22 && y < 12
                tpl.setPixel(x, y, baseCol)
                mask.setPixel(x, y, if (isDyn) Color.TRANSPARENT else Color.WHITE)
                // On screen, dynamic corner flashes bright magenta
                screen.setPixel(tx + x, ty + y, if (isDyn) Color.rgb(255, 0, 255) else baseCol)
            }
        }
        val finder = TemplateFinder(screen)
        val roi = Rect(0, 0, fw, fh)
        val unmasked = finder.find(tpl, roi, emptyList(), threshold = 0.85f, mask = null)
        val masked = finder.find(tpl, roi, emptyList(), threshold = 0.85f, mask = mask)
        assertNotNull(masked)
        assertEquals(tx, masked!!.left)
        assertEquals(ty, masked.top)
        assertTrue("Masked match (${masked.conf}) should be near 1.0", masked.conf >= 0.98f)
        assertTrue("Masked match should beat unmasked (${unmasked?.conf})", masked.conf > (unmasked?.conf ?: 0f))

        // findMulti: primary wrong color, alternate matches screen exactly
        val wrongTpl = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(220, 50, 50)) }
        val altTpl = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        for (y in 0 until th) for (x in 0 until tw) altTpl.setPixel(x, y, screen.getPixel(tx + x, ty + y))
        val multiHit = finder.findMulti(wrongTpl, listOf(altTpl), mask = null, roi = roi, masks = emptyList(), threshold = 0.90f)
        assertNotNull(multiHit)
        assertEquals(tx, multiHit!!.left)
        assertEquals(ty, multiHit.top)
        assertTrue(multiHit.conf >= 0.98f)
    }

    @Test
    fun `cardRules promote upgrade join and removeTopArmPromoteNext work accurately`() {
        // promoteToStandalone
        assertEquals("if", CardRules.promoteToStandalone("elif"))
        assertEquals("if", CardRules.promoteToStandalone("else"))
        assertEquals("clickIf", CardRules.promoteToStandalone("elseClickIf"))
        assertEquals("tap", CardRules.promoteToStandalone("elseClick"))
        assertEquals("if", CardRules.promoteToStandalone("if"))
        assertEquals("delay", CardRules.promoteToStandalone("delay"))

        // upgradeToBranchTail
        assertEquals("elif", CardRules.upgradeToBranchTail("if"))
        assertEquals("elseClickIf", CardRules.upgradeToBranchTail("clickIf"))
        assertEquals("elseClick", CardRules.upgradeToBranchTail("tap"))
        assertEquals("elif", CardRules.upgradeToBranchTail("elif"))

        // canJoinPreviousBranch & joinWithPreviousBranch
        val pairIfIf = mutableListOf(Card(type = "if"), Card(type = "if"))
        assertTrue(CardRules.canJoinPreviousBranch(pairIfIf, 1))
        assertTrue(CardRules.joinWithPreviousBranch(pairIfIf, 1))
        assertEquals("elif", pairIfIf[1].type)
        assertFalse(pairIfIf[1].detached)

        val pairIfClickIf = mutableListOf(Card(type = "if"), Card(type = "elif"), Card(type = "clickIf"))
        assertTrue(CardRules.canJoinPreviousBranch(pairIfClickIf, 2))
        assertTrue(CardRules.joinWithPreviousBranch(pairIfClickIf, 2))
        assertEquals("elseClickIf", pairIfClickIf[2].type)
        assertFalse(pairIfClickIf[2].detached)

        val pairAfterElse = mutableListOf(Card(type = "if"), Card(type = "else"), Card(type = "if"))
        assertFalse(CardRules.canJoinPreviousBranch(pairAfterElse, 2))
        assertFalse(CardRules.joinWithPreviousBranch(pairAfterElse, 2))

        val pairAfterTap = mutableListOf(Card(type = "tap"), Card(type = "clickIf"))
        assertFalse(CardRules.canJoinPreviousBranch(pairAfterTap, 1))

        val pairAfterDetached = mutableListOf(Card(type = "elif", detached = true), Card(type = "if"))
        assertFalse(CardRules.canJoinPreviousBranch(pairAfterDetached, 1))

        // removeTopArmPromoteNext: [if, elif, else] -> [if, else]
        val ifElifElse = mutableListOf(Card(type = "if", snapId = "s1"), Card(type = "elif", snapId = "s2"), Card(type = "else"))
        assertTrue(CardRules.removeTopArmPromoteNext(ifElifElse, 0))
        assertEquals(listOf("if", "else"), ifElifElse.map { it.type })
        assertEquals("s2", ifElifElse[0].snapId)
        assertFalse(ifElifElse[0].detached)

        // removeTopArmPromoteNext: [clickIf, elseClickIf] -> [clickIf]
        val clickChain = mutableListOf(Card(type = "clickIf", snapId = "s1"), Card(type = "elseClickIf", snapId = "s2"))
        assertTrue(CardRules.removeTopArmPromoteNext(clickChain, 0))
        assertEquals(listOf("clickIf"), clickChain.map { it.type })
        assertEquals("s2", clickChain[0].snapId)

        // removeTopArmPromoteNext: [if, elseClick] -> [tap]
        val ifElseClick = mutableListOf(Card(type = "if"), Card(type = "elseClick", ptA = PointRefs.abs("p1")))
        assertTrue(CardRules.removeTopArmPromoteNext(ifElseClick, 0))
        assertEquals(listOf("tap"), ifElseClick.map { it.type })
    }

    @Test
    fun `programming activity shows join button on consecutive standalone if and detach on all arms`() {
        val store = FlowStore(context())
        val flow = Flow(
            name = "分支拼接拆出UI",
            points = mutableListOf(Point("p1", "点A", 0.3f, 0.3f)),
            snapshots = mutableListOf(
                Snapshot(id = "s1", name = "图1", file = "s1.png", rels = mutableListOf(RelPoint("r1", "瞄", 0f, 0f)))
            ),
            program = mutableListOf(
                Card(type = "if", snapId = "s1"),
                Card(type = "elif", snapId = "s1"),
                Card(type = "else"),
                Card(type = "clickIf", snapId = "s1", ptA = PointRefs.rel("s1", "r1")),
                Card(type = "if", snapId = "s1")
            )
        )
        store.save(flow)

        val act = Robolectric.buildActivity(ProgrammingActivity::class.java).setup().get()
        // Wait: after [if, elif, else], clickIf is NOT joinable; the final `if` directly below `clickIf` IS joinable.
        val joinBtns = countViewsByTag(act.window.decorView, "join_branch_btn")
        assertEquals("Expected join_branch_btn on `if` below `clickIf`", 1, joinBtns)

        // All 3 arms of [if, elif, else] should render detach_arm_btn (including top `if`).
        val detachBtns = countViewsByTag(act.window.decorView, "detach_arm_btn")
        assertEquals("Expected detach_arm_btn on all 3 merged arms", 3, detachBtns)
    }

    @Test
    fun `palette chip requires double tap and appends to outer script end instead of inside while`() {
        val store = FlowStore(context())
        val flow = Flow(
            name = "双击末尾追加",
            program = mutableListOf(Card(type = "while", maxRounds = 2))
        )
        store.save(flow)

        val act = Robolectric.buildActivity(ProgrammingActivity::class.java).setup().get()
        val tabOther = findViewByTag(act.window.decorView, "tab_other")
        assertNotNull("Expected 其他 tab", tabOther)
        tabOther!!.performClick()
        val delayChip = findViewByTag(act.window.decorView, "palette_chip_delay")
        assertNotNull(delayChip)

        fun tap(v: View) {
            val t = android.os.SystemClock.uptimeMillis()
            val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            val up = android.view.MotionEvent.obtain(t, t + 20, android.view.MotionEvent.ACTION_UP, 10f, 10f, 0)
            v.dispatchTouchEvent(down)
            v.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()
        }

        // First tap alone must NOT insert
        tap(delayChip!!)
        val afterOne = store.load()
        assertEquals(1, afterOne.program.size)
        assertEquals(0, afterOne.program[0].body.size)

        // Second quick tap appends to outer flow.program (NOT inside while.body)
        tap(delayChip)
        val afterTwo = store.load()
        assertEquals(2, afterTwo.program.size)
        assertEquals("while", afterTwo.program[0].type)
        assertEquals("delay", afterTwo.program[1].type)
        assertEquals(0, afterTwo.program[0].body.size)
    }

    @Test
    fun `collectFlowUsage filters unreferenced elements and includes nested func and ROI bindings`() {
        val fnFlow = Flow(
            name = "子流程",
            points = mutableListOf(
                Point("fp1", "子用点", 0.2f, 0.2f),
                Point("fp_unused", "子未用点", 0.9f, 0.9f)
            ),
            program = mutableListOf(Card(type = "tap", ptA = PointRefs.abs("fp1")))
        )
        val mainFlow = Flow(
            name = "总览过滤",
            points = mutableListOf(
                Point("p_tap", "用点", 0.25f, 0.25f),
                Point("p_roi", "框点", 0.30f, 0.40f),
                Point("p_unused", "闲置点", 0.88f, 0.12f),
                Point("p_dormant_b", "未开拖动B点", 0.77f, 0.77f)
            ),
            snapshots = mutableListOf(
                Snapshot(
                    id = "s_used",
                    name = "主快照",
                    roiBound = true,
                    roiA = PointRefs.abs("p_roi"),
                    roiB = PointRefs.abs("p_roi"),
                    rels = mutableListOf(
                        RelPoint("r_used", "主瞄", 10f, 0f),
                        RelPoint("r_unused", "闲瞄", 40f, 40f)
                    )
                ),
                Snapshot(id = "s_unused", name = "闲快照")
            ),
            recordedPaths = mutableListOf(
                RecordedPath(
                    id = "path_used",
                    name = "用轨",
                    samples = mutableListOf(PathSample(0.1f, 0.2f, 0), PathSample(0.4f, 0.2f, 120))
                ),
                RecordedPath(
                    id = "path_unused",
                    name = "闲轨",
                    samples = mutableListOf(PathSample(0.1f, 0.8f, 0), PathSample(0.4f, 0.8f, 120))
                )
            ),
            program = mutableListOf(
                Card(
                    type = "if",
                    snapId = "s_used",
                    body = mutableListOf(
                        Card(type = "tap", ptA = PointRefs.abs("p_tap")),
                        Card(type = "drag", recPathId = "path_used"),
                        // dragMode == false -> ptB must NOT be marked as used
                        Card(
                            type = "clickIf",
                            snapId = "s_used",
                            ptA = PointRefs.rel("s_used", "r_used"),
                            ptB = PointRefs.abs("p_dormant_b"),
                            dragMode = false
                        ),
                        Card(type = "func", funcId = "fn1")
                    )
                )
            )
        )

        val resolver: (String) -> Flow? = { fid ->
            if (fid == "fn1") fnFlow else null
        }
        val usage = CardRules.collectFlowUsage(mainFlow, resolver)

        assertEquals(setOf("s_used"), usage.snapIds)
        assertEquals(setOf("p_tap", "p_roi"), usage.absPointIds)
        assertEquals(setOf("s_used" to "r_used"), usage.relKeys)
        assertEquals(setOf("path_used"), usage.recPathIds)
        assertFalse("Unused point must be omitted", "p_unused" in usage.absPointIds)
        assertFalse("Dormant clickIf ptB when dragMode=false must be omitted", "p_dormant_b" in usage.absPointIds)
        assertEquals(1, usage.funcOverlays.size)
        assertEquals("fn1", usage.funcOverlays[0].funcId)
        assertEquals(setOf("fp1"), usage.funcOverlays[0].usage.absPointIds)
        assertFalse("Unused func point must be omitted", "fp_unused" in usage.funcOverlays[0].usage.absPointIds)
    }

    @Test
    fun `layoutPreviewView masks only in-flow overview items and editLayerView supports curve drag doubleTap and delete`() {
        val ctx = context()
        val svc = Robolectric.buildService(ClickFlowService::class.java).create().get()
        val (swi, shi) = svc.displaySize()
        val w = swi.toFloat()
        val h = shi.toFloat()

        val flow = Flow(
            name = "画布曲线测试",
            points = mutableListOf(
                Point("p_used", "用", 0.20f, 0.20f),
                Point("p_unused", "闲", 0.85f, 0.85f)
            ),
            recordedPaths = mutableListOf(
                RecordedPath(
                    id = "rp1",
                    name = "曲线1",
                    samples = mutableListOf(
                        PathSample(0.20f, 0.50f, 0),
                        PathSample(0.60f, 0.50f, 180)
                    )
                )
            ),
            program = mutableListOf(
                Card(type = "tap", ptA = PointRefs.abs("p_used")),
                Card(type = "drag", recPathId = "rp1")
            )
        )

        // LayoutPreviewView maskedRects includes used point (0.20, 0.20) & curve (y=0.50), excludes unused (0.85, 0.85)
        val preview = LayoutPreviewView(svc, flow)
        val masked = preview.maskedRects()
        assertTrue("Used point should appear in preview maskedRects", masked.any { it.contains((0.20f * w).toInt(), (0.20f * h).toInt()) })
        assertTrue("Used recorded curve should appear in preview maskedRects", masked.any { it.contains((0.40f * w).toInt(), (0.50f * h).toInt()) })
        assertFalse("Unused point must NOT appear in initial preview maskedRects", masked.any { it.contains((0.85f * w).toInt(), (0.85f * h).toInt()) })
        val bmp = Bitmap.createBitmap(swi.coerceAtLeast(100), shi.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
        preview.draw(Canvas(bmp))

        // EditLayerView interactions on recorded curve
        val store = FlowStore(ctx)
        val overlay = EditOverlay(svc, store)
        overlay.flow = flow
        val layer = overlay.createCanvas()
        layer.layout(0, 0, swi, shi)
        layer.draw(Canvas(bmp))

        // 1. Hit-test finds curve around midpoint (0.40, 0.50) and misses far away
        val hit = layer.hitRecordedPath(0.40f * w, 0.50f * h, w, h)
        assertNotNull(hit)
        assertEquals("rp1", hit!!.id)
        assertNull(layer.hitRecordedPath(0.40f * w, 0.10f * h, w, h))

        // 2. Drag curve from (0.40w, 0.50h) downward by 0.15h -> shifts both samples uniformly
        fun ev(action: Int, x: Float, y: Float, t: Long) =
            android.view.MotionEvent.obtain(t, t, action, x, y, 0)
        val t0 = android.os.SystemClock.uptimeMillis()
        val down = ev(android.view.MotionEvent.ACTION_DOWN, 0.40f * w, 0.50f * h, t0)
        val move = ev(android.view.MotionEvent.ACTION_MOVE, 0.40f * w, 0.65f * h, t0 + 30)
        val up = ev(android.view.MotionEvent.ACTION_UP, 0.40f * w, 0.65f * h, t0 + 60)
        layer.onTouchEvent(down)
        layer.onTouchEvent(move)
        layer.onTouchEvent(up)
        down.recycle(); move.recycle(); up.recycle()

        val shifted = flow.recordedPaths[0]
        assertEquals("rp1", layer.selectedPathId)
        assertEquals(0.65f, shifted.samples[0].y, 0.01f)
        assertEquals(0.65f, shifted.samples[1].y, 0.01f)

        // 3. Second tap (when already selected) or double-tap opens recorded path editor
        assertFalse(overlay.hasOpenInputDialog())
        val t1 = android.os.SystemClock.uptimeMillis() + 100
        val tapDown = ev(android.view.MotionEvent.ACTION_DOWN, 0.40f * w, shifted.samples[0].y * h, t1)
        val tapUp = ev(android.view.MotionEvent.ACTION_UP, 0.40f * w, shifted.samples[0].y * h, t1 + 20)
        layer.onTouchEvent(tapDown)
        layer.onTouchEvent(tapUp)
        tapDown.recycle(); tapUp.recycle()
        assertTrue("Second tap / double tap on curve should open editor dialog", overlay.hasOpenInputDialog())
        overlay.onSessionClosed()

        // 4. Delete mode removes curve and cleans card reference
        val layer2 = overlay.createCanvas()
        overlay.flow = flow
        overlay.deleteMode = true
        val t2 = android.os.SystemClock.uptimeMillis() + 300
        val delDown = ev(android.view.MotionEvent.ACTION_DOWN, 0.40f * w, shifted.samples[0].y * h, t2)
        val delUp = ev(android.view.MotionEvent.ACTION_UP, 0.40f * w, shifted.samples[0].y * h, t2 + 20)
        layer2.onTouchEvent(delDown)
        layer2.onTouchEvent(delUp)
        delDown.recycle(); delUp.recycle()

        assertTrue("Recorded path should be removed in deleteMode", flow.recordedPaths.isEmpty())
        assertEquals("", flow.program[1].recPathId)
    }

    @Test
    fun `cross script global snapshot library isolates scripts until explicitly imported and supports batch threshold and templates`() {
        val store = FlowStore(context())
        // 1. 脚本A创建一个带完整裁剪框、检索区和瞄准点的快照，并写入跨脚本全局库
        val bmp = Bitmap.createBitmap(40, 24, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.BLUE)
        val flowA = store.load()
        val snapFileA = store.snapshotFile(store.imgDir, "sa1")
        snapFileA.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val snapA = Snapshot(
            id = "sa1",
            name = "领奖按钮",
            file = snapFileA.name,
            threshold = 0.88f,
            rx = 0.1f, ry = 0.2f, rw = 0.5f, rh = 0.3f,
            tx = 0.2f, ty = 0.25f, tw = 0.3f, th = 0.15f,
            rels = mutableListOf(RelPoint("r1", "A", 12f, -4f))
        )
        flowA.snapshots.add(snapA)
        store.save(flowA)

        val gEntry = store.saveSnapshotToGlobal(snapA, store.imgDir)
        assertNotNull(gEntry)
        assertEquals(0.88f, gEntry!!.snap.threshold, 0.001f)
        assertEquals(0.2f, gEntry.snap.tx, 0.001f)
        assertEquals(1, gEntry.snap.rels.size)

        // 2. 新建脚本B与func，默认环境均不可见脚本A的快照，避免污染
        val infoB = store.createScript("脚本B")
        store.switchToScript(infoB.id)
        val flowB = store.load()
        assertTrue("New script must start with zero snapshots", flowB.snapshots.isEmpty())

        val fnInfo = store.createFunc("子流程X")!!
        val fnFlow = store.loadFunc(fnInfo.id)!!
        assertTrue("New func must start with zero snapshots", fnFlow.snapshots.isEmpty())

        // 3. 批量修改全局快照阈值
        val updatedCount = store.batchUpdateGlobalThresholds(setOf(gEntry.id), 0.92f)
        assertEquals(1, updatedCount)
        assertEquals(0.92f, store.listGlobalSnapshots().first { it.id == gEntry.id }.snap.threshold, 0.001f)

        // 4. 显式导入到脚本B，完整复制裁剪框、检索区、瞄准点与图片文件
        val imported = store.importGlobalSnapshotIntoFlow(gEntry.id, flowB, store.imgDir)
        assertNotNull(imported)
        assertEquals(1, flowB.snapshots.size)
        assertEquals("领奖按钮", imported!!.name)
        assertEquals(0.92f, imported.threshold, 0.001f)
        assertEquals(0.2f, imported.tx, 0.001f)
        assertEquals(0.1f, imported.rx, 0.001f)
        assertEquals("A", imported.rels[0].name)
        assertTrue(java.io.File(store.imgDir, imported.file).exists())

        // 5. 快照模板保存与加载
        val tpl = store.createTemplateFromSnapshot("标准横幅模板", imported)
        assertNotNull(tpl)
        val tpls = store.listSnapshotTemplates()
        assertTrue(tpls.any { it.id == tpl!!.id && it.name == "标准横幅模板" && it.rels.size == 1 })
    }

    @Test
    fun `point refs display relative points as snapshotDotPoint`() {
        val flow = Flow(
            snapshots = mutableListOf(
                Snapshot(id = "s1", name = "登录框", rels = mutableListOf(RelPoint("r1", "确认", 5f, 5f)))
            ),
            points = mutableListOf(Point("p1", "返回", 0.1f, 0.1f))
        )
        assertEquals("登录框.确认", PointRefs.displayName(flow, PointRefs.rel("s1", "r1")))
        assertEquals("返回", PointRefs.displayName(flow, PointRefs.abs("p1")))
    }

    @Test
    fun `exprEval validates and evaluates variables runCounts and arithmetic`() {
        val known = setOf("金币", "次数A")
        assertTrue(ExprEval.validate("(金币 + 次数A.次数) * 2 - 1", known).ok)
        assertTrue(ExprEval.validate("runs(次数A) % 3 + 1", known).ok)
        assertFalse(ExprEval.validate("未知变量 + 1", known).ok)
        assertFalse(ExprEval.validate("(金币 + )", known).ok)
        assertFalse(ExprEval.validate("金币 + ", known).ok)

        val vals = mapOf("金币" to 10.0, "次数A" to 3.0)
        val runs = mapOf("次数A" to 4)
        val r = ExprEval.eval("(金币 + 次数A.次数) * 2 - 1", vals, runs)
        assertTrue(r.isSuccess)
        assertEquals(27.0, r.getOrThrow(), 1e-6)

        val divZero = ExprEval.eval("金币 / 0", vals, runs)
        assertTrue(divZero.isFailure)
    }

    @Test
    fun `eventDef AND OR NOT logic and cardRules branch goto and usage work properly`() {
        val s1 = Snapshot(id = "s1", name = "弹窗", rels = mutableListOf(RelPoint("r1", "关闭", 0f, 0f)))
        val s2 = Snapshot(id = "s2", name = "红点", rels = mutableListOf(RelPoint("r2", "点我", 0f, 0f)))
        val evAnd = EventDef(
            id = "e1",
            name = "弹窗且无红点",
            logic = "AND",
            negate = false,
            items = mutableListOf(
                EventItem(kind = "snap", negate = false, snapId = "s1"),
                EventItem(kind = "snap", negate = true, snapId = "s2"),
                EventItem(kind = "var", negate = false, varCond = VarCond("步数", "runs", ">=", 2.0))
            )
        )
        assertEquals(setOf("s1"), evAnd.guaranteedPositiveSnapIds())
        assertEquals(setOf("s1", "s2"), evAnd.referencedSnapIds())

        val hitTrue = ScriptLogic.evalEvent(evAnd, emptyMap(), mapOf("步数" to 2)) { sid, _ -> sid == "s1" }
        assertTrue(hitTrue)
        val hitFalse = ScriptLogic.evalEvent(evAnd, emptyMap(), mapOf("步数" to 2)) { sid, _ -> sid == "s1" || sid == "s2" }
        assertFalse(hitFalse)

        val evNot = evAnd.copy(negate = true)
        assertEquals(emptySet<String>(), evNot.guaranteedPositiveSnapIds())
        assertFalse(ScriptLogic.evalEvent(evNot, emptyMap(), mapOf("步数" to 2)) { sid, _ -> sid == "s1" })

        // goto 分支链 & 作用域校验 & collectFlowUsage
        val cIfGoto = Card(type = "ifGoto", condKind = "event", eventId = "e1", jumpLabel = "L1")
        val cElifGoto = Card(type = "elifGoto", snapId = "s1", jumpLabel = "L2")
        val cElseGoto = Card(type = "elseGoto", jumpLabel = "L3")
        val cWhileClick = Card(type = "whileClick", snapId = "s1", ptA = PointRefs.rel("s1", "r1"))
        val cDelayUntil = Card(type = "delayUntil", snapId = "s2", postClick = true, ptA = PointRefs.rel("s2", "r2"))
        val flow = Flow(
            snapshots = mutableListOf(s1, s2),
            variables = mutableListOf(VarDef("v1", "步数", 0.0)),
            events = mutableListOf(evAnd),
            program = mutableListOf(
                cIfGoto, cElifGoto, cElseGoto,
                cWhileClick, cDelayUntil,
                Card(type = "cursor", jumpLabel = "L1")
            )
        )
        assertEquals(3, CardRules.chainEnd(flow.program, 0))
        assertTrue(CardRules.outOfScopeRelSnapIds(flow, cWhileClick).isEmpty())
        assertTrue(CardRules.outOfScopeRelSnapIds(flow, cDelayUntil).isEmpty())
        val usage = CardRules.collectFlowUsage(flow)
        assertTrue("s1" in usage.snapIds && "s2" in usage.snapIds)
        assertTrue(("s1" to "r1") in usage.relKeys)
        assertTrue(("s2" to "r2") in usage.relKeys)
    }

    @Test
    fun `flowRunner executes variables expressions runCounts event conditions and goto cursor`() {
        val svc = Robolectric.buildService(ClickFlowService::class.java).create().get()
        val ev = EventDef(
            id = "e_done",
            name = "达到3次",
            logic = "AND",
            items = mutableListOf(
                EventItem(kind = "var", varCond = VarCond("计数", "runs", ">=", 3.0))
            )
        )
        val flow = Flow(
            name = "变量与跳转测试",
            variables = mutableListOf(
                VarDef("v1", "计数", 0.0),
                VarDef("v2", "结果", 0.0)
            ),
            events = mutableListOf(ev),
            program = mutableListOf(
                Card(type = "varSet", varName = "计数", varValue = 1.0),
                Card(type = "cursor", jumpLabel = "LOOP"),
                Card(type = "varStep", varName = "计数", varDelta = 2.0),
                Card(
                    type = "ifGoto",
                    condKind = "event",
                    eventId = "e_done",
                    jumpLabel = "DONE"
                ),
                Card(type = "goto", jumpLabel = "LOOP"),
                Card(type = "cursor", jumpLabel = "DONE"),
                Card(type = "varExpr", varName = "结果", expr = "计数 * 10 + 计数.次数")
            )
        )
        val runner = FlowRunner(svc, flow, FlowStore(context()), object : FlowRunner.Listener {
            override fun onLog(line: String) {}
            override fun onRunning(running: Boolean) {}
            override fun onActive(compId: String?) {}
        })
        val (varValues, varRuns) = kotlinx.coroutines.runBlocking {
            runner.runSyncForTest()
        }
        // varSet(+1 run=1, val=1), iter1 varStep(run=2, val=3) -> loop back, iter2 varStep(run=3, val=5) -> event(runs>=3) true -> DONE
        // 结果 = 5 * 10 + 3 = 53
        assertEquals(5.0, varValues["计数"] ?: -1.0, 1e-6)
        assertEquals(3, varRuns["计数"] ?: -1)
        assertEquals(53.0, varValues["结果"] ?: -1.0, 1e-6)
    }

    @Test
    fun `programmingActivity renders 5 tabs flat func chips and new block types`() {
        val store = FlowStore(context())
        val fn = store.createFunc("平铺子流程")!!
        val flow = Flow(
            name = "新版积木",
            snapshots = mutableListOf(
                Snapshot(id = "s1", name = "按钮", rels = mutableListOf(RelPoint("r1", "A", 0f, 0f)))
            ),
            variables = mutableListOf(VarDef("v1", "次数", 0.0)),
            events = mutableListOf(
                EventDef(id = "e1", name = "组合事件", items = mutableListOf(EventItem(kind = "snap", snapId = "s1")))
            ),
            program = mutableListOf(
                Card(type = "whileClick", snapId = "s1", ptA = PointRefs.rel("s1", "r1")),
                Card(type = "delayUntil", snapId = "s1", postClick = true, ptA = PointRefs.rel("s1", "r1")),
                Card(type = "varSet", varName = "次数", varValue = 1.0),
                Card(type = "varStep", varName = "次数", varDelta = 1.0),
                Card(type = "varExpr", varName = "次数", expr = "次数 + 次数.次数"),
                Card(type = "cursor", jumpLabel = "起点"),
                Card(type = "ifGoto", condKind = "event", eventId = "e1", jumpLabel = "起点"),
                Card(type = "elseGoto", jumpLabel = "起点")
            )
        )
        store.save(flow)

        val act = Robolectric.buildActivity(ProgrammingActivity::class.java).setup().get()
        assertNotNull(findViewByTag(act.window.decorView, "tab_ops"))
        assertNotNull(findViewByTag(act.window.decorView, "tab_branch"))
        assertNotNull(findViewByTag(act.window.decorView, "tab_loop"))
        assertNotNull(findViewByTag(act.window.decorView, "tab_func"))
        assertNotNull(findViewByTag(act.window.decorView, "tab_other"))

        val allTexts = collectTexts(act.window.decorView)
        assertTrue("Expected snapshot.point formatting 按钮.A", allTexts.any { it.contains("按钮.A") })
        assertTrue("Expected cursor label 起点", allTexts.any { it.contains("起点") })
        assertTrue("Expected event name 组合事件", allTexts.any { it.contains("组合事件") })

        // 切到 func 页签，检查直接平铺了具体的 func 积木而不是只显示通用 func
        findViewByTag(act.window.decorView, "tab_func")!!.performClick()
        val flatFuncChip = findViewByTag(act.window.decorView, "palette_chip_func_${fn.id}")
        assertNotNull("Expected flat func chip for ${fn.name}", flatFuncChip)
    }

    @Test
    fun `runOptions overrides rounds and stop condition without mutating block configs`() {
        val svc = Robolectric.setupService(ClickFlowService::class.java)
        val loopCard = Card(
            type = "while",
            maxRounds = 0, // 无限循环 while 1
            body = mutableListOf(Card(type = "varStep", varName = "轮数", varDelta = 1.0))
        )
        val flowLoop = Flow(
            name = "无限循环测试",
            variables = mutableListOf(VarDef("v1", "轮数", 0.0)),
            program = mutableListOf(loopCard)
        )
        val runnerRounds = FlowRunner(
            svc, flowLoop, FlowStore(context()),
            object : FlowRunner.Listener {
                override fun onLog(line: String) {}
                override fun onRunning(running: Boolean) {}
                override fun onActive(compId: String?) {}
            },
            runOptions = RunOptions(maxRounds = 4)
        )
        val (vals1, _) = kotlinx.coroutines.runBlocking { runnerRounds.runSyncForTest() }
        assertEquals(4.0, vals1["轮数"] ?: -1.0, 1e-6)
        assertEquals(0, loopCard.maxRounds) // 积木内部配置不被改动

        val runnerStopCond = FlowRunner(
            svc, flowLoop, FlowStore(context()),
            object : FlowRunner.Listener {
                override fun onLog(line: String) {}
                override fun onRunning(running: Boolean) {}
                override fun onActive(compId: String?) {}
            },
            runOptions = RunOptions(
                stopCondKind = "var",
                stopVarName = "轮数",
                stopCmpOp = ">=",
                stopCmpValue = 3.0
            )
        )
        val (vals2, _) = kotlinx.coroutines.runBlocking { runnerStopCond.runSyncForTest() }
        assertEquals(3.0, vals2["轮数"] ?: -1.0, 1e-6)

        // 无外层 while 的顺序流：设置 maxRounds = 5 也会循环执行 5 轮
        val flatFlow = Flow(
            name = "顺序流多轮",
            variables = mutableListOf(VarDef("v1", "累加", 0.0)),
            program = mutableListOf(Card(type = "varStep", varName = "累加", varDelta = 2.0))
        )
        val runnerFlat = FlowRunner(
            svc, flatFlow, FlowStore(context()),
            object : FlowRunner.Listener {
                override fun onLog(line: String) {}
                override fun onRunning(running: Boolean) {}
                override fun onActive(compId: String?) {}
            },
            runOptions = RunOptions(maxRounds = 5)
        )
        val (vals3, _) = kotlinx.coroutines.runBlocking { runnerFlat.runSyncForTest() }
        assertEquals(10.0, vals3["累加"] ?: -1.0, 1e-6)
    }

    @Test
    fun `mainActivity launches and playPauseView renders both states`() {
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull(act.findViewById<View>(R.id.tvStatus))

        val btn = BarUi.playPause(context(), 34)
        btn.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
        )
        assertTrue(btn.measuredWidth > 0 && btn.measuredHeight > 0)
        btn.setRunning(true)
        btn.setRunning(false)
    }

    @Test
    fun `nested goto skips pre-cursor cards and expr rename respects word boundaries`() {
        // 1. 嵌套游标跳转：跳入 while 内层 cursor 时不应执行游标前面的卡片
        val svc = Robolectric.setupService(ClickFlowService::class.java)
        val flow = Flow(
            name = "嵌套游标跳转",
            variables = mutableListOf(VarDef("v1", "标记", 0.0)),
            program = mutableListOf(
                Card(type = "varSet", varName = "标记", varValue = 0.0),
                Card(type = "goto", jumpLabel = "内层点"),
                Card(type = "varStep", varName = "标记", varDelta = 100.0), // 应被跳过
                Card(
                    type = "while",
                    maxRounds = 1,
                    body = mutableListOf(
                        Card(type = "varStep", varName = "标记", varDelta = 50.0), // 游标之前：应被跳过
                        Card(type = "cursor", jumpLabel = "内层点"),
                        Card(type = "varStep", varName = "标记", varDelta = 7.0)   // 游标之后：应执行
                    )
                )
            )
        )
        val runner = FlowRunner(svc, flow, FlowStore(context()), object : FlowRunner.Listener {
            override fun onLog(line: String) {}
            override fun onRunning(running: Boolean) {}
            override fun onActive(compId: String?) {}
        })
        val (vals, _) = kotlinx.coroutines.runBlocking { runner.runSyncForTest() }
        assertEquals(7.0, vals["标记"] ?: -1.0, 1e-6)

        // 2. 变量重命名整词替换不误伤前缀相同变量
        val updated = ExprEval.replaceVarName("计数 + 计数2 * 计数.次数 + runs(计数)", "计数", "新值")
        assertEquals("新值 + 计数2 * 新值.次数 + runs(新值)", updated)

        // 3. 全局快照源文件缺失时不破坏已有条目、导入返回 null
        val store = FlowStore(context())
        val goodSnap = Snapshot(id = "s1", name = "好图", file = "good.png")
        store.imgDir.mkdirs()
        java.io.File(store.imgDir, "good.png").writeBytes(byteArrayOf(1, 2, 3, 4))
        val saved = store.saveSnapshotToGlobal(goodSnap, store.imgDir)
        val brokenUpdate = Snapshot(id = "s1", name = "坏图", file = "missing.png", globalId = saved.id)
        val after = store.saveSnapshotToGlobal(brokenUpdate, store.imgDir, preferredGlobalId = saved.id)
        assertEquals(saved.snap.file, after.snap.file)
        assertTrue(java.io.File(context().filesDir, "snapshots_global/img/${after.snap.file}").exists())

        java.io.File(context().filesDir, "snapshots_global/img/${after.snap.file}").delete()
        val importedNull = store.importGlobalSnapshotIntoFlow(saved.id, Flow(), store.imgDir)
        assertNull(importedNull)
    }

    private fun countViewsByTag(root: View, tag: String): Int {
        var count = 0
        val stack = ArrayDeque<View>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            if (v.tag == tag) count++
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
            }
        }
        return count
    }

    private inline fun <reified T : View> countViewsOfType(root: View): Int {
        var count = 0
        val stack = ArrayDeque<View>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            if (v is T) count++
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
            }
        }
        return count
    }

    private fun findViewByTag(v: View, tag: String): View? {
        if (v.tag == tag) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findViewByTag(v.getChildAt(i), tag)
                if (found != null) return found
            }
        }
        return null
    }

    private fun collectTexts(v: View): List<String> {
        val out = ArrayList<String>()
        if (v is TextView) out.add(v.text.toString())
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) out.addAll(collectTexts(v.getChildAt(i)))
        }
        return out
    }
}





