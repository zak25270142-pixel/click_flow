package com.clickflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 模板查找（全屏 / 指定 ROI）：
 *  - 灰度金字塔粗搜（自适应降采样到模板短边约 10~24px）→ 取 top-K 候选（NMS 去重）
 *  - 逐级灰度 ZNCC 细化 → 原图 RGB NCC 精验（与旧「框内裁剪比对」同一口径，阈值含义不变）
 *  - 抗轻微位移（匹配时自动对齐）、抗整体亮度/对比度变化；支持 masks（悬浮条矩形）在精验时剔除
 *  - 返回最佳匹配位置（模板左上角在整屏的 px 坐标）与置信度 0~1
 */
class TemplateFinder(private val frame: Bitmap) {

    data class Match(val conf: Float, val left: Int, val top: Int)

    val width: Int = frame.width
    val height: Int = frame.height

    private val lvCount: Int
    private val gw: IntArray
    private val gh: IntArray
    private val gray: Array<IntArray>
    private val framePix: IntArray

    /** 每级积分图（懒构建）：sum 与 sqSum，尺寸 (w+1)*(h+1) */
    private val integralSum: Array<LongArray?>
    private val integralSq: Array<LongArray?>

    init {
        var count = 1
        var w = width
        var h = height
        while (count < MAX_LEVEL + 1 && min(w, h) >= 8) {
            w /= 2
            h /= 2
            if (min(w, h) < 8) break
            count++
        }
        lvCount = count
        gw = IntArray(count)
        gh = IntArray(count)
        gray = Array(count) { IntArray(0) }
        integralSum = arrayOfNulls(count)
        integralSq = arrayOfNulls(count)

        val pix = IntArray(width * height)
        frame.getPixels(pix, 0, width, 0, 0, width, height)
        framePix = pix
        val g0 = IntArray(width * height)
        for (i in pix.indices) {
            val c = pix[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            g0[i] = (r * 77 + g * 150 + b * 29) shr 8
        }
        gray[0] = g0
        gw[0] = width
        gh[0] = height
        for (l in 1 until count) {
            val pw = gw[l - 1]
            val ph = gh[l - 1]
            val nw = pw / 2
            val nh = ph / 2
            val prev = gray[l - 1]
            val cur = IntArray(nw * nh)
            for (y in 0 until nh) {
                val r0 = (y * 2) * pw
                val r1 = (y * 2 + 1) * pw
                val dst = y * nw
                for (x in 0 until nw) {
                    val i0 = r0 + x * 2
                    val i1 = r1 + x * 2
                    cur[dst + x] = (prev[i0] + prev[i0 + 1] + prev[i1] + prev[i1 + 1] + 2) shr 2
                }
            }
            gray[l] = cur
            gw[l] = nw
            gh[l] = nh
        }
    }

    private fun ensureIntegral(level: Int) {
        if (integralSum[level] != null) return
        val w = gw[level]
        val h = gh[level]
        val g = gray[level]
        val stride = w + 1
        val sum = LongArray((w + 1) * (h + 1))
        val sq = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0L
            var rowSq = 0L
            val src = y * w
            val cur = (y + 1) * stride
            val up = y * stride
            for (x in 0 until w) {
                val v = g[src + x]
                rowSum += v
                rowSq += v.toLong() * v
                sum[cur + x + 1] = sum[up + x + 1] + rowSum
                sq[cur + x + 1] = sq[up + x + 1] + rowSq
            }
        }
        integralSum[level] = sum
        integralSq[level] = sq
    }

    /**
     * 多帧关键帧/掩码匹配：复用同一张屏幕截图的灰度金字塔，任一帧达到 threshold 立即早停返回，
     * 否则返回所有候选帧中置信度最高的 Match。
     */
    fun findMulti(
        tpl: Bitmap,
        extraTpls: List<Bitmap>,
        mask: Bitmap?,
        roi: Rect,
        masks: List<Rect>,
        threshold: Float
    ): Match? {
        var best = find(tpl, roi, masks, threshold, mask)
        if (best != null && best.conf >= threshold) return best
        for (alt in extraTpls) {
            val m = find(alt, roi, masks, threshold, mask = null)
            if (m != null && (best == null || m.conf > best.conf)) best = m
            if (best != null && best.conf >= threshold) return best
        }
        return best
    }

    /**
     * 在 roi 内查找 tpl：要求模板完整落在 roi 内（roi 为空/模板比 roi 大 → 返回 null）。
     * threshold 仅用于提前结束（某候选精验已达标即返回）。
     * mask 非空且与 tpl 同尺寸时，alpha ≤ 127 的像素在粗搜、细化与精验中均被跳过（用于动态快照稳定掩码）。
     */
    fun find(tpl: Bitmap, roi: Rect, masks: List<Rect>, threshold: Float, mask: Bitmap? = null): Match? {
        val tw = tpl.width
        val th = tpl.height
        if (tw <= 0 || th <= 0 || tw > width || th > height) return null
        if (roi.width() <= 0 || roi.height() <= 0) return null
        val x0 = max(0, roi.left)
        val y0 = max(0, roi.top)
        val x1 = min(width - tw, roi.right - tw)
        val y1 = min(height - th, roi.bottom - th)
        if (x1 < x0 || y1 < y0) return null

        // 遮罩转整屏布尔网格：每像素 O(1) 判断（预览层标记多，逐矩形遍历会拖垮查找）
        val maskGrid: BooleanArray? = if (masks.isEmpty()) null else {
            val g = BooleanArray(width * height)
            for (m in masks) {
                val ml = max(0, m.left)
                val mt = max(0, m.top)
                val mr = min(width, m.right)
                val mb = min(height, m.bottom)
                for (y in mt until mb) {
                    val row = y * width
                    for (x in ml until mr) g[row + x] = true
                }
            }
            g
        }

        // ---- 模板灰度金字塔（含可选动态快照掩码） ----
        val tpix = IntArray(tw * th)
        tpl.getPixels(tpix, 0, tw, 0, 0, tw, th)
        val tplMask: BooleanArray? = if (mask != null && mask.width == tw && mask.height == th) {
            val mp = IntArray(tw * th)
            mask.getPixels(mp, 0, tw, 0, 0, tw, th)
            var kept = 0
            val out = BooleanArray(tw * th) { i ->
                val ok = ((mp[i] ushr 24) and 0xFF) > 127
                if (ok) kept++
                ok
            }
            if (kept >= 4) out else null
        } else null
        val tg = Array(lvCount) { IntArray(0) }
        val tlw = IntArray(lvCount)
        val tlh = IntArray(lvCount)
        tg[0] = IntArray(tw * th)
        for (i in tpix.indices) {
            val c = tpix[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            tg[0][i] = (r * 77 + g * 150 + b * 29) shr 8
        }
        tlw[0] = tw
        tlh[0] = th
        for (l in 1 until lvCount) {
            val pw = tlw[l - 1]
            val ph = tlh[l - 1]
            val nw = pw / 2
            val nh = ph / 2
            if (nw < 1 || nh < 1) break
            val prev = tg[l - 1]
            val cur = IntArray(nw * nh)
            for (y in 0 until nh) {
                val r0 = (y * 2) * pw
                val r1 = (y * 2 + 1) * pw
                val dst = y * nw
                for (x in 0 until nw) {
                    val i0 = r0 + x * 2
                    val i1 = r1 + x * 2
                    cur[dst + x] = (prev[i0] + prev[i0 + 1] + prev[i1] + prev[i1 + 1] + 2) shr 2
                }
            }
            tg[l] = cur
            tlw[l] = nw
            tlh[l] = nh
        }

        // 选粗搜层级：模板短边在该层 >= 6 的最大层
        var k = 0
        for (l in 1 until lvCount) {
            if (tlw[l] <= 0 || tlh[l] <= 0) break
            if (min(tlw[l], tlh[l]) >= COARSE_MIN_SIDE) k = l else break
        }
        val S = 1 shl k
        val tW = tlw[k]
        val tH = tlh[k]
        val cw = gw[k]
        val ch = gh[k]
        val cg = gray[k]

        // 粗搜位置范围（ROI 映射到该层；按 floor 取整，边界单个格子允许）
        val maxCX = (cw - tW).coerceAtLeast(0)
        val maxCY = (ch - tH).coerceAtLeast(0)
        val cx0 = (x0 / S).coerceIn(0, maxCX)
        val cy0 = (y0 / S).coerceIn(0, maxCY)
        val cx1 = (x1 / S).coerceIn(0, maxCX)
        val cy1 = (y1 / S).coerceIn(0, maxCY)

        // 模板零均值 + 方差（粗层）
        val tt = tg[k]
        val tn = tW * tH
        var tsum = 0L
        for (v in tt) tsum += v
        val tmean = tsum.toDouble() / tn
        val tzm = FloatArray(tn)
        var tVar = 0.0
        for (i in 0 until tn) {
            val z = tt[i] - tmean
            tzm[i] = z.toFloat()
            tVar += z * z
        }
        val flatTpl = tVar < 65.0 * tn
        val tNorm = if (flatTpl) 0.0 else sqrt(tVar)

        ensureIntegral(k)
        val iSum = integralSum[k]!!
        val iSq = integralSq[k]!!
        val stride = cw + 1

        val posW = cx1 - cx0 + 1
        val posH = cy1 - cy0 + 1
        val scores = FloatArray(posW * posH)
        var bestIdx = 0
        var bestScore = -Float.MAX_VALUE
        val invArea255 = 1.0 / (tn * 255.0)

        for (py in 0 until posH) {
            val cy = cy0 + py
            for (px in 0 until posW) {
                val cx = cx0 + px
                // 悬浮条遮罩或动态快照模板掩码：走逐格跳过路径
                var overlapped = tplMask != null
                if (!overlapped && masks.isNotEmpty()) {
                    val fl = cx * S
                    val ft = cy * S
                    for (m in masks) {
                        if (fl < m.right && fl + tw > m.left && ft < m.bottom && ft + th > m.top) {
                            overlapped = true
                            break
                        }
                    }
                }
                val score: Float
                if (overlapped) {
                    // 逐格跳过被遮罩的屏幕像素及动态快照忽略像素
                    val bx0 = cx * S + S / 2
                    val by0 = cy * S + S / 2
                    if (flatTpl) {
                        var diff = 0L
                        var cnt = 0
                        for (yy in 0 until tH) {
                            val sy = min(height - 1, by0 + yy * S)
                            val ty = min(th - 1, yy * S + S / 2)
                            val fRow = sy * width
                            val tRow = ty * tw
                            for (xx in 0 until tW) {
                                val sx = min(width - 1, bx0 + xx * S)
                                val tx = min(tw - 1, xx * S + S / 2)
                                if (maskGrid != null && maskGrid[fRow + sx]) continue
                                if (tplMask != null && !tplMask[tRow + tx]) continue
                                val a = framePix[fRow + sx]
                                val b = tpix[tRow + tx]
                                diff += max(
                                    kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
                                    max(
                                        kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)),
                                        kotlin.math.abs((a and 0xFF) - (b and 0xFF))
                                    )
                                )
                                cnt++
                            }
                        }
                        score = if (cnt == 0) 0f else (1.0 - diff / (cnt * 255.0)).toFloat().coerceIn(0f, 1f)
                    } else {
                        var s1 = 0.0; var s2 = 0.0; var t1 = 0.0; var t2 = 0.0; var sft = 0.0
                        var cnt = 0
                        var ti = 0
                        for (yy in 0 until tH) {
                            val base = (cy + yy) * cw + cx
                            val sy = min(height - 1, by0 + yy * S)
                            val ty = min(th - 1, yy * S + S / 2)
                            val mrow = sy * width
                            val tRow = ty * tw
                            for (xx in 0 until tW) {
                                val tv = tt[ti++].toDouble()
                                val sx = min(width - 1, bx0 + xx * S)
                                val tx = min(tw - 1, xx * S + S / 2)
                                if (maskGrid != null && maskGrid[mrow + sx]) continue
                                if (tplMask != null && !tplMask[tRow + tx]) continue
                                val a = cg[base + xx].toDouble()
                                s1 += a; s2 += a * a; t1 += tv; t2 += tv * tv; sft += a * tv
                                cnt++
                            }
                        }
                        score = if (cnt < 4) 0f else {
                            val vf = s2 - s1 * s1 / cnt
                            val vt = t2 - t1 * t1 / cnt
                            if (vf < 65.0 * cnt || vt < 65.0 * cnt) 0f
                            else ((sft - s1 * t1 / cnt) / sqrt(vf * vt)).toFloat().coerceIn(-1f, 1f)
                        }
                    }
                } else if (flatTpl) {
                    // 纯色模板：与 rgbConfidence 统一采用 RGB 最大通道差，区分同亮度不同色相区域
                    val bx0 = cx * S + S / 2
                    val by0 = cy * S + S / 2
                    var diff = 0L
                    for (yy in 0 until tH) {
                        val sy = min(height - 1, by0 + yy * S)
                        val ty = min(th - 1, yy * S + S / 2)
                        val fRow = sy * width
                        val tRow = ty * tw
                        for (xx in 0 until tW) {
                            val sx = min(width - 1, bx0 + xx * S)
                            val tx = min(tw - 1, xx * S + S / 2)
                            val a = framePix[fRow + sx]
                            val b = tpix[tRow + tx]
                            diff += max(
                                kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
                                max(
                                    kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)),
                                    kotlin.math.abs((a and 0xFF) - (b and 0xFF))
                                )
                            )
                        }
                    }
                    score = (1.0 - diff * invArea255).toFloat().coerceIn(0f, 1f)
                } else {
                    val l = cx
                    val t = cy
                    val r = cx + tW
                    val b = cy + tH
                    val ss = iSum[b * stride + r] - iSum[t * stride + r] - iSum[b * stride + l] + iSum[t * stride + l]
                    val sq = iSq[b * stride + r] - iSq[t * stride + r] - iSq[b * stride + l] + iSq[t * stride + l]
                    val varF = sq - ss.toDouble() * ss / tn
                    if (varF < 65.0 * tn) {
                        score = 0f
                    } else {
                        var acc = 0.0
                        var ti = 0
                        for (yy in 0 until tH) {
                            val base = (cy + yy) * cw + cx
                            for (xx in 0 until tW) {
                                acc += cg[base + xx] * tzm[ti++]
                            }
                        }
                        score = (acc / (sqrt(varF) * tNorm)).toFloat().coerceIn(-1f, 1f)
                    }
                }
                val idx = py * posW + px
                scores[idx] = score
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = idx
                }
            }
        }

        // 取 top-K（NMS：候选间至少隔 minD 个粗格）
        val cand = ArrayList<Int>(TOP_K)
        val minD = max(2, min(tW, tH) / 2)
        val used = BooleanArray(posW * posH)
        while (cand.size < TOP_K) {
            var bi = -1
            var bs = -Float.MAX_VALUE
            for (i in scores.indices) {
                if (!used[i] && scores[i] > bs) {
                    bs = scores[i]
                    bi = i
                }
            }
            if (bi < 0) break
            if (cand.isNotEmpty() && bs < 0.05f) break
            cand.add(bi)
            val bx = bi % posW
            val by = bi / posW
            for (yy in max(0, by - minD)..min(posH - 1, by + minD)) {
                for (xx in max(0, bx - minD)..min(posW - 1, bx + minD)) {
                    used[yy * posW + xx] = true
                }
            }
        }
        if (cand.isEmpty()) cand.add(bestIdx)
        // 粗搜最高分都很低（明显不匹配）：只精验最高那一个候选，避免无谓的 RGB 精验耗时
        if (bestScore < 0.30f && cand.size > 1) {
            val keep = cand[0]
            cand.clear()
            cand.add(keep)
        }

        // ---- 细化 + RGB 精验 ----
        var best: Match? = null
        for (ci in cand) {
            val bx = ci % posW + cx0
            val by = ci / posW + cy0
            var estX = bx * S
            var estY = by * S
            // 逐级灰度细化（到 1 级）；候选位置约束在 ROI 附近（允许粗层一格误差），防止被遮挡/噪声带出 ROI
            for (l in k - 1 downTo 1) {
                if (tlw[l] <= 0 || tlh[l] <= 0) continue
                val scale = 1 shl l
                val ex = estX / scale
                val ey = estY / scale
                val margin = scale - 1
                var bdx = 0
                var bdy = 0
                var bsc = -Float.MAX_VALUE
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val nlx = ex + dx
                        val nly = ey + dy
                        val fpl = nlx * scale
                        val fpt = nly * scale
                        if (fpl < x0 - margin || fpl > x1 + margin || fpt < y0 - margin || fpt > y1 + margin) continue
                        val sc = grayScore(l, tg[l], tlw[l], tlh[l], nlx, nly, maskGrid, tpix, tw, th, tplMask)
                        if (sc > bsc) {
                            bsc = sc
                            bdx = dx
                            bdy = dy
                        }
                    }
                }
                if (bsc > -Float.MAX_VALUE) {
                    estX = (ex + bdx) * scale
                    estY = (ey + bdy) * scale
                }
            }
            // 原图 RGB NCC：±1 px（k==0 时粗搜已是全精度位置，±2）
            val rad = if (k == 0) 2 else 1
            var bestConf = -1f
            var bl = 0
            var bt = 0
            for (dy in -rad..rad) {
                for (dx in -rad..rad) {
                    val lx = estX + dx
                    val ty = estY + dy
                    // 严格限制在 ROI 内（模板必须完整落在比对框里），也不再越出屏幕
                    if (lx < x0 || lx > x1 || ty < y0 || ty > y1) continue
                    val c = rgbConfidence(tw, th, lx, ty, tpix, maskGrid, tplMask)
                    if (c > bestConf) {
                        bestConf = c
                        bl = lx
                        bt = ty
                    }
                }
            }
            if (bestConf < 0f) continue
            if (best == null || bestConf > best.conf) best = Match(bestConf, bl, bt)
            if (bestConf >= threshold) return best
        }
        return best
    }

    /** 某级灰度 ZNCC（用于细化）；纯色模板与 rgbConfidence 统一采用 RGB 最大通道平均绝对差，避免同亮度异色并列满分。 */
    private fun grayScore(
        l: Int,
        tg: IntArray,
        tw: Int,
        th: Int,
        lx: Int,
        ly: Int,
        maskGrid: BooleanArray?,
        tpix: IntArray,
        twFull: Int,
        thFull: Int,
        tplMask: BooleanArray?
    ): Float {
        val w = gw[l]
        val h = gh[l]
        if (lx < 0 || ly < 0 || lx > w - tw || ly > h - th) return -2f
        val f = gray[l]
        var sf = 0.0
        var sf2 = 0.0
        var st = 0.0
        var st2 = 0.0
        var sft = 0.0
        var rgbDiff = 0L
        var n = 0
        val scale = 1 shl l
        val bx0 = lx * scale + scale / 2
        val by0 = ly * scale + scale / 2
        for (y in 0 until th) {
            val base = (ly + y) * w + lx
            val tb = y * tw
            val sy = min(height - 1, by0 + y * scale)
            val ty = min(thFull - 1, y * scale + scale / 2)
            val mrow = sy * width
            val tRow = ty * twFull
            for (x in 0 until tw) {
                val sx = min(width - 1, bx0 + x * scale)
                val tx = min(twFull - 1, x * scale + scale / 2)
                if (maskGrid != null && maskGrid[mrow + sx]) continue
                if (tplMask != null && !tplMask[tRow + tx]) continue
                val ai = f[base + x]
                val bi = tg[tb + x]
                val a = ai.toDouble()
                val b = bi.toDouble()
                sf += a; sf2 += a * a; st += b; st2 += b * b; sft += a * b
                val fa = framePix[mrow + sx]
                val fb = tpix[tRow + tx]
                rgbDiff += max(
                    kotlin.math.abs(((fa shr 16) and 0xFF) - ((fb shr 16) and 0xFF)),
                    max(
                        kotlin.math.abs(((fa shr 8) and 0xFF) - ((fb shr 8) and 0xFF)),
                        kotlin.math.abs((fa and 0xFF) - (fb and 0xFF))
                    )
                )
                n++
            }
        }
        if (n < 4) return 0f
        val nd = n.toDouble()
        val varF = sf2 - sf * sf / nd
        val varT = st2 - st * st / nd
        if (varT < 65.0 * nd) {
            return (1.0 - rgbDiff.toDouble() / (255.0 * nd)).toFloat().coerceIn(0f, 1f)
        }
        if (varF < 65.0 * nd) return 0f
        val cov = sft - sf * st / nd
        return (cov / sqrt(varF * varT)).toFloat().coerceIn(-1f, 1f)
    }

    /**
     * RGB 三通道零均值归一化互相关（与旧 Runner.confidence 完全一致）：
     * 纯色通道不参与；三通道都纯色时退化为最大通道平均绝对差。
     */
    private fun rgbConfidence(
        w: Int,
        h: Int,
        left: Int,
        top: Int,
        tpix: IntArray,
        maskGrid: BooleanArray?,
        tplMask: BooleanArray?
    ): Float {
        val sf = DoubleArray(3)
        val st = DoubleArray(3)
        val sff = DoubleArray(3)
        val stt = DoubleArray(3)
        val sft = DoubleArray(3)
        var absSum = 0L
        var n = 0L
        for (y in 0 until h) {
            val sy = top + y
            val row = y * w
            val mrow = sy * width + left
            for (x in 0 until w) {
                if (maskGrid != null && maskGrid[mrow + x]) continue
                if (tplMask != null && !tplMask[row + x]) continue
                val a = framePix[mrow + x]
                val b = tpix[row + x]
                val ar = (a shr 16) and 0xFF
                val ag = (a shr 8) and 0xFF
                val ab = a and 0xFF
                val br = (b shr 16) and 0xFF
                val bg = (b shr 8) and 0xFF
                val bb = b and 0xFF
                sf[0] += ar; sf[1] += ag; sf[2] += ab
                st[0] += br; st[1] += bg; st[2] += bb
                sff[0] += ar.toDouble() * ar; sff[1] += ag.toDouble() * ag; sff[2] += ab.toDouble() * ab
                stt[0] += br.toDouble() * br; stt[1] += bg.toDouble() * bg; stt[2] += bb.toDouble() * bb
                sft[0] += ar.toDouble() * br; sft[1] += ag.toDouble() * bg; sft[2] += ab.toDouble() * bb
                absSum += max(kotlin.math.abs(ar - br), max(kotlin.math.abs(ag - bg), kotlin.math.abs(ab - bb)))
                n++
            }
        }
        if (n == 0L) return 0f
        val nd = n.toDouble()
        var nccSum = 0.0
        var ch = 0
        for (c in 0..2) {
            val varF = sff[c] - sf[c] * sf[c] / nd
            val varT = stt[c] - st[c] * st[c] / nd
            if (varF < 65.0 * nd || varT < 65.0 * nd) continue
            val cov = sft[c] - sf[c] * st[c] / nd
            nccSum += cov / sqrt(varF * varT)
            ch++
        }
        if (ch == 0) return (1.0 - absSum.toDouble() / (255.0 * nd)).toFloat().coerceIn(0f, 1f)
        return (nccSum / ch).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        private const val MAX_LEVEL = 4
        private const val COARSE_MIN_SIDE = 6
        private const val TOP_K = 5
    }
}
