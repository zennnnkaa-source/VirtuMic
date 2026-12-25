package com.indidevs.virtumic.voice.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Formant shifter by LPC pole warping (source-filter model).
 *
 * Each hop: LPC analysis of the recent input gives A(z). The residual e = A(z)x is computed
 * with A(z). Synthesis uses A'(z), where every pole angle is scaled by [ratio]. The residual (pitch,
 * timing) is untouched, so the pitch stays the same and only the vocal-tract resonances move.
 *
 * Coefficients are ramped linearly across each hop. The same ramp is used for analysis and synthesis,
 * so with ratio == 1 the output equals the input exactly.
 *
 * Cost is O(order) per sample plus one root-finding per hop, so it fits a phone CPU.
 * Mono only. [process] may be called with the same array for input and output.
 */
internal class LpcFormantShifter(
    private val order: Int = 16,
    private val hop: Int = 480,
    private val winLen: Int = 1024
) {
    /** Multiplier applied to every pole angle. 1.0 leaves formants where they are. */
    var ratio: Double = 1.0

    private val window = DoubleArray(winLen) { 0.5 - 0.5 * cos(2.0 * PI * it / (winLen - 1)) }
    private val anaRing = FloatArray(winLen)
    private var anaPos = 0
    private val pastX = FloatArray(order)
    private val pastY = FloatArray(order)

    private val aCur = FloatArray(order + 1)
    private val aStep = FloatArray(order + 1)
    private val bCur = FloatArray(order + 1)
    private val bStep = FloatArray(order + 1)
    private val aTarget = FloatArray(order + 1)
    private val bTarget = FloatArray(order + 1)

    // Synthesis gain keeps the output level close to the input when the poles move.
    private var gainCur = 1f
    private var gainStep = 0f
    private var gainTarget = 1f

    private var hopCounter = 0

    fun reset() {
        anaRing.fill(0f)
        anaPos = 0
        pastX.fill(0f)
        pastY.fill(0f)
        aCur.fill(0f); aStep.fill(0f); aTarget.fill(0f)
        bCur.fill(0f); bStep.fill(0f); bTarget.fill(0f)
        gainCur = 1f
        gainStep = 0f
        gainTarget = 1f
        hopCounter = 0
    }

    fun process(input: FloatArray, output: FloatArray, n: Int) {
        for (i in 0 until n) {
            val x = input[i]

            var e = x
            for (k in 1..order) e += aCur[k] * pastX[k - 1]

            var y = gainCur * e
            for (k in 1..order) y -= bCur[k] * pastY[k - 1]

            if (!y.isFinite() || abs(y) > SAFE_LIMIT) {
                // Fail safe: an unstable frame is silenced and the filter state is cleared.
                y = 0f
                pastY.fill(0f)
            }

            System.arraycopy(pastX, 0, pastX, 1, order - 1)
            pastX[0] = x
            System.arraycopy(pastY, 0, pastY, 1, order - 1)
            pastY[0] = y

            for (k in 1..order) {
                aCur[k] += aStep[k]
                bCur[k] += bStep[k]
            }
            gainCur += gainStep

            anaRing[anaPos] = x
            anaPos = (anaPos + 1) % winLen
            hopCounter++
            if (hopCounter >= hop) {
                hopCounter = 0
                updateTargets()
            }

            output[i] = y
        }
    }

    private fun updateTargets() {
        val frame = DoubleArray(winLen)
        for (i in 0 until winLen) {
            frame[i] = anaRing[(anaPos + i) % winLen] * window[i]
        }

        val r = DoubleArray(order + 1)
        for (lag in 0..order) {
            var acc = 0.0
            for (i in 0 until winLen - lag) acc += frame[i] * frame[i + lag]
            r[lag] = acc
        }

        if (r[0] < SILENCE_ENERGY) {
            setTargets(DoubleArray(order + 1).also { it[0] = 1.0 }, warp = 1.0)
            return
        }
        r[0] *= 1.0001 // white-noise correction keeps the Levinson recursion well conditioned
        val a = levinson(r)
        setTargets(a, warp = ratio)
    }

    private fun setTargets(a: DoubleArray, warp: Double) {
        for (k in 1..order) aTarget[k] = a[k].toFloat()

        var b: DoubleArray = a
        if (warp != 1.0) {
            warpPoles(a, warp)?.let { b = it }
        }
        for (k in 1..order) bTarget[k] = b[k].toFloat()

        gainTarget = if (b === a) {
            1f
        } else {
            val eA = impulseEnergy(a)
            val eB = impulseEnergy(b)
            if (eB > 1e-12) sqrt(eA / eB).toFloat() else 1f
        }

        val inv = 1f / hop
        for (k in 1..order) {
            aStep[k] = (aTarget[k] - aCur[k]) * inv
            bStep[k] = (bTarget[k] - bCur[k]) * inv
        }
        gainStep = (gainTarget - gainCur) * inv
    }

    /** Energy of the impulse response of 1/A(z). Equal energy means equal output level for white excitation. */
    private fun impulseEnergy(a: DoubleArray): Double {
        val h = DoubleArray(IR_LEN)
        var energy = 0.0
        for (n in 0 until IR_LEN) {
            var v = if (n == 0) 1.0 else 0.0
            for (k in 1..order) {
                if (n - k < 0) break
                v -= a[k] * h[n - k]
            }
            h[n] = v
            energy += v * v
        }
        return energy
    }

    /**
     * Returns the warped A'(z) coefficients (index 0 is 1), or null if root finding failed.
     * Poles of 1/A(z) are the roots of P(z) = sum a[m] z^(p-m).
     */
    private fun warpPoles(a: DoubleArray, warp: Double): DoubleArray? {
        val roots = findRoots(a) ?: return null
        val wr = DoubleArray(order)
        val wi = DoubleArray(order)
        for (i in 0 until order) {
            val radius = sqrt(roots.re[i] * roots.re[i] + roots.im[i] * roots.im[i])
            if (radius >= 1.0) return null
            val theta = atan2(roots.im[i], roots.re[i])
            val newTheta = kotlin.math.sign(theta) * minOf(abs(theta) * warp, PI - MAX_EDGE)
            wr[i] = radius * cos(newTheta)
            wi[i] = radius * sin(newTheta)
        }

        // Rebuild the monic polynomial from the warped roots.
        var cr = DoubleArray(order + 1)
        var ci = DoubleArray(order + 1)
        cr[0] = 1.0
        for (root in 0 until order) {
            val zr = wr[root]
            val zi = wi[root]
            val deg = root
            val nr = DoubleArray(order + 1)
            val ni = DoubleArray(order + 1)
            for (m in 0..deg + 1) {
                var vr = if (m <= deg) cr[m] else 0.0
                var vi = if (m <= deg) ci[m] else 0.0
                if (m >= 1) {
                    // subtract z_root * c[m-1]
                    val pr = cr[m - 1]
                    val pi = ci[m - 1]
                    vr -= zr * pr - zi * pi
                    vi -= zr * pi + zi * pr
                }
                nr[m] = vr
                ni[m] = vi
            }
            cr = nr
            ci = ni
        }

        val out = DoubleArray(order + 1)
        out[0] = 1.0
        for (k in 1..order) {
            if (!cr[k].isFinite()) return null
            out[k] = cr[k]
        }
        return out
    }

    private class Roots(val re: DoubleArray, val im: DoubleArray)

    /** Durand-Kerner root finder for the monic polynomial with coefficients a[0..order]. */
    private fun findRoots(a: DoubleArray): Roots? {
        val n = order
        val zr = DoubleArray(n)
        val zi = DoubleArray(n)
        var pr = 1.0
        var pi = 0.0
        for (i in 0 until n) {
            zr[i] = pr
            zi[i] = pi
            val nr = pr * 0.4 - pi * 0.9
            val ni = pr * 0.9 + pi * 0.4
            pr = nr
            pi = ni
        }

        for (iter in 0 until MAX_ITER) {
            var maxStep = 0.0
            for (i in 0 until n) {
                // P(z_i) by Horner
                var vr = a[0]
                var vi = 0.0
                for (m in 1..n) {
                    val tr = vr * zr[i] - vi * zi[i] + a[m]
                    val ti = vr * zi[i] + vi * zr[i]
                    vr = tr
                    vi = ti
                }
                // denominator: product of (z_i - z_j), j != i
                var dr = 1.0
                var di = 0.0
                for (j in 0 until n) {
                    if (j == i) continue
                    val ur = zr[i] - zr[j]
                    val ui = zi[i] - zi[j]
                    val tr = dr * ur - di * ui
                    val ti = dr * ui + di * ur
                    dr = tr
                    di = ti
                }
                val den = dr * dr + di * di
                if (den == 0.0) return null
                // delta = P / den, computed as P * conj(den) / |den|^2
                val qr = (vr * dr + vi * di) / den
                val qi = (vi * dr - vr * di) / den
                zr[i] -= qr
                zi[i] -= qi
                val step = sqrt(qr * qr + qi * qi)
                if (step > maxStep) maxStep = step
            }
            if (maxStep < ROOT_TOL) {
                return Roots(zr, zi)
            }
        }
        return null
    }

    private fun levinson(r: DoubleArray): DoubleArray {
        val a = DoubleArray(order + 1)
        a[0] = 1.0
        var err = r[0]
        if (err <= 0.0) return a
        for (i in 1..order) {
            var acc = r[i]
            for (j in 1 until i) acc += a[j] * r[i - j]
            val k = -acc / err
            val prev = a.copyOf()
            for (j in 1 until i) a[j] = prev[j] + k * prev[i - j]
            a[i] = k
            err *= (1.0 - k * k)
            if (err <= 0.0) break
        }
        return a
    }

    private companion object {
        const val SAFE_LIMIT = 4f
        const val IR_LEN = 768
        const val SILENCE_ENERGY = 1e-7
        const val MAX_EDGE = 0.02
        const val MAX_ITER = 300
        const val ROOT_TOL = 1e-11
    }
}
