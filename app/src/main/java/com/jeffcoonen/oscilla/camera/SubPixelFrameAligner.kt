package com.jeffcoonen.oscilla.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin 2D sub-pixel frame registration using:
 * 1. 128x64 2D Phase Correlation (coarse shift recovery up to +/- 60 px horizontally, +/- 32 px vertically)
 * 2. 3-iteration Inverse-Compositional / Forward-Additive Huber-weighted Gauss-Newton (dx, dy, dtheta)
 *    refinement with brightness equalization so changing seconds digits do not pull alignment.
 *
 * Sign convention:
 * If a feature at (x, y) in `ref` moves to (cx, cy) in `curr`:
 *   cx = (x - halfW) * cos(dtheta) - (y - halfH) * sin(dtheta) + halfW + dx
 *   cy = (x - halfW) * sin(dtheta) + (y - halfH) * cos(dtheta) + halfH + dy
 */
class SubPixelFrameAligner(
    val width: Int = 320,
    val height: Int = 128
) {
    data class AlignmentResult(
        val dx: Float,
        val dy: Float,
        val dthetaRad: Float,
        val peakConfidence: Float,
        val residualMad: Float,
        val meanDelta: Float,
        val valid: Boolean
    )

    companion object {
        private const val FFT_W = 128
        private const val FFT_H = 64
        private const val FFT_N = FFT_W * FFT_H
        private const val MAX_SHIFT_SMALL_X = 24
        private const val MAX_SHIFT_SMALL_Y = 16
        private const val BORDER_SMALL_X = 8
        private const val BORDER_SMALL_Y = 6
        private const val GN_STRIDE = 2
        private const val MAX_THETA_RAD = 0.12f
        private const val HUBER_DELTA = 14f
    }

    private val scaleX = width.toFloat() / FFT_W
    private val scaleY = height.toFloat() / FFT_H
    private val halfSmallW = (FFT_W - 1) * 0.5f
    private val halfSmallH = (FFT_H - 1) * 0.5f
    private val halfFullW = (width - 1) * 0.5f
    private val halfFullH = (height - 1) * 0.5f

    private var hasReference = false
    private val refSmall = FloatArray(FFT_N)
    private var refMean = 0f
    private val refFftRe = FloatArray(FFT_N)
    private val refFftIm = FloatArray(FFT_N)

    // Precomputed Hann window for 128x64
    private val hannWindow = FloatArray(FFT_N)

    // Precomputed reference interior sample points & gradients for Gauss-Newton
    private val sampleCoordsX: IntArray
    private val sampleCoordsY: IntArray
    private val sampleRefVal: FloatArray
    private val sampleIx: FloatArray
    private val sampleIy: FloatArray
    private val sampleCount: Int

    // Scratch buffers to avoid per-frame allocations
    private val currSmall = FloatArray(FFT_N)
    private val currRe = FloatArray(FFT_N)
    private val currIm = FloatArray(FFT_N)
    private val crossRe = FloatArray(FFT_N)
    private val crossIm = FloatArray(FFT_N)
    private val rowRe = FloatArray(FFT_W)
    private val rowIm = FloatArray(FFT_W)
    private val colRe = FloatArray(FFT_H)
    private val colIm = FloatArray(FFT_H)
    private val sampleErrors: FloatArray

    init {
        val wx = FloatArray(FFT_W) { x ->
            (0.5 * (1.0 - cos(2.0 * PI * x / (FFT_W - 1)))).toFloat()
        }
        val wy = FloatArray(FFT_H) { y ->
            (0.5 * (1.0 - cos(2.0 * PI * y / (FFT_H - 1)))).toFloat()
        }
        for (y in 0 until FFT_H) {
            val rowOff = y * FFT_W
            for (x in 0 until FFT_W) {
                hannWindow[rowOff + x] = wx[x] * wy[y]
            }
        }

        val xs = mutableListOf<Int>()
        val ys = mutableListOf<Int>()
        for (y in BORDER_SMALL_Y until (FFT_H - BORDER_SMALL_Y) step GN_STRIDE) {
            for (x in BORDER_SMALL_X until (FFT_W - BORDER_SMALL_X) step GN_STRIDE) {
                xs.add(x)
                ys.add(y)
            }
        }
        sampleCount = xs.size
        sampleCoordsX = xs.toIntArray()
        sampleCoordsY = ys.toIntArray()
        sampleRefVal = FloatArray(sampleCount)
        sampleIx = FloatArray(sampleCount)
        sampleIy = FloatArray(sampleCount)
        sampleErrors = FloatArray(sampleCount)
    }

    fun isReady(): Boolean = hasReference

    fun clearReference() {
        hasReference = false
    }

    fun setReference(luma: ByteArray) {
        require(luma.size >= width * height) {
            "Expected at least ${width * height} luma bytes, got ${luma.size}"
        }
        refMean = downsampleToSmall(luma, refSmall)

        for (i in 0 until FFT_N) {
            refFftRe[i] = (refSmall[i] - refMean) * hannWindow[i]
            refFftIm[i] = 0f
        }
        fft2d(refFftRe, refFftIm, inverse = false)

        for (idx in 0 until sampleCount) {
            val x = sampleCoordsX[idx]
            val y = sampleCoordsY[idx]
            val off = y * FFT_W + x
            sampleRefVal[idx] = refSmall[off]
            sampleIx[idx] = 0.5f * (refSmall[off + 1] - refSmall[off - 1])
            sampleIy[idx] = 0.5f * (refSmall[off + FFT_W] - refSmall[off - FFT_W])
        }
        hasReference = true
    }

    fun align(currLuma: ByteArray): AlignmentResult {
        if (!hasReference || currLuma.size < width * height) {
            return AlignmentResult(0f, 0f, 0f, 0f, 1f, 0f, valid = false)
        }

        val currMean = downsampleToSmall(currLuma, currSmall)
        val meanDelta = currMean - refMean

        for (i in 0 until FFT_N) {
            currRe[i] = (currSmall[i] - currMean) * hannWindow[i]
            currIm[i] = 0f
        }
        fft2d(currRe, currIm, inverse = false)

        // Cross-power spectrum: R = (F_curr * conj(F_ref)) / (|F_curr * conj(F_ref)| + eps)
        for (i in 0 until FFT_N) {
            val aRe = currRe[i]
            val aIm = currIm[i]
            val bRe = refFftRe[i]
            val bIm = refFftIm[i]
            val prodRe = aRe * bRe + aIm * bIm
            val prodIm = aIm * bRe - aRe * bIm
            val mag = hypot(prodRe.toDouble(), prodIm.toDouble()).toFloat() + 1e-6f
            crossRe[i] = prodRe / mag
            crossIm[i] = prodIm / mag
        }
        fft2d(crossRe, crossIm, inverse = true)

        // Find phase-correlation peak within allowed shift window
        var bestPx = 0
        var bestPy = 0
        var bestVal = Float.NEGATIVE_INFINITY
        var sumAbs = 0.0

        for (y in 0 until FFT_H) {
            val sy = if (y <= FFT_H / 2) y else y - FFT_H
            val rowOff = y * FFT_W
            for (x in 0 until FFT_W) {
                val v = crossRe[rowOff + x]
                sumAbs += abs(v)
                val sx = if (x <= FFT_W / 2) x else x - FFT_W
                if (abs(sx) <= MAX_SHIFT_SMALL_X && abs(sy) <= MAX_SHIFT_SMALL_Y) {
                    if (v > bestVal) {
                        bestVal = v
                        bestPx = x
                        bestPy = y
                    }
                }
            }
        }

        val meanAbs = (sumAbs / FFT_N).toFloat()
        val peakConfidence = if (bestVal > 0f) bestVal / (meanAbs + 1e-6f) else 0f

        val xm = (bestPx - 1 + FFT_W) % FFT_W
        val xp = (bestPx + 1) % FFT_W
        val ym = (bestPy - 1 + FFT_H) % FFT_H
        val yp = (bestPy + 1) % FFT_H

        val subX = parabolicOffset(
            crossRe[bestPy * FFT_W + xm],
            bestVal,
            crossRe[bestPy * FFT_W + xp]
        )
        val subY = parabolicOffset(
            crossRe[ym * FFT_W + bestPx],
            bestVal,
            crossRe[yp * FFT_W + bestPx]
        )

        val coarseSignedX = (if (bestPx <= FFT_W / 2) bestPx else bestPx - FFT_W) + subX
        val coarseSignedY = (if (bestPy <= FFT_H / 2) bestPy else bestPy - FFT_H) + subY

        // Refine (dxSmall, dySmall, dthetaRad) using Huber-weighted Gauss-Newton on refSmall vs currSmall
        var dxSmall = coarseSignedX
        var dySmall = coarseSignedY
        var dtheta = 0f

        for (iter in 0 until 6) {
            val cosT = cos(dtheta)
            val sinT = sin(dtheta)

            // Accumulate symmetric 3x3 normal equations H * p = g (with Tikhonov damping)
            var h00 = 1e-3f
            var h01 = 0f
            var h02 = 0f
            var h11 = 1e-3f
            var h12 = 0f
            var h22 = 1e-3f
            var g0 = 0f
            var g1 = 0f
            var g2 = 0f

            for (idx in 0 until sampleCount) {
                val x = sampleCoordsX[idx].toFloat()
                val y = sampleCoordsY[idx].toFloat()
                val rx = x - halfSmallW
                val ry = y - halfSmallH

                // Warp sample into currSmall coordinates (matching full-res isotropic rotation)
                val cx = rx * cosT - ry * sinT * (scaleY / scaleX) + halfSmallW + dxSmall
                val cy = rx * sinT * (scaleX / scaleY) + ry * cosT + halfSmallH + dySmall
                if (cx < 1f || cx >= FFT_W - 2f || cy < 1f || cy >= FFT_H - 2f) continue

                val warpedCurr = sampleBilinearFloat(currSmall, FFT_W, FFT_H, cx, cy) - meanDelta
                // Residual r = ref(x) - (curr(W(x; p)) - meanDelta)
                // Since d(curr(W))/dp ~= grad(ref) * dW/dp, Gauss-Newton step satisfies:
                // J^T W J * dp = J^T W * (ref - curr_warped) ... wait:
                // Let e = curr_warped - ref. Minimizing sum rho(e):
                // First-order Taylor: curr(W(x; p + dp)) ~= curr(W(x; p)) + grad_ref * dW/dp * dp
                // Setting to ref gives J * dp = ref - curr_warped = -e.
                val err = sampleRefVal[idx] - warpedCurr
                val absErr = abs(err)
                val w = if (absErr <= HUBER_DELTA) 1f else HUBER_DELTA / absErr

                val ix = sampleIx[idx]
                val iy = sampleIy[idx]
                // d(cx)/d(dx, dy, dtheta) = [1, 0, -rx*sinT - ry*cosT] ~= [1, 0, -ry]
                // d(cy)/d(dx, dy, dtheta) = [0, 1,  rx*cosT - ry*sinT] ~= [0, 1,  rx]
                // Use aspect-corrected rotational Jacobian scaled to small-grid pixel geometry
                val dCxDTheta = -rx * sinT - ry * cosT * (scaleY / scaleX)
                val dCyDTheta = rx * cosT * (scaleX / scaleY) - ry * sinT
                val j0 = ix
                val j1 = iy
                val j2 = ix * dCxDTheta + iy * dCyDTheta

                val wj0 = w * j0
                val wj1 = w * j1
                val wj2 = w * j2

                h00 += wj0 * j0
                h01 += wj0 * j1
                h02 += wj0 * j2
                h11 += wj1 * j1
                h12 += wj1 * j2
                h22 += wj2 * j2

                g0 += wj0 * err
                g1 += wj1 * err
                g2 += wj2 * err
            }

            val step = solve3x3Symmetric(h00, h01, h02, h11, h12, h22, g0, g1, g2) ?: break
            val stepDx = step[0].coerceIn(-3.0f, 3.0f)
            val stepDy = step[1].coerceIn(-3.0f, 3.0f)
            val stepDt = step[2].coerceIn(-0.04f, 0.04f)

            dxSmall += stepDx
            dySmall += stepDy
            dtheta = (dtheta + stepDt).coerceIn(-MAX_THETA_RAD, MAX_THETA_RAD)

            if (abs(stepDx) < 0.02f && abs(stepDy) < 0.02f && abs(stepDt) < 0.0005f) {
                break
            }
        }

        // Trimmed residual MAD (excludes top 15% changing pixels so a watch second flip does not look like motion)
        val cosT = cos(dtheta)
        val sinT = sin(dtheta)
        var errCount = 0
        for (idx in 0 until sampleCount) {
            val x = sampleCoordsX[idx].toFloat()
            val y = sampleCoordsY[idx].toFloat()
            val rx = x - halfSmallW
            val ry = y - halfSmallH
            val cx = (rx * cosT - ry * sinT * (scaleY / scaleX) + halfSmallW + dxSmall).coerceIn(0f, FFT_W - 1.001f)
            val cy = (rx * sinT * (scaleX / scaleY) + ry * cosT + halfSmallH + dySmall).coerceIn(0f, FFT_H - 1.001f)
            val warpedCurr = sampleBilinearFloat(currSmall, FFT_W, FFT_H, cx, cy) - meanDelta
            sampleErrors[errCount++] = abs(sampleRefVal[idx] - warpedCurr) / 255f
        }

        val residualMad = if (errCount > 0) {
            sampleErrors.sort(0, errCount)
            val keep = max(1, (errCount * 0.85f).toInt())
            var sum = 0f
            for (i in 0 until keep) {
                sum += sampleErrors[i]
            }
            sum / keep
        } else {
            1f
        }

        val dxFull = dxSmall * scaleX
        val dyFull = dySmall * scaleY
        val valid = peakConfidence >= 4.0f &&
            residualMad <= 0.11f &&
            abs(dxFull) <= width * 0.18f &&
            abs(dyFull) <= height * 0.22f

        return AlignmentResult(
            dx = dxFull,
            dy = dyFull,
            dthetaRad = dtheta,
            peakConfidence = peakConfidence,
            residualMad = residualMad,
            meanDelta = meanDelta,
            valid = valid
        )
    }

    /**
     * Bilinearly warps `src` (full resolution) back into the reference keyframe coordinates
     * inside caller-owned `out`, equalizing brightness by subtracting `result.meanDelta`.
     */
    fun warpToReference(
        src: ByteArray,
        result: AlignmentResult,
        out: ByteArray
    ) {
        val total = width * height
        if (src.size < total || out.size < total) return
        val cosT = cos(result.dthetaRad)
        val sinT = sin(result.dthetaRad)
        val dx = result.dx
        val dy = result.dy
        val meanDelta = result.meanDelta
        val maxX = width - 1.001f
        val maxY = height - 1.001f

        for (y in 0 until height) {
            val ry = y - halfFullH
            val rowOff = y * width
            val baseX = -ry * sinT + halfFullW + dx
            val baseY = ry * cosT + halfFullH + dy
            for (x in 0 until width) {
                val rx = x - halfFullW
                val sx = (rx * cosT + baseX).coerceIn(0f, maxX)
                val sy = (rx * sinT + baseY).coerceIn(0f, maxY)

                val ix = sx.toInt()
                val iy = sy.toInt()
                val fx = sx - ix
                val fy = sy - iy

                val idx00 = iy * width + ix
                val p00 = src[idx00].toInt() and 0xFF
                val p10 = src[idx00 + 1].toInt() and 0xFF
                val p01 = src[idx00 + width].toInt() and 0xFF
                val p11 = src[idx00 + width + 1].toInt() and 0xFF

                val top = p00 + fx * (p10 - p00)
                val bot = p01 + fx * (p11 - p01)
                val interp = top + fy * (bot - top) - meanDelta
                out[rowOff + x] = interp.toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    /**
     * Fast mean-squared Laplacian sharpness metric on interior stride-2 grid.
     */
    fun computeSharpness(
        luma: ByteArray,
        w: Int = width,
        h: Int = height
    ): Float {
        if (luma.size < w * h || w < 16 || h < 16) return 0f
        var sumSq = 0.0
        var count = 0
        val xStart = max(4, w / 12)
        val xEnd = min(w - 4, w - w / 12)
        val yStart = max(4, h / 12)
        val yEnd = min(h - 4, h - h / 12)
        for (y in yStart until yEnd step 2) {
            val rowOff = y * w
            for (x in xStart until xEnd step 2) {
                val center = luma[rowOff + x].toInt() and 0xFF
                val left = luma[rowOff + x - 1].toInt() and 0xFF
                val right = luma[rowOff + x + 1].toInt() and 0xFF
                val up = luma[rowOff - w + x].toInt() and 0xFF
                val down = luma[rowOff + w + x].toInt() and 0xFF
                val lap = 4 * center - left - right - up - down
                sumSq += (lap * lap).toDouble()
                count++
            }
        }
        return if (count > 0) (sumSq / count).toFloat() else 0f
    }

    private fun downsampleToSmall(src: ByteArray, dst: FloatArray): Float {
        var totalSum = 0.0
        for (sy in 0 until FFT_H) {
            val y0 = (sy * height) / FFT_H
            val y1 = max(y0 + 1, ((sy + 1) * height) / FFT_H)
            val dstRow = sy * FFT_W
            for (sx in 0 until FFT_W) {
                val x0 = (sx * width) / FFT_W
                val x1 = max(x0 + 1, ((sx + 1) * width) / FFT_W)
                var sum = 0
                var cnt = 0
                for (y in y0 until y1) {
                    val rowOff = y * width
                    for (x in x0 until x1) {
                        sum += src[rowOff + x].toInt() and 0xFF
                        cnt++
                    }
                }
                val avg = if (cnt > 0) sum.toFloat() / cnt else 0f
                dst[dstRow + sx] = avg
                totalSum += avg
            }
        }
        return (totalSum / FFT_N).toFloat()
    }

    private fun sampleBilinearFloat(
        buf: FloatArray,
        w: Int,
        h: Int,
        x: Float,
        y: Float
    ): Float {
        val cx = x.coerceIn(0f, w - 1.001f)
        val cy = y.coerceIn(0f, h - 1.001f)
        val ix = cx.toInt()
        val iy = cy.toInt()
        val fx = cx - ix
        val fy = cy - iy
        val idx = iy * w + ix
        val p00 = buf[idx]
        val p10 = buf[idx + 1]
        val p01 = buf[idx + w]
        val p11 = buf[idx + w + 1]
        val top = p00 + fx * (p10 - p00)
        val bot = p01 + fx * (p11 - p01)
        return top + fy * (bot - top)
    }

    private fun parabolicOffset(vm: Float, v0: Float, vp: Float): Float {
        val denom = 2f * (vm - 2f * v0 + vp)
        if (abs(denom) < 1e-6f) return 0f
        return ((vm - vp) / denom).coerceIn(-0.5f, 0.5f)
    }

    private fun solve3x3Symmetric(
        a00: Float, a01: Float, a02: Float,
        a11: Float, a12: Float, a22: Float,
        b0: Float, b1: Float, b2: Float
    ): FloatArray? {
        val d = a00 * (a11 * a22 - a12 * a12) -
            a01 * (a01 * a22 - a12 * a02) +
            a02 * (a01 * a12 - a11 * a02)
        if (abs(d) < 1e-6f) return null
        val invD = 1f / d
        val c00 = a11 * a22 - a12 * a12
        val c01 = -(a01 * a22 - a12 * a02)
        val c02 = a01 * a12 - a11 * a02
        val c11 = a00 * a22 - a02 * a02
        val c12 = -(a00 * a12 - a01 * a02)
        val c22 = a00 * a11 - a01 * a01
        return floatArrayOf(
            (c00 * b0 + c01 * b1 + c02 * b2) * invD,
            (c01 * b0 + c11 * b1 + c12 * b2) * invD,
            (c02 * b0 + c12 * b1 + c22 * b2) * invD
        )
    }

    private fun fft2d(re: FloatArray, im: FloatArray, inverse: Boolean) {
        // Horizontal 1D FFTs
        for (y in 0 until FFT_H) {
            val rowOff = y * FFT_W
            for (x in 0 until FFT_W) {
                rowRe[x] = re[rowOff + x]
                rowIm[x] = im[rowOff + x]
            }
            fft1dRadix2(rowRe, rowIm, FFT_W, inverse)
            for (x in 0 until FFT_W) {
                re[rowOff + x] = rowRe[x]
                im[rowOff + x] = rowIm[x]
            }
        }
        // Vertical 1D FFTs
        for (x in 0 until FFT_W) {
            for (y in 0 until FFT_H) {
                val off = y * FFT_W + x
                colRe[y] = re[off]
                colIm[y] = im[off]
            }
            fft1dRadix2(colRe, colIm, FFT_H, inverse)
            for (y in 0 until FFT_H) {
                val off = y * FFT_W + x
                re[off] = colRe[y]
                im[off] = colIm[y]
            }
        }
    }

    private fun fft1dRadix2(re: FloatArray, im: FloatArray, n: Int, inverse: Boolean) {
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        val dir = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = dir * (2.0 * PI / len)
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                for (k in 0 until half) {
                    val even = i + k
                    val odd = even + half
                    val tRe = re[odd] * wRe - im[odd] * wIm
                    val tIm = re[odd] * wIm + im[odd] * wRe
                    re[odd] = re[even] - tRe
                    im[odd] = im[even] - tIm
                    re[even] += tRe
                    im[even] += tIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }
}
