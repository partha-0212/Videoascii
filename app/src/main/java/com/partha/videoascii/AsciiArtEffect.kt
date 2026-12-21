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
 * GPU character renderer with a perceptual glyph codebook.
 *
 * Unlike a brightness ramp, each candidate glyph is represented by six
 * spatial ink-coverage measurements. A 5^6 lookup table chooses the glyph
 * whose spatial structure best matches the source cell. The font atlas and
 * lookup table are built once per export; every video frame stays on the GPU.
 */
@UnstableApi
class AsciiArtEffect(
    private val columns: Int,
    private val colored: Boolean,
    private val blackPoint: Float,
    private val whitePoint: Float,
    private val expectedDisplayAspect: Float,
    private val renderMode: Int
) : GlEffect {

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram {
        return AsciiShaderProgram(
            context,
            columns.coerceIn(48, 900),
            colored,
            blackPoint.coerceIn(0f, 0.90f),
            whitePoint.coerceIn(0.10f, 1f),
            expectedDisplayAspect,
            renderMode.coerceIn(0, 2),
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
        private val expectedDisplayAspect: Float,
        private val renderMode: Int,
        useHdr: Boolean
    ) : BaseGlShaderProgram(useHdr, 1) {

        companion object {
            private const val GLYPH_WIDTH = 56
            private const val GLYPH_HEIGHT = 96
            private const val GLYPH_ASPECT = GLYPH_WIDTH.toFloat() / GLYPH_HEIGHT.toFloat()
            private const val ATLAS_COLUMNS = 8

            // Include ordinary tonal glyphs and directional/structural symbols.
            // The characters are re-sorted by measured ink coverage before atlas upload.
            private const val GLYPH_CANDIDATES =
                " .,:;!|'\u0060'-_^/\\\\()[]{}<>+xXTLiIlrtfvczunohbdpqwmO0Q#%&@$"
        }

        private data class AtlasResources(
            val glyphTexture: Int,
            val lookupTexture: Int,
            val glyphCount: Int,
            val atlasColumns: Int,
            val atlasRows: Int
        )

        private val program: GlProgram
        private val resources: AtlasResources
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

            resources = createAtlasResources()
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val geometry = RendererGeometry.resolve(
                inputWidth,
                inputHeight,
                expectedDisplayAspect,
                columns,
                GLYPH_WIDTH,
                GLYPH_HEIGHT
            )
            try {
                program.setFloatUniform("uCellColumns", geometry.columns.toFloat())
                program.setFloatUniform("uCellRows", geometry.rows.toFloat())
                program.setFloatUniform(
                    "uRotateGridForDisplay",
                    if (geometry.rotateGridForDisplay) 1f else 0f
                )
                program.setFloatUniform("uCharCount", resources.glyphCount.toFloat())
                program.setFloatUniform("uAtlasColumns", resources.atlasColumns.toFloat())
                program.setFloatUniform("uAtlasRows", resources.atlasRows.toFloat())
                program.setFloatUniform("uColorMode", colorMode)
                program.setFloatUniform("uBlackPoint", blackPoint)
                program.setFloatUniform("uWhitePoint", max(blackPoint + 0.08f, whitePoint))
                program.setFloatUniform("uMode", renderMode.toFloat())
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }
            // Keep Media3's actual frame geometry. The shader internally derives
            // its character grid in display space when the input buffer is rotated.
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                program.use()
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                program.setSamplerTexIdUniform("uGlyphAtlas", resources.glyphTexture, 1)
                program.setSamplerTexIdUniform("uFeatureLut", resources.lookupTexture, 2)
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
                GLES20.glDeleteTextures(
                    2,
                    intArrayOf(resources.glyphTexture, resources.lookupTexture),
                    0
                )
            }
        }

        /**
         * Rasterizes glyphs once, computes each glyph's 3×2 ink signature,
         * sorts the atlas by global density (for the classic fallback mode),
         * then builds a compact nearest-glyph lookup texture.
         */
        private fun createAtlasResources(): AtlasResources {
            val candidates = GLYPH_CANDIDATES.toList().distinct()
            val candidateColumns = ATLAS_COLUMNS
            val candidateRows = (candidates.size + candidateColumns - 1) / candidateColumns
            val candidateBitmap = Bitmap.createBitmap(
                candidateColumns * GLYPH_WIDTH,
                candidateRows * GLYPH_HEIGHT,
                Bitmap.Config.ARGB_8888
            )
            candidateBitmap.eraseColor(Color.TRANSPARENT)

            val paint = createGlyphPaint()
            val metrics = paint.fontMetrics
            val baseline = GLYPH_HEIGHT / 2f - (metrics.ascent + metrics.descent) / 2f
            val canvas = Canvas(candidateBitmap)

            candidates.forEachIndexed { index, character ->
                val tileX = index % candidateColumns
                val tileY = index / candidateColumns
                val centerX = tileX * GLYPH_WIDTH + GLYPH_WIDTH / 2f
                canvas.drawText(
                    character.toString(),
                    centerX,
                    tileY * GLYPH_HEIGHT + baseline,
                    paint
                )
            }

            val pixels = IntArray(candidateBitmap.width * candidateBitmap.height)
            candidateBitmap.getPixels(
                pixels,
                0,
                candidateBitmap.width,
                0,
                0,
                candidateBitmap.width,
                candidateBitmap.height
            )

            data class Glyph(
                val character: Char,
                val features: FloatArray,
                val density: Float
            )

            val glyphs = candidates.mapIndexed { index, character ->
                val tileX = (index % candidateColumns) * GLYPH_WIDTH
                val tileY = (index / candidateColumns) * GLYPH_HEIGHT
                val features = measureSixRegionShape(
                    pixels,
                    candidateBitmap.width,
                    tileX,
                    tileY
                )
                Glyph(
                    character = character,
                    features = features,
                    density = features.average().toFloat()
                )
            }.sortedBy { it.density }

            candidateBitmap.recycle()

            // Normalize every shape dimension independently. A glyph's stem
            // or ascender can occupy only a small fraction of its sampling patch;
            // per-dimension normalization prevents those informative features
            // from being drowned out by the most ink-heavy region.
            val maxByDimension = FloatArray(ShapeCodebook.DIMENSIONS) { dimension ->
                glyphs.maxOf { it.features[dimension] }.coerceAtLeast(0.015f)
            }
            val normalizedFeatures = glyphs.map { glyph ->
                FloatArray(ShapeCodebook.DIMENSIONS) { dimension ->
                    (glyph.features[dimension] / maxByDimension[dimension]).coerceIn(0f, 1f)
                }
            }
            val lookupBytes = ShapeCodebook.buildLookup(normalizedFeatures)
            val atlasRows = (glyphs.size + ATLAS_COLUMNS - 1) / ATLAS_COLUMNS
            val atlasBitmap = Bitmap.createBitmap(
                ATLAS_COLUMNS * GLYPH_WIDTH,
                atlasRows * GLYPH_HEIGHT,
                Bitmap.Config.ARGB_8888
            )
            atlasBitmap.eraseColor(Color.TRANSPARENT)
            val atlasCanvas = Canvas(atlasBitmap)

            glyphs.forEachIndexed { index, glyph ->
                val tileX = index % ATLAS_COLUMNS
                val tileY = index / ATLAS_COLUMNS
                atlasCanvas.drawText(
                    glyph.character.toString(),
                    tileX * GLYPH_WIDTH + GLYPH_WIDTH / 2f,
                    tileY * GLYPH_HEIGHT + baseline,
                    paint
                )
            }

            val glyphTexture = uploadBitmapTexture(atlasBitmap)
            atlasBitmap.recycle()
            val lookupTexture = uploadLookupTexture(lookupBytes)

            return AtlasResources(
                glyphTexture = glyphTexture,
                lookupTexture = lookupTexture,
                glyphCount = glyphs.size,
                atlasColumns = ATLAS_COLUMNS,
                atlasRows = atlasRows
            )
        }

        private fun measureSixRegionShape(
            pixels: IntArray,
            bitmapWidth: Int,
            tileX: Int,
            tileY: Int
        ): FloatArray {
            val result = FloatArray(ShapeCodebook.DIMENSIONS)
            val xCenters = intArrayOf(
                (GLYPH_WIDTH * 0.22f).roundToInt(),
                (GLYPH_WIDTH * 0.50f).roundToInt(),
                (GLYPH_WIDTH * 0.78f).roundToInt()
            )
            val yCenters = intArrayOf(
                (GLYPH_HEIGHT * 0.32f).roundToInt(),
                (GLYPH_HEIGHT * 0.68f).roundToInt()
            )
            val radiusX = 7
            val radiusY = 11

            var region = 0
            for (yCenter in yCenters) {
                for (xCenter in xCenters) {
                    var alphaSum = 0L
                    var count = 0
                    for (dy in -radiusY..radiusY) {
                        val y = (yCenter + dy).coerceIn(0, GLYPH_HEIGHT - 1)
                        for (dx in -radiusX..radiusX) {
                            val x = (xCenter + dx).coerceIn(0, GLYPH_WIDTH - 1)
                            val offset = (tileY + y) * bitmapWidth + tileX + x
                            alphaSum += Color.alpha(pixels[offset])
                            count++
                        }
                    }
                    result[region++] = alphaSum.toFloat() / (count * 255f)
                }
            }
            return result
        }

        private fun uploadBitmapTexture(bitmap: Bitmap): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val textureId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            val glError = GLES20.glGetError()
            if (glError != GLES20.GL_NO_ERROR) {
                GLES20.glDeleteTextures(1, ids, 0)
                throw VideoFrameProcessingException(
                    IllegalStateException("Glyph atlas upload failed: GL error $glError")
                )
            }
            return textureId
        }

        private fun uploadLookupTexture(bytes: ByteArray): Int {
            val buffer = java.nio.ByteBuffer.allocateDirect(bytes.size)
            buffer.put(bytes)
            buffer.position(0)

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val textureId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_NEAREST
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_NEAREST
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_LUMINANCE,
                ShapeCodebook.TEXTURE_SIDE,
                ShapeCodebook.TEXTURE_SIDE,
                0,
                GLES20.GL_LUMINANCE,
                GLES20.GL_UNSIGNED_BYTE,
                buffer
            )
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

            val glError = GLES20.glGetError()
            if (glError != GLES20.GL_NO_ERROR) {
                GLES20.glDeleteTextures(1, ids, 0)
                throw VideoFrameProcessingException(
                    IllegalStateException("Glyph lookup texture upload failed: GL error $glError")
                )
            }
            return textureId
        }

        private fun createGlyphPaint(): Paint {
            return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = Color.WHITE
                textSize = 76f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                style = Paint.Style.FILL
            }
        }
    }
}
