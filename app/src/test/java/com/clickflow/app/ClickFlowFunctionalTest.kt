package com.clickflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.widget.Button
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
        val pathCard = restored.program[0].body[0]
        assertEquals("path", pathCard.type)
        assertEquals(listOf(PointRefs.abs("p1"), PointRefs.abs("p2"), PointRefs.abs("p3")), pathCard.ptPath)
        assertEquals(300, pathCard.dur) // dur < 1 fixed to 300 for path

        val funcCard = restored.program[0].body[1]
        assertEquals("func", funcCard.type)
        assertEquals("fn_abc123", funcCard.funcId)

        // Delete p2 and verify ptPath filters out deleted point while keeping valid ones
        restored.points.removeAll { it.id == "p2" }
        Flow.sanitizeReferences(restored)
        assertEquals(listOf(PointRefs.abs("p1"), PointRefs.abs("p3")), restored.program[0].body[0].ptPath)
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
}



