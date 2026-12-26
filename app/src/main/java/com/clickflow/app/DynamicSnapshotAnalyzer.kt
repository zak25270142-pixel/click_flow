package com.clickflow.app

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 多帧动态快照分析器（解决扫光、呼吸发光、旋转图标、序列帧动画无法单帧匹配的问题）。
 *
 * 自动策略：
 *  1. 稳定像素占比 ≥ 96%：纯静止，输出单张均值模板（dynMode = ""）；
 *  2. 稳定像素占比 ≥ 45%（且至少 64 像素或半数像素）：输出「均值模板 + 稳定像素掩码」（dynMode = "mask"），
 *     匹配时只比对静止主体，忽略扫光/闪烁/波纹，速度与单帧基本相同；
 *  3. 稳定像素占比 < 45%（整体在旋转、弹跳、变色或切换）：按帧间差异聚类挑出 2~6 张最具代表性的关键帧
 *     （dynMode = "keyframes"），运行时共用一次屏幕金字塔，任一帧达标即早停返回。
 */
object DynamicSnapshotAnalyzer {

    const val MODE_STATIC = ""
    const val MODE_MASK = "mask"
    const val MODE_KEYFRAMES = "keyframes"

    data class PixelAnalysis(
        val dynMode: String,
        val staticRatio: Float,
        val meanPixels: IntArray?,
        val maskPixels: IntArray?,
        val keyframeIndices: List<Int>,
        val totalFrames: Int
    )

    data class AnalysisResult(
        val dynMode: String,
        val staticRatio: Float,
        val totalFrames: Int,
        val template: Bitmap,
        val mask: Bitmap?,
        val extras: List<Bitmap>
    )

    /** 纯像素分析（无 Android 位图依赖，便于 JVM 单测）。 */
    fun analyzePixels(
        width: Int,
        height: Int,
        frames: List<IntArray>,
        madThreshold: Float = 14f,
        staticRatioThreshold: Float = 0.45f,
        fullyStaticRatio: Float = 0.96f,
        maxKeyframes: Int = 6,
        keyframeDiffThreshold: Float = 18f
    ): PixelAnalysis {
        val total = width * height
        if (total <= 0 || frames.isEmpty()) {
            return PixelAnalysis(MODE_STATIC, 1f, null, null, emptyList(), frames.size)
        }
        val n = frames.size
        if (n == 1) {
            return PixelAnalysis(MODE_STATIC, 1f, frames[0].copyOf(), null, listOf(0), 1)
        }

        // 1. 逐像素计算跨帧均值 RGB
        val sumR = IntArray(total)
        val sumG = IntArray(total)
        val sumB = IntArray(total)
        for (pix in frames) {
            for (i in 0 until total) {
                val c = pix[i]
                sumR[i] += (c shr 16) and 0xFF
                sumG[i] += (c shr 8) and 0xFF
                sumB[i] += c and 0xFF
            }
        }
        val meanR = IntArray(total) { (sumR[it] + n / 2) / n }
        val meanG = IntArray(total) { (sumG[it] + n / 2) / n }
        val meanB = IntArray(total) { (sumB[it] + n / 2) / n }
        val meanPixels = IntArray(total) { i ->
            (0xFF shl 24) or (meanR[i] shl 16) or (meanG[i] shl 8) or meanB[i]
        }

        // 2. 逐像素计算时间维度平均绝对偏差 (MAD)，对偶发单帧噪点稳健
        val madSum = FloatArray(total)
        for (pix in frames) {
            for (i in 0 until total) {
                val c = pix[i]
                val dr = abs(((c shr 16) and 0xFF) - meanR[i])
                val dg = abs(((c shr 8) and 0xFF) - meanG[i])
                val db = abs((c and 0xFF) - meanB[i])
                madSum[i] += (dr + dg + db) / 3f
            }
        }
        val maskPixels = IntArray(total)
        var staticCount = 0
        for (i in 0 until total) {
            val mad = madSum[i] / n
            if (mad <= madThreshold) {
                maskPixels[i] = Color.WHITE
                staticCount++
            } else {
                maskPixels[i] = Color.TRANSPARENT
            }
        }
        val staticRatio = staticCount.toFloat() / total.toFloat()
        val minStaticPixels = min(64, max(4, total / 2))

        // 完全静止：直接返回均值模板，无需掩码
        if (staticRatio >= fullyStaticRatio) {
            return PixelAnalysis(MODE_STATIC, staticRatio, meanPixels, null, listOf(0), n)
        }
        // 主体静止 + 局部动态特效：输出均值模板 + 稳定掩码
        if (staticRatio >= staticRatioThreshold && staticCount >= minStaticPixels) {
            return PixelAnalysis(MODE_MASK, staticRatio, meanPixels, maskPixels, listOf(0), n)
        }

        // 3. 整体都在变化：最远点多样性采样选取代表关键帧（上限 maxKeyframes）
        val cap = maxKeyframes.coerceIn(2, n)
        val stride = max(1, total / 1024) // 快速抽样估算帧间距离
        fun frameDiff(a: IntArray, b: IntArray): Float {
            var sum = 0L
            var cnt = 0
            var i = 0
            while (i < total) {
                val ca = a[i]
                val cb = b[i]
                sum += max(
                    abs(((ca shr 16) and 0xFF) - ((cb shr 16) and 0xFF)),
                    max(
                        abs(((ca shr 8) and 0xFF) - ((cb shr 8) and 0xFF)),
                        abs((ca and 0xFF) - (cb and 0xFF))
                    )
                )
                cnt++
                i += stride
            }
            return if (cnt == 0) 0f else sum.toFloat() / cnt
        }

        val selected = ArrayList<Int>(cap)
        selected.add(0)
        val minDist = FloatArray(n) { idx ->
            if (idx == 0) 0f else frameDiff(frames[0], frames[idx])
        }
        while (selected.size < cap) {
            var bestIdx = -1
            var bestD = -1f
            for (i in 0 until n) {
                if (i in selected) continue
                if (minDist[i] > bestD) {
                    bestD = minDist[i]
                    bestIdx = i
                }
            }
            if (bestIdx < 0 || (selected.size >= 2 && bestD < keyframeDiffThreshold)) break
            if (bestD < keyframeDiffThreshold * 0.5f) break
            selected.add(bestIdx)
            val chosen = frames[bestIdx]
            for (i in 0 until n) {
                if (i in selected) continue
                val d = frameDiff(chosen, frames[i])
                if (d < minDist[i]) minDist[i] = d
            }
        }
        if (selected.size < 2) {
            // 变化极弱，退回均值静止模板
            return PixelAnalysis(MODE_STATIC, staticRatio, meanPixels, null, listOf(0), n)
        }
        selected.sort()
        return PixelAnalysis(MODE_KEYFRAMES, staticRatio, null, null, selected, n)
    }

    /** 对 Bitmap 连拍帧列执行动态分析并产出待保存的模板/掩码/附加关键帧。 */
    fun analyze(frames: List<Bitmap>, maxKeyframes: Int = 6): AnalysisResult? {
        if (frames.isEmpty()) return null
        val w = frames[0].width
        val h = frames[0].height
        if (w <= 0 || h <= 0) return null
        val aligned = frames.filter { it.width == w && it.height == h }
        if (aligned.isEmpty()) return null
        if (aligned.size == 1) {
            val copy = aligned[0].copy(Bitmap.Config.ARGB_8888, false)
            return AnalysisResult(MODE_STATIC, 1f, 1, copy, null, emptyList())
        }
        val pixList = ArrayList<IntArray>(aligned.size)
        for (bmp in aligned) {
            val arr = IntArray(w * h)
            bmp.getPixels(arr, 0, w, 0, 0, w, h)
            pixList.add(arr)
        }
        val pa = analyzePixels(w, h, pixList, maxKeyframes = maxKeyframes)
        return when (pa.dynMode) {
            MODE_MASK -> {
                val tpl = Bitmap.createBitmap(pa.meanPixels!!, w, h, Bitmap.Config.ARGB_8888)
                val mask = Bitmap.createBitmap(pa.maskPixels!!, w, h, Bitmap.Config.ARGB_8888)
                AnalysisResult(MODE_MASK, pa.staticRatio, pa.totalFrames, tpl, mask, emptyList())
            }
            MODE_KEYFRAMES -> {
                val idxs = pa.keyframeIndices
                val first = Bitmap.createBitmap(pixList[idxs[0]], w, h, Bitmap.Config.ARGB_8888)
                val extras = ArrayList<Bitmap>(idxs.size - 1)
                for (i in 1 until idxs.size) {
                    extras.add(Bitmap.createBitmap(pixList[idxs[i]], w, h, Bitmap.Config.ARGB_8888))
                }
                AnalysisResult(MODE_KEYFRAMES, pa.staticRatio, pa.totalFrames, first, null, extras)
            }
            else -> {
                val tpl = Bitmap.createBitmap(
                    pa.meanPixels ?: pixList[0],
                    w, h, Bitmap.Config.ARGB_8888
                )
                AnalysisResult(MODE_STATIC, pa.staticRatio, pa.totalFrames, tpl, null, emptyList())
            }
        }
    }
}
