package com.liveratti.digausted.transcription

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The decoder's output rate (Android's Opus decoder gives 48 kHz) down to the 16 kHz the speech
 * gate and the recognizer take. 48 → 16 kHz is the case that matters: a windowed-sinc low-pass
 * at 7.2 kHz, then every third sample. Any other rate falls back to linear interpolation.
 */
object Resampler {
    private const val TAPS = 63

    private val lowPass: FloatArray by lazy {
        val cutoff = 7_200.0 / 48_000.0
        val mid = (TAPS - 1) / 2
        val h = DoubleArray(TAPS) { n ->
            val k = n - mid
            val sinc = if (k == 0) 2 * cutoff else sin(2 * PI * cutoff * k) / (PI * k)
            val blackman = 0.42 - 0.5 * cos(2 * PI * n / (TAPS - 1)) + 0.08 * cos(4 * PI * n / (TAPS - 1))
            sinc * blackman
        }
        val sum = h.sum()
        FloatArray(TAPS) { (h[it] / sum).toFloat() }
    }

    fun to16k(input: FloatArray, rate: Int): FloatArray = when (rate) {
        16_000 -> input
        48_000 -> decimate3(input)
        else -> linear(input, rate, 16_000)
    }

    private fun decimate3(x: FloatArray): FloatArray {
        val h = lowPass
        val mid = (TAPS - 1) / 2
        return FloatArray(x.size / 3) { i ->
            val center = i * 3
            var acc = 0f
            for (t in 0 until TAPS) {
                val j = center + t - mid
                if (j >= 0 && j < x.size) acc += h[t] * x[j]
            }
            acc
        }
    }

    private fun linear(x: FloatArray, from: Int, to: Int): FloatArray {
        if (x.isEmpty()) return x
        val n = (x.size.toLong() * to / from).toInt()
        return FloatArray(n) { i ->
            val pos = i.toDouble() * from / to
            val k = pos.toInt().coerceAtMost(x.size - 1)
            val frac = (pos - k).toFloat()
            val next = x[(k + 1).coerceAtMost(x.size - 1)]
            x[k] + (next - x[k]) * frac
        }
    }
}
