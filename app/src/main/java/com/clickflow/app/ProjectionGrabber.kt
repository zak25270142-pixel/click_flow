package com.clickflow.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * 兼容 Android 8/9/10 的截图通道：MediaProjection + ImageReader。
 * 无障碍 takeScreenshot 是 Android 11+ 才有的 API，A5（Android 8.1）上必须走这条。
 *
 * 授权流程：MainActivity 用 MediaProjectionManager.createScreenCaptureIntent() 拿到
 * resultCode/data，再调用 ClickFlowService.setProjection() -> start()。
 */
class ProjectionGrabber(private val ctx: Context) {

    private val lock = Any()
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vdisplay: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var width = 0
    private var height = 0

    @Volatile
    var error: String? = null
        private set

    val isReady: Boolean get() = synchronized(lock) { projection != null && reader != null }

    fun start(resultCode: Int, data: Intent?): Boolean {
        synchronized(lock) {
            stopLocked()
            error = null
            if (resultCode != Activity.RESULT_OK || data == null) {
                error = "授权被取消"
                return false
            }
            try {
                val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val mp = mpm.getMediaProjection(resultCode, data)
                if (mp == null) {
                    error = "getMediaProjection 返回 null（系统拒绝）"
                    return false
                }
                // Android 14+ 要求先注册回调再创建 VirtualDisplay
                mp.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        synchronized(lock) {
                            if (projection === mp) stopLocked()
                        }
                    }
                }, Handler(Looper.getMainLooper()))

                val dm = DisplayMetrics()
                val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                width = dm.widthPixels
                height = dm.heightPixels
                if (width <= 0 || height <= 0) {
                    error = "取屏幕尺寸失败"
                    return false
                }
                val ht = HandlerThread("cf-capture").also { it.start() }
                val h = Handler(ht.looper)
                val ir = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                val vd = mp.createVirtualDisplay(
                    "clickflow", width, height, dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    ir.surface, null, h
                )
                if (vd == null) {
                    ir.close()
                    ht.quitSafely()
                    try { mp.stop() } catch (_: Throwable) {}
                    error = "createVirtualDisplay 返回 null"
                    return false
                }
                projection = mp
                reader = ir
                vdisplay = vd
                thread = ht
                return true
            } catch (t: Throwable) {
                error = "启动失败: ${t.message}"
                stopLocked()
                return false
            }
        }
    }

    /**
     * 取最新一帧并转成软件 Bitmap（ARGB_8888，宽度/高度等于真实屏幕）。
     * 会阻塞等待最多 waitMs 毫秒（调用方应在后台线程调用）。失败返回 null。
     */
    fun grab(waitMs: Long = 350): Bitmap? {
        val r = synchronized(lock) { reader } ?: return null
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            var img: Image? = null
            try {
                img = r.acquireLatestImage()
            } catch (_: Throwable) {
                img = null
            }
            if (img != null) {
                try {
                    return toBitmap(img)
                } catch (t: Throwable) {
                    error = "取帧转换失败: ${t.message}"
                    return null
                } finally {
                    img.close()
                }
            }
            if (System.currentTimeMillis() >= deadline) return null
            try {
                Thread.sleep(15)
            } catch (_: InterruptedException) {
                return null
            }
        }
    }

    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    private fun stopLocked() {
        try { vdisplay?.release() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        val mp = projection
        projection = null
        vdisplay = null
        reader = null
        try { mp?.stop() } catch (_: Throwable) {}
        try { thread?.quitSafely() } catch (_: Throwable) {}
        thread = null
    }

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val pixelStride = plane.pixelStride          // 通常为 4
        val rowStride = plane.rowStride              // 通常 >= width * pixelStride，带对齐填充
        val rowPadding = rowStride - pixelStride * width
        val bufW = width + rowPadding / pixelStride
        val full = Bitmap.createBitmap(bufW, height, Bitmap.Config.ARGB_8888)
        val buf = plane.buffer
        buf.rewind()
        full.copyPixelsFromBuffer(buf)
        if (bufW == width) return full
        val cropped = Bitmap.createBitmap(full, 0, 0, width, height)
        full.recycle()
        return cropped
    }

    data class BurstResult(
        val frames: List<Bitmap>,
        val screenWidth: Int,
        val screenHeight: Int,
        val cropRect: android.graphics.Rect
    )

    /**
     * 实时流式连拍：给 ImageReader 挂载帧回调，在 durationMs 内按帧率持续采集并仅裁剪采样框区域，
     * 避免为每帧分配整屏位图（30 张小图内存占用极低）。调用方应在后台线程执行。
     */
    fun grabBurst(
        rectNorm: android.graphics.RectF,
        durationMs: Long = 1000L,
        maxFrames: Int = 30,
        minIntervalMs: Long = 28L,
        onProgress: ((Int) -> Unit)? = null
    ): BurstResult? {
        val (r, ht, sw, sh) = synchronized(lock) {
            val ir = reader ?: return null
            val t = thread ?: return null
            Tuple4(ir, t, width, height)
        }
        if (sw <= 0 || sh <= 0) return null
        val left = Math.round(rectNorm.left * sw).coerceIn(0, sw - 1)
        val top = Math.round(rectNorm.top * sh).coerceIn(0, sh - 1)
        val right = Math.round(rectNorm.right * sw).coerceIn(left + 1, sw)
        val bottom = Math.round(rectNorm.bottom * sh).coerceIn(top + 1, sh)
        val cropRect = android.graphics.Rect(left, top, right, bottom)
        val frames = ArrayList<Bitmap>(maxFrames.coerceAtLeast(1))
        val frameLock = Any()
        val done = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val cap = maxFrames.coerceIn(1, 60)
        var lastAt = 0L
        val listenerHandler = Handler(ht.looper)

        fun collectOne() {
            var img: Image? = null
            try {
                img = r.acquireLatestImage()
            } catch (_: Throwable) {
                img = null
            }
            if (img == null) return
            try {
                val now = android.os.SystemClock.uptimeMillis()
                val shouldTake = synchronized(frameLock) {
                    !finished.get() && frames.size < cap && (frames.isEmpty() || now - lastAt >= minIntervalMs)
                }
                if (!shouldTake) return
                val bmp = toBitmapCropped(img, cropRect)
                val count = synchronized(frameLock) {
                    if (finished.get() || frames.size >= cap) {
                        bmp.recycle()
                        frames.size
                    } else {
                        frames.add(bmp)
                        lastAt = now
                        frames.size
                    }
                }
                onProgress?.invoke(count)
                if (count >= cap && finished.compareAndSet(false, true)) {
                    done.countDown()
                }
            } catch (t: Throwable) {
                error = "连拍取帧失败: ${t.message}"
            } finally {
                try { img.close() } catch (_: Throwable) {}
            }
        }

        try {
            r.setOnImageAvailableListener({ collectOne() }, listenerHandler)
            // 立即尝试抓取当前已有帧，避免静止页面等待超时
            listenerHandler.post { collectOne() }
            done.await(durationMs.coerceIn(200L, 5000L), java.util.concurrent.TimeUnit.MILLISECONDS)
            finished.set(true)
        } catch (_: InterruptedException) {
            finished.set(true)
        } finally {
            try { r.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
        }

        val out = synchronized(frameLock) { frames.toList() }
        if (out.isEmpty()) {
            // 若屏幕完全静止导致回调没触发，补抓一帧兜底
            val single = grab(waitMs = 350L) ?: return null
            val cropped = try {
                Bitmap.createBitmap(single, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
            } finally {
                try { single.recycle() } catch (_: Throwable) {}
            }
            return BurstResult(listOf(cropped), sw, sh, cropRect)
        }
        return BurstResult(out, sw, sh, cropRect)
    }

    private data class Tuple4<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun toBitmapCropped(img: Image, rect: android.graphics.Rect): Bitmap {
        val plane = img.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val buf = plane.buffer
        val cw = rect.width()
        val ch = rect.height()
        val rowBytesLen = cw * 4
        val outArr = ByteArray(rowBytesLen * ch)
        val tmpRow = ByteArray(rowBytesLen)
        val baseRowOffset = rect.left * pixelStride
        for (y in 0 until ch) {
            val srcPos = (rect.top + y) * rowStride + baseRowOffset
            val dstPos = y * rowBytesLen
            buf.position(srcPos)
            if (pixelStride == 4) {
                buf.get(outArr, dstPos, rowBytesLen)
            } else {
                for (x in 0 until cw) {
                    buf.position(srcPos + x * pixelStride)
                    buf.get(tmpRow, x * 4, 4)
                }
                System.arraycopy(tmpRow, 0, outArr, dstPos, rowBytesLen)
            }
        }
        val bmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(outArr))
        return bmp
    }
}
