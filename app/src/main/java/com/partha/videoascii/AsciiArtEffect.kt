package com.partha.videoascii

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Character renderer for every frame in a video.
 *
 * Glyphs are measured with the actual Android monospace font and sorted by
 * measured ink coverage. That prevents the old hand-written ramp from jumping
 * between characters with very different visual densities.
 *
 * Only one small glyph atlas is a Bitmap. Video frames remain GPU textures;
 * no full-resolution Bitmap is allocated per frame.
 */
@UnstableApi
class AsciiArtEffect(
    private val columns: Int,
    private val colored: Boolean,
    private val blackPoint: Float,
    private val whitePoint: Float
) : GlEffect {

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram {
        return AsciiShaderProgram(
            context,
            columns.coerceIn(48, 900),
            colored,
            blackPoint.coerceIn(0f, 0.90f),
            whitePoint.coerceIn(0.10f, 1f),
            useHdr
        )
    }

    @UnstableApi
    private class AsciiShaderProgram(
        context: Context,
        private val columns: Int,
        colored: Boolean,
        private val blackPoint: Float,
        private val whitePoint: Float,
        useHdr: Boolean
    ) : BaseGlShaderProgram(useHdr, 1) {

        companion object {
            private const val GLYPH_WIDTH = 52
            private const val GLYPH_HEIGHT = 96
            private const val GLYPH_ASPECT = GLYPH_WIDTH.toFloat() / GLYPH_HEIGHT.toFloat()

            // A broad set of printable ASCII glyphs. We select 32 evenly spaced
            // density levels after measuring their actual raster coverage.
            private const val GLYPH_CANDIDATES =
                " .'-,:;!|iIl/()[]{}?+_=~<>rctvxyzsJfnuoahkbdpqmwOQ0Z#%&@$"
            private const val GLYPH_LEVELS = 32
        }

        private val program: GlProgram
        private val atlasTextureId: Int
        private val glyphCount: Int
        private val colorMode = if (colored) 1f else 0f

        init {
            program = try {
                GlProgram(
                    context,
                    R.raw.vertex_shader_ascii_es2,
                    R.raw.fragment_shader_ascii_es2
                )
            } catch (error: IOException) {
                throw VideoFrameProcessingException(error)
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }

            program.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
            val identity = GlUtil.create4x4IdentityMatrix()
            program.setFloatsUniform("uTransformationMatrix", identity)
            program.setFloatsUniform("uTexTransformationMatrix", identity)

            val atlas = createGlyphAtlasTexture()
            atlasTextureId = atlas.first
            glyphCount = atlas.second
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            // Character cell aspect ratio is the atlas cell's physical ratio.
            // This keeps the rendered image geometry proportional to the source.
            val rows = max(
                1,
                (inputHeight.toFloat() / inputWidth.toFloat() * columns * GLYPH_ASPECT)
                    .roundToInt()
            )
            try {
                program.setFloatUniform("uCellColumns", columns.toFloat())
                program.setFloatUniform("uCellRows", rows.toFloat())
                program.setFloatUniform("uCharCount", glyphCount.toFloat())
                program.setFloatUniform("uColorMode", colorMode)
                program.setFloatUniform("uBlackPoint", blackPoint)
                program.setFloatUniform("uWhitePoint", max(blackPoint + 0.08f, whitePoint))
                program.setFloatUniform("uGamma", 0.92f)
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                program.use()
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                program.setSamplerTexIdUniform("uGlyphAtlas", atlasTextureId, 1)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                val glError = GLES20.glGetError()
                if (glError != GLES20.GL_NO_ERROR) {
                    throw GlUtil.GlException("ASCII shader draw failed: GL error $glError")
                }
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                program.delete()
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            } finally {
                GLES20.glDeleteTextures(1, intArrayOf(atlasTextureId), 0)
            }
        }

        /**
         * Creates a compact texture atlas whose glyphs are sorted from least to
         * most ink. The shader can therefore map normalized luminance linearly
         * to a visually monotonic character ramp.
         */
        private fun createGlyphAtlasTexture(): Pair<Int, Int> {
            val candidates = GLYPH_CANDIDATES.toList().distinct()
            val measurement = Bitmap.createBitmap(
                GLYPH_WIDTH * candidates.size,
                GLYPH_HEIGHT,
                Bitmap.Config.ARGB_8888
            )
            measurement.eraseColor(Color.TRANSPARENT)
            val measurementCanvas = Canvas(measurement)
            val paint = createGlyphPaint()
            val metrics = paint.fontMetrics
            val baseline = GLYPH_HEIGHT / 2f - (metrics.ascent + metrics.descent) / 2f

            candidates.forEachIndexed { index, character ->
                val centerX = (index + 0.5f) * GLYPH_WIDTH
                measurementCanvas.drawText(character.toString(), centerX, baseline, paint)
            }

            val pixels = IntArray(measurement.width * measurement.height)
            measurement.getPixels(
                pixels, 0, measurement.width,
                0, 0, measurement.width, measurement.height
            )

            val densities = candidates.mapIndexed { index, character ->
                var alphaSum = 0L
                val xStart = index * GLYPH_WIDTH
                for (y in 0 until GLYPH_HEIGHT) {
                    val row = y * measurement.width
                    for (x in 0 until GLYPH_WIDTH) {
                        alphaSum += Color.alpha(pixels[row + xStart + x])
                    }
                }
                character to alphaSum.toDouble() /
                    (GLYPH_WIDTH.toDouble() * GLYPH_HEIGHT.toDouble() * 255.0)
            }.sortedBy { it.second }

            measurement.recycle()

            val selected = if (densities.size <= GLYPH_LEVELS) {
                densities.map { it.first }
            } else {
                (0 until GLYPH_LEVELS).map { level ->
                    val index = (level.toFloat() * (densities.size - 1) /
                        (GLYPH_LEVELS - 1)).roundToInt()
                    densities[index].first
                }
            }
            val sortedGlyphs = selected.joinToString(separator = "")

            val atlas = Bitmap.createBitmap(
                GLYPH_WIDTH * sortedGlyphs.length,
                GLYPH_HEIGHT,
                Bitmap.Config.ARGB_8888
            )
            atlas.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(atlas)
            selected.forEachIndexed { index, character ->
                val centerX = (index + 0.5f) * GLYPH_WIDTH
                canvas.drawText(character.toString(), centerX, baseline, paint)
            }

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val textureId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
            )
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, atlas, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            atlas.recycle()

            val glError = GLES20.glGetError()
            if (glError != GLES20.GL_NO_ERROR) {
                GLES20.glDeleteTextures(1, ids, 0)
                throw VideoFrameProcessingException(
                    IllegalStateException("Could not create glyph atlas texture: GL error $glError")
                )
            }
            return textureId to sortedGlyphs.length
        }

        private fun createGlyphPaint(): Paint {
            return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = Color.WHITE
                textSize = 78f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                style = Paint.Style.FILL
            }
        }
    }
}
