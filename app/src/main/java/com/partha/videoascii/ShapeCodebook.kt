package com.partha.videoascii

import kotlin.math.roundToInt

/**
 * Six-dimensional glyph matcher.
 *
 * Each glyph is represented by the average ink coverage in six regions
 * (three columns by two rows). A compact 5^6 lookup table maps a quantized
 * source-cell signature to its closest glyph. The table is generated once
 * when the renderer is created, not per video frame.
 */
internal object ShapeCodebook {
    const val DIMENSIONS = 6
    const val LEVELS = 5
    const val ENTRY_COUNT = 15_625 // 5^6
    const val TEXTURE_SIDE = 125   // 125 * 125 = 15,625

    fun encode(features: FloatArray): Int {
        require(features.size == DIMENSIONS)
        var code = 0
        for (feature in features) {
            val level = (feature.coerceIn(0f, 1f) * (LEVELS - 1))
                .roundToInt().coerceIn(0, LEVELS - 1)
            code = code * LEVELS + level
        }
        return code
    }

    fun decode(code: Int): IntArray {
        require(code in 0 until ENTRY_COUNT)
        var value = code
        val result = IntArray(DIMENSIONS)
        for (i in DIMENSIONS - 1 downTo 0) {
            result[i] = value % LEVELS
            value /= LEVELS
        }
        return result
    }

    /**
     * Returns one byte per codebook entry. Its unsigned value maps linearly
     * to a glyph index in [0, glyphFeatures.lastIndex].
     */
    fun buildLookup(glyphFeatures: List<FloatArray>): ByteArray {
        require(glyphFeatures.isNotEmpty())
        require(glyphFeatures.all { it.size == DIMENSIONS })

        val result = ByteArray(ENTRY_COUNT)
        val target = FloatArray(DIMENSIONS)

        for (code in 0 until ENTRY_COUNT) {
            val quantized = decode(code)
            for (d in 0 until DIMENSIONS) {
                target[d] = quantized[d].toFloat() / (LEVELS - 1)
            }

            var bestIndex = 0
            var bestDistance = Float.POSITIVE_INFINITY

            for (glyphIndex in glyphFeatures.indices) {
                val glyph = glyphFeatures[glyphIndex]
                var distance = 0f
                for (d in 0 until DIMENSIONS) {
                    val delta = target[d] - glyph[d]
                    // Weight outer regions slightly more: they carry useful
                    // information about diagonal strokes and glyph silhouette.
                    val weight = if (d == 1 || d == 4) 0.90f else 1.10f
                    distance += weight * delta * delta
                }

                // A tiny density regularizer resolves near-ties consistently.
                val targetMean = target.average().toFloat()
                val glyphMean = glyph.average().toFloat()
                val meanDelta = targetMean - glyphMean
                distance += 0.08f * meanDelta * meanDelta

                if (distance < bestDistance) {
                    bestDistance = distance
                    bestIndex = glyphIndex
                }
            }

            val encoded = if (glyphFeatures.size == 1) {
                0
            } else {
                (bestIndex * 255f / (glyphFeatures.size - 1)).roundToInt()
            }
            result[code] = encoded.toByte()
        }
        return result
    }
}
