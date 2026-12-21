package com.partha.videoascii

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Resolves the character grid against the display aspect ratio rather than
 * assuming the decoder's buffer orientation is the final playback orientation.
 *
 * Media3 may rotate portrait frames before sending them to a landscape encoder
 * and add rotation metadata to the MP4. This helper detects that 90-degree
 * geometry change and keeps the glyph grid upright in display space.
 */
internal data class RendererGeometry(
    val rotateGridForDisplay: Boolean,
    val displayWidth: Int,
    val displayHeight: Int,
    val columns: Int,
    val rows: Int
) {
    companion object {
        fun resolve(
            inputWidth: Int,
            inputHeight: Int,
            expectedDisplayAspect: Float,
            columns: Int,
            glyphWidth: Int,
            glyphHeight: Int
        ): RendererGeometry {
            require(inputWidth > 0 && inputHeight > 0)
            require(columns > 0 && glyphWidth > 0 && glyphHeight > 0)

            val expected = expectedDisplayAspect
                .takeIf { it.isFinite() && it > 0f } ?: inputWidth.toFloat() / inputHeight
            val directAspect = inputWidth.toFloat() / inputHeight
            val rotatedAspect = inputHeight.toFloat() / inputWidth

            // Compare in log space so 16:9 and 9:16 are treated symmetrically.
            val directError = abs(kotlin.math.ln(directAspect / expected))
            val rotatedError = abs(kotlin.math.ln(rotatedAspect / expected))
            val rotate = rotatedError + 0.035f < directError

            val displayWidth = if (rotate) inputHeight else inputWidth
            val displayHeight = if (rotate) inputWidth else inputHeight
            val rows = max(
                1,
                (displayHeight.toFloat() / displayWidth * columns *
                    glyphWidth.toFloat() / glyphHeight).roundToInt()
            )

            return RendererGeometry(
                rotateGridForDisplay = rotate,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                columns = columns,
                rows = rows
            )
        }
    }
}
