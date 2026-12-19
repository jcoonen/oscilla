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
 * 1. Locally high-pass filtered 128x64 2D Phase Correlation (coarse shift recovery immune to sweeping glare)
 * 2. 6-iteration Huber-weighted 4-DOF Gauss-Newton (dx, dy, dtheta, dscale) refinement on local high-pass
 *    intensity with full-res brightness equalization so changing seconds digits and reflections do not pull alignment.
 *
 * Sign convention:
 * If a feature at (x, y) in `ref` moves to (cx, cy) in `curr`:
 *   cx = (1 + dscale) * ((x - halfW) * cos(dtheta) - (y - halfH) * sin(dtheta)) + halfW + dx
 *   cy = (1 + dscale) * ((x - halfW) * sin(dtheta) + (y - halfH) * cos(dtheta)) + halfH + dy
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
        val valid: Boolean,
        val dscale: Float = 0f
    )

    companion object {
        private const val FFT_W = 128
        private const val FFT_H = 64
        private const val FFT_N = FFT_W * FFT_H
        private const val MAX_SHIFT_SMALL_X = 24
        private const val MAX_SHIFT_SMALL_Y = 16
        private const val BORDER_SMALL_X = 8
        private const val BORDER_SMALL_Y = 6
        private const val LOCAL_SHIFT_SMALL_X = 8
        private const val LOCAL_SHIFT_SMALL_Y = 6
        private const val GN_STRIDE = 2
        private const val MAX_THETA_RAD = 0.12f
        private const val MAX_SCALE_DELTA = 0.08f
        private const val HP_RADIUS_SMALL = 5
        private const val HUBER_DELTA_HP = 10f
    }

    private val scaleX = width.toFloat() / FFT_W
    private val scaleY = height.toFloat() / FFT_H
    private val halfSmallW = (FFT_W - 1) * 0.5f
    private val halfSmallH = (FFT_H - 1) * 0.5f
    private val halfFullW = (width - 1) * 0.5f
    private val halfFullH = (height - 1) * 0.5f

    private var hasReference = false
    private val refSmall = FloatArray(FFT_N)
    private val refHpSmall = FloatArray(FFT_N)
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
    private val currHpSmall = FloatArray(FFT_N)
    private val preWarpedSmall = FloatArray(FFT_N)
    private val integralSmall = DoubleArray((FFT_W + 1) * (FFT_H + 1))

    // Warm-start tracking state across consecutive frames
    private var hasLastValid = false
    private var lastDxSmall = 0f
    private var lastDySmall = 0f
    private var lastDtheta = 0f
    private var lastDscale = 0f
    private val gnMat = DoubleArray(16)
    private val gnRhs = DoubleArray(4)
    private val gnSol = FloatArray(4)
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
        hasLastValid = false
        lastDxSmall = 0f
        lastDySmall = 0f
        lastDtheta = 0f
        lastDscale = 0f
    }

    fun setReference(luma: ByteArray) {
        require(luma.size >= width * height) {
            "Expected at least ${width * height} luma bytes, got ${luma.size}"
        }
        hasLastValid = false
        lastDxSmall = 0f
        lastDySmall = 0f
        lastDtheta = 0f
        lastDscale = 0f
        refMean = downsampleToSmall(luma, refSmall)
        computeHighPassSmall(refSmall, refHpSmall)

        for (i in 0 until FFT_N) {
            refFftRe[i] = refHpSmall[i] * hannWindow[i]
            refFftIm[i] = 0f
        }
        fft2d(refFftRe, refFftIm, inverse = false)

        for (idx in 0 until sampleCount) {
            val x = sampleCoordsX[idx]
            val y = sampleCoordsY[idx]
            val off = y * FFT_W + x
            sampleRefVal[idx] = refHpSmall[off]
            sampleIx[idx] = 0.5f * (refHpSmall[off + 1] - refHpSmall[off - 1])
            sampleIy[idx] = 0.5f * (refHpSmall[off + FFT_W] - refHpSmall[off - FFT_W])
        }
        hasReference = true
    }

    private data class PhasePeak(val shiftX: Float, val shiftY: Float, val confidence: Float)

    private data class GnFit(
        val dxSmall: Float,
        val dySmall: Float,
        val dtheta: Float,
        val dscale: Float,
        val residualMad: Float,
        val ncc: Float
    )

    private fun runPhaseCorrelation(
        hpGrid: FloatArray,
        maxShiftX: Int,
        maxShiftY: Int
    ): PhasePeak {
        for (i in 0 until FFT_N) {
            currRe[i] = hpGrid[i] * hannWindow[i]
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
                if (abs(sx) <= maxShiftX && abs(sy) <= maxShiftY) {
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

        val signedX = (if (bestPx <= FFT_W / 2) bestPx else bestPx - FFT_W) + subX
        val signedY = (if (bestPy <= FFT_H / 2) bestPy else bestPy - FFT_H) + subY
        return PhasePeak(signedX, signedY, peakConfidence)
    }

    private fun refine4Dof(
        initDx: Float,
        initDy: Float,
        initDt: Float,
        initDs: Float
    ): GnFit {
        var dxSmall = initDx
        var dySmall = initDy
        var dtheta = initDt
        var dscale = initDs
        val yx = scaleY / scaleX
        val xy = scaleX / scaleY

        for (iter in 0 until 6) {
            val cosT = cos(dtheta)
            val sinT = sin(dtheta)
            val s = 1f + dscale

            var h00 = 1e-3; var h01 = 0.0; var h02 = 0.0; var h03 = 0.0
            var h11 = 1e-3; var h12 = 0.0; var h13 = 0.0
            var h22 = 1e-2; var h23 = 0.0
            var h33 = 1e-2
            var g0 = 0.0; var g1 = 0.0; var g2 = 0.0; var g3 = 0.0

            for (idx in 0 until sampleCount) {
                val x = sampleCoordsX[idx].toFloat()
                val y = sampleCoordsY[idx].toFloat()
                val rx = x - halfSmallW
                val ry = y - halfSmallH

                val u = rx * cosT - ry * sinT * yx
                val v = rx * sinT * xy + ry * cosT
                val cx = s * u + halfSmallW + dxSmall
                val cy = s * v + halfSmallH + dySmall
                if (cx < 1f || cx >= FFT_W - 2f || cy < 1f || cy >= FFT_H - 2f) continue

                val warpedCurr = sampleBilinearFloat(currHpSmall, FFT_W, FFT_H, cx, cy)
                val err = sampleRefVal[idx] - warpedCurr
                val absErr = abs(err)
                val w = if (absErr <= HUBER_DELTA_HP) 1.0 else (HUBER_DELTA_HP / absErr).toDouble()

                val ix = sampleIx[idx].toDouble()
                val iy = sampleIy[idx].toDouble()
                val dCxDTheta = s * (-rx * sinT - ry * cosT * yx)
                val dCyDTheta = s * (rx * cosT * xy - ry * sinT)

                val j0 = ix
                val j1 = iy
                val j2 = ix * dCxDTheta + iy * dCyDTheta
                val j3 = ix * u + iy * v

                val wj0 = w * j0
                val wj1 = w * j1
                val wj2 = w * j2
                val wj3 = w * j3

                h00 += wj0 * j0
                h01 += wj0 * j1
                h02 += wj0 * j2
                h03 += wj0 * j3
                h11 += wj1 * j1
                h12 += wj1 * j2
                h13 += wj1 * j3
                h22 += wj2 * j2
                h23 += wj2 * j3
                h33 += wj3 * j3

                val errD = err.toDouble()
                g0 += wj0 * errD
                g1 += wj1 * errD
                g2 += wj2 * errD
                g3 += wj3 * errD
            }

            gnMat[0] = h00; gnMat[1] = h01; gnMat[2] = h02; gnMat[3] = h03
            gnMat[4] = h01; gnMat[5] = h11; gnMat[6] = h12; gnMat[7] = h13
            gnMat[8] = h02; gnMat[9] = h12; gnMat[10] = h22; gnMat[11] = h23
            gnMat[12] = h03; gnMat[13] = h13; gnMat[14] = h23; gnMat[15] = h33
            gnRhs[0] = g0; gnRhs[1] = g1; gnRhs[2] = g2; gnRhs[3] = g3

            if (!solve4x4Symmetric()) break

            val stepDx = gnSol[0].coerceIn(-3.0f, 3.0f)
            val stepDy = gnSol[1].coerceIn(-3.0f, 3.0f)
            val stepDt = gnSol[2].coerceIn(-0.04f, 0.04f)
            val stepDs = gnSol[3].coerceIn(-0.025f, 0.025f)

            dxSmall += stepDx
            dySmall += stepDy
            dtheta = (dtheta + stepDt).coerceIn(-MAX_THETA_RAD, MAX_THETA_RAD)
            dscale = (dscale + stepDs).coerceIn(-MAX_SCALE_DELTA, MAX_SCALE_DELTA)

            if (abs(stepDx) < 0.02f &&
                abs(stepDy) < 0.02f &&
                abs(stepDt) < 0.0005f &&
                abs(stepDs) < 0.0005f
            ) {
                break
            }
        }

        // Trimmed residual MAD + normalized cross-correlation strictly over in-bounds sample points
        val cosT = cos(dtheta)
        val sinT = sin(dtheta)
        val s = 1f + dscale
        var errCount = 0
        var dotProd = 0.0
        var refSq = 0.0
        var currSq = 0.0
        for (idx in 0 until sampleCount) {
            val x = sampleCoordsX[idx].toFloat()
            val y = sampleCoordsY[idx].toFloat()
            val rx = x - halfSmallW
            val ry = y - halfSmallH
            val u = rx * cosT - ry * sinT * yx
            val v = rx * sinT * xy + ry * cosT
            val cx = s * u + halfSmallW + dxSmall
            val cy = s * v + halfSmallH + dySmall
            if (cx < 1f || cx >= FFT_W - 2f || cy < 1f || cy >= FFT_H - 2f) continue

            val warpedCurr = sampleBilinearFloat(currHpSmall, FFT_W, FFT_H, cx, cy)
            val rVal = sampleRefVal[idx]
            sampleErrors[errCount++] = abs(rVal - warpedCurr) / 255f
            dotProd += (rVal * warpedCurr).toDouble()
            refSq += (rVal * rVal).toDouble()
            currSq += (warpedCurr * warpedCurr).toDouble()
        }

        if (errCount < 100) {
            return GnFit(dxSmall, dySmall, dtheta, dscale, residualMad = 1f, ncc = 0f)
        }

        sampleErrors.sort(0, errCount)
        val keep = max(1, (errCount * 0.85f).toInt())
        var sum = 0f
        for (i in 0 until keep) {
            sum += sampleErrors[i]
        }
        val residualMad = sum / keep
        val ncc = (dotProd / (sqrt(refSq * currSq) + 1e-6)).toFloat()
        return GnFit(dxSmall, dySmall, dtheta, dscale, residualMad, ncc)
    }

    fun align(currLuma: ByteArray): AlignmentResult {
        if (!hasReference || currLuma.size < width * height) {
            return AlignmentResult(0f, 0f, 0f, 0f, 1f, 0f, valid = false)
        }

        val currMean = downsampleToSmall(currLuma, currSmall)
        val meanDelta = currMean - refMean
        computeHighPassSmall(currSmall, currHpSmall)

        var warmFit: GnFit? = null
        var warmConf = 0f
        if (hasLastValid) {
            val lc = cos(lastDtheta)
            val lsn = sin(lastDtheta)
            val ls = 1f + lastDscale
            val yx = scaleY / scaleX
            val xy = scaleX / scaleY
            for (y in 0 until FFT_H) {
                val ry = y - halfSmallH
                val rowOff = y * FFT_W
                for (x in 0 until FFT_W) {
                    val rx = x - halfSmallW
                    val cx = ls * (rx * lc - ry * lsn * yx) + halfSmallW + lastDxSmall
                    val cy = ls * (rx * lsn * xy + ry * lc) + halfSmallH + lastDySmall
                    preWarpedSmall[rowOff + x] =
                        if (cx < 1f || cx >= FFT_W - 2f || cy < 1f || cy >= FFT_H - 2f) {
                            0f
                        } else {
                            sampleBilinearFloat(currHpSmall, FFT_W, FFT_H, cx, cy)
                        }
                }
            }
            val localPeak = runPhaseCorrelation(preWarpedSmall, LOCAL_SHIFT_SMALL_X, LOCAL_SHIFT_SMALL_Y)
            warmConf = localPeak.confidence
            warmFit = refine4Dof(
                initDx = lastDxSmall + localPeak.shiftX,
                initDy = lastDySmall + localPeak.shiftY,
                initDt = lastDtheta,
                initDs = lastDscale
            )
        }

        val bestFit: GnFit
        val bestConf: Float
        val usedWarm: Boolean
        if (warmFit != null && warmFit.residualMad <= 0.045f && warmFit.ncc >= 0.50f) {
            bestFit = warmFit
            bestConf = warmConf
            usedWarm = true
        } else {
            val globalPeak = runPhaseCorrelation(currHpSmall, MAX_SHIFT_SMALL_X, MAX_SHIFT_SMALL_Y)
            val globalFit = refine4Dof(globalPeak.shiftX, globalPeak.shiftY, 0f, 0f)
            if (warmFit != null && warmFit.residualMad < globalFit.residualMad) {
                bestFit = warmFit
                bestConf = warmConf
                usedWarm = true
            } else {
                bestFit = globalFit
                bestConf = globalPeak.confidence
                usedWarm = false
            }
        }

        val dxFull = bestFit.dxSmall * scaleX
        val dyFull = bestFit.dySmall * scaleY
        val confOk = bestConf >= 4.0f || (usedWarm && bestFit.ncc >= 0.50f)
        val valid = confOk &&
            bestFit.residualMad <= 0.105f &&
            abs(dxFull) <= width * 0.28f &&
            abs(dyFull) <= height * 0.34f &&
            abs(bestFit.dscale) <= MAX_SCALE_DELTA

        if (valid && bestFit.residualMad <= 0.085f && bestFit.ncc >= 0.45f) {
            hasLastValid = true
            lastDxSmall = bestFit.dxSmall
            lastDySmall = bestFit.dySmall
            lastDtheta = bestFit.dtheta
            lastDscale = bestFit.dscale
        }

        val reportedConf = max(
            bestConf,
            if (usedWarm && bestFit.ncc >= 0.50f) bestFit.ncc * 25f else 0f
        )

        return AlignmentResult(
            dx = dxFull,
            dy = dyFull,
            dthetaRad = bestFit.dtheta,
            peakConfidence = reportedConf,
            residualMad = bestFit.residualMad,
            meanDelta = meanDelta,
            valid = valid,
            dscale = bestFit.dscale
        )
    }

    /**
     * Bilinearly warps `src` (full resolution) back into the reference keyframe coordinates
     * inside caller-owned `out`, compensating scale, rotation, shift, and equalizing brightness.
     */
    fun warpToReference(
        src: ByteArray,
        result: AlignmentResult,
        out: ByteArray
    ) {
        val total = width * height
        if (src.size < total || out.size < total) return
        val s = 1f + result.dscale
        val sCos = s * cos(result.dthetaRad)
        val sSin = s * sin(result.dthetaRad)
        val dx = result.dx
        val dy = result.dy
        val meanDelta = result.meanDelta
        val maxX = width - 1.001f
        val maxY = height - 1.001f

        for (y in 0 until height) {
            val ry = y - halfFullH
            val rowOff = y * width
            val baseX = -ry * sSin + halfFullW + dx
            val baseY = ry * sCos + halfFullH + dy
            for (x in 0 until width) {
                val rx = x - halfFullW
                val sx = (rx * sCos + baseX).coerceIn(0f, maxX)
                val sy = (rx * sSin + baseY).coerceIn(0f, maxY)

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

    private fun computeHighPassSmall(src: FloatArray, dst: FloatArray) {
        val stride = FFT_W + 1
        for (x in 0..FFT_W) {
            integralSmall[x] = 0.0
        }
        for (y in 1..FFT_H) {
            val intRow = y * stride
            val prevIntRow = (y - 1) * stride
            val srcRow = (y - 1) * FFT_W
            integralSmall[intRow] = 0.0
            var rowSum = 0.0
            for (x in 1..FFT_W) {
                rowSum += src[srcRow + x - 1].toDouble()
                integralSmall[intRow + x] = integralSmall[prevIntRow + x] + rowSum
            }
        }

        val r = HP_RADIUS_SMALL
        for (y in 0 until FFT_H) {
            val y0 = max(0, y - r)
            val y1 = min(FFT_H, y + r + 1)
            val row0 = y0 * stride
            val row1 = y1 * stride
            val dstRow = y * FFT_W
            for (x in 0 until FFT_W) {
                val x0 = max(0, x - r)
                val x1 = min(FFT_W, x + r + 1)
                val area = (x1 - x0) * (y1 - y0)
                val boxSum = integralSmall[row1 + x1] -
                    integralSmall[row0 + x1] -
                    integralSmall[row1 + x0] +
                    integralSmall[row0 + x0]
                val localMean = (boxSum / area).toFloat()
                dst[dstRow + x] = src[dstRow + x] - localMean
            }
        }
    }

    private fun solve4x4Symmetric(): Boolean {
        val n = 4
        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(gnMat[col * n + col])
            for (r in col + 1 until n) {
                val v = abs(gnMat[r * n + col])
                if (v > maxVal) {
                    maxVal = v
                    pivotRow = r
                }
            }
            if (maxVal < 1e-9) return false

            if (pivotRow != col) {
                for (c in col until n) {
                    val tmp = gnMat[col * n + c]
                    gnMat[col * n + c] = gnMat[pivotRow * n + c]
                    gnMat[pivotRow * n + c] = tmp
                }
                val tmpRhs = gnRhs[col]
                gnRhs[col] = gnRhs[pivotRow]
                gnRhs[pivotRow] = tmpRhs
            }

            val diag = gnMat[col * n + col]
            for (r in col + 1 until n) {
                val factor = gnMat[r * n + col] / diag
                if (factor == 0.0) continue
                for (c in col until n) {
                    gnMat[r * n + c] -= factor * gnMat[col * n + c]
                }
                gnRhs[r] -= factor * gnRhs[col]
            }
        }

        for (r in n - 1 downTo 0) {
            var sum = gnRhs[r]
            for (c in r + 1 until n) {
                sum -= gnMat[r * n + c] * gnSol[c]
            }
            val diag = gnMat[r * n + r]
            if (abs(diag) < 1e-9) return false
            gnSol[r] = (sum / diag).toFloat()
        }
        return true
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
