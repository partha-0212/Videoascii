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
 * Two-pass, GPU-accelerated character renderer.
 *
 * Pass 1 runs at character-grid resolution. It samples six spatial regions,
 * optionally compares external context, and uses a compact 5^6 nearest-glyph
 * lookup texture to select one glyph per cell.
 *
 * Pass 2 expands the selected glyphs over the full-resolution output. It never
 * repeats the expensive six-dimensional match for every output pixel.
 *
 * The only CPU bitmap work is the one-time rasterization of a small glyph atlas.
 * Decoded video frames remain textures from input to final output.
 */
@UnstableApi
class AsciiArtEffect(
    private val columns: Int,
    private val colored: Boolean,
    private val blackPoint: Float,
    private val whitePoint: Float,
    private val expectedDisplayAspect: Float,
    private val renderMode: Int,
    private val temporalStabilization: Boolean
) : GlEffect {

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram {
        return AsciiShaderProgram(
            context = context,
            columns = columns.coerceIn(48, 900),
            colored = colored,
            blackPoint = blackPoint.coerceIn(0f, 0.90f),
            whitePoint = whitePoint.coerceIn(0.10f, 1f),
            expectedDisplayAspect = expectedDisplayAspect,
            renderMode = renderMode.coerceIn(0, 2),
            temporalStabilization = temporalStabilization,
            useHdr = useHdr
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
        private val temporalStabilization: Boolean,
        useHdr: Boolean
    ) : BaseGlShaderProgram(useHdr, 1) {

        companion object {
            private const val GLYPH_WIDTH = 56
            private const val GLYPH_HEIGHT = 96
            private const val ATLAS_COLUMNS = 8

            // All 95 printable ASCII characters; the codebook measures their
            // actual runtime font raster rather than assuming a fixed density order.
            private val GLYPH_CANDIDATES = (32..126).map { it.toChar() }
        }

        private data class AtlasResources(
            val glyphTexture: Int,
            val lookupTexture: Int,
            val glyphCount: Int,
            val atlasColumns: Int,
            val atlasRows: Int
        )

        private val analysisProgram: GlProgram
        private val renderProgram: GlProgram
        private val resources: AtlasResources
        private val colorMode = if (colored) 1f else 0f

        private var glyphIndexTexture = 0
        private var previousStateTexture = 0
        private var glyphIndexFramebuffer = 0
        private var hasPreviousFrame = false
        private var lastPresentationTimeUs = Long.MIN_VALUE
        private var gridWidth = 0
        private var gridHeight = 0
        private var indexTargetWidth = 0
        private var indexTargetHeight = 0
        private var rotateGridForDisplay = false

        init {
            try {
                analysisProgram = GlProgram(
                    context,
                    R.raw.vertex_shader_ascii_es2,
                    R.raw.fragment_shader_ascii_analyze_es2
                )
                renderProgram = GlProgram(
                    context,
                    R.raw.vertex_shader_ascii_es2,
                    R.raw.fragment_shader_ascii_render_es2
                )
            } catch (error: IOException) {
                throw VideoFrameProcessingException(error)
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }

            configureFullscreenQuad(analysisProgram)
            configureFullscreenQuad(renderProgram)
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
            gridWidth = geometry.columns
            gridHeight = geometry.rows
            rotateGridForDisplay = geometry.rotateGridForDisplay

            ensureGlyphIndexTarget(gridWidth, gridHeight)

            try {
                // Analysis pass: one fragment per character cell.
                analysisProgram.setFloatUniform("uCellColumns", gridWidth.toFloat())
                analysisProgram.setFloatUniform("uCellRows", gridHeight.toFloat())
                analysisProgram.setFloatUniform("uCharCount", resources.glyphCount.toFloat())
                analysisProgram.setFloatUniform(
                    "uRotateGridForDisplay",
                    if (rotateGridForDisplay) 1f else 0f
                )
                analysisProgram.setFloatUniform("uBlackPoint", blackPoint)
                analysisProgram.setFloatUniform(
                    "uWhitePoint",
                    max(blackPoint + 0.08f, whitePoint)
                )
                analysisProgram.setFloatUniform("uMode", renderMode.toFloat())
                analysisProgram.setFloatUniform(
                    "uSceneCutThreshold",
                    TemporalStabilityPolicy.SCENE_CUT_THRESHOLD
                )

                // Temporal state is updated for each submitted frame in drawFrame().
                analysisProgram.setFloatUniform(
                    "uHasPreviousFrame",
                    if (hasPreviousFrame) 1f else 0f
                )
                analysisProgram.setFloatUniform("uTemporalWeight", 0f)

                // Expansion pass: one fragment per output pixel, sampling the
                // selected glyph index from the small character-grid texture.
                renderProgram.setFloatUniform("uCellColumns", gridWidth.toFloat())
                renderProgram.setFloatUniform("uCellRows", gridHeight.toFloat())
                renderProgram.setFloatUniform("uCharCount", resources.glyphCount.toFloat())
                renderProgram.setFloatUniform("uAtlasColumns", resources.atlasColumns.toFloat())
                renderProgram.setFloatUniform("uAtlasRows", resources.atlasRows.toFloat())
                renderProgram.setFloatUniform("uColorMode", colorMode)
                renderProgram.setFloatUniform(
                    "uRotateGridForDisplay",
                    if (rotateGridForDisplay) 1f else 0f
                )
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            }

            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val previousFramebuffer = IntArray(1)
            val previousViewport = IntArray(4)
            GLES20.glGetIntegerv(
                GLES20.GL_FRAMEBUFFER_BINDING,
                previousFramebuffer,
                0
            )
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, previousViewport, 0)

            try {
                // PASS 1 — build one glyph ID per character cell.
                GLES20.glBindFramebuffer(
                    GLES20.GL_FRAMEBUFFER,
                    glyphIndexFramebuffer
                )
                GLES20.glViewport(0, 0, gridWidth, gridHeight)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

                val temporalWeight = calculateTemporalWeight(presentationTimeUs)
                analysisProgram.use()
                analysisProgram.setFloatUniform(
                    "uHasPreviousFrame",
                    if (hasPreviousFrame) 1f else 0f
                )
                analysisProgram.setFloatUniform("uTemporalWeight", temporalWeight)
                analysisProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                analysisProgram.setSamplerTexIdUniform(
                    "uFeatureLut",
                    resources.lookupTexture,
                    1
                )
                analysisProgram.setSamplerTexIdUniform(
                    "uPreviousStateTexture",
                    previousStateTexture,
                    2
                )
                analysisProgram.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                val analysisError = GLES20.glGetError()
                if (analysisError != GLES20.GL_NO_ERROR) {
                    throw GlUtil.GlException(
                        "Glyph analysis pass failed: GL error $analysisError"
                    )
                }

                // Copy the current glyph IDs and packed six-feature signature
                // into the persistent state texture for the next video frame.
                if (temporalStabilization && renderMode < 2) {
                    copyCurrentStateToHistory()
                    hasPreviousFrame = true
                    lastPresentationTimeUs = presentationTimeUs
                } else {
                    hasPreviousFrame = false
                    lastPresentationTimeUs = Long.MIN_VALUE
                }
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            } finally {
                // Restore Media3's output framebuffer and viewport before pass 2.
                GLES20.glBindFramebuffer(
                    GLES20.GL_FRAMEBUFFER,
                    previousFramebuffer[0]
                )
                GLES20.glViewport(
                    previousViewport[0],
                    previousViewport[1],
                    previousViewport[2],
                    previousViewport[3]
                )
            }

            try {
                // PASS 2 — expand the selected glyphs to the full output size.
                renderProgram.use()
                renderProgram.setSamplerTexIdUniform(
                    "uGlyphIndexTexture",
                    glyphIndexTexture,
                    0
                )
                renderProgram.setSamplerTexIdUniform(
                    "uGlyphAtlas",
                    resources.glyphTexture,
                    1
                )
                renderProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 2)
                renderProgram.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                val renderError = GLES20.glGetError()
                if (renderError != GLES20.GL_NO_ERROR) {
                    throw GlUtil.GlException(
                        "Glyph expansion pass failed: GL error $renderError"
                    )
                }
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                analysisProgram.delete()
                renderProgram.delete()
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error)
            } finally {
                if (glyphIndexTexture != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(glyphIndexTexture), 0)
                    glyphIndexTexture = 0
                }
                if (previousStateTexture != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(previousStateTexture), 0)
                    previousStateTexture = 0
                }
                if (glyphIndexFramebuffer != 0) {
                    GLES20.glDeleteFramebuffers(1, intArrayOf(glyphIndexFramebuffer), 0)
                    glyphIndexFramebuffer = 0
                }
                GLES20.glDeleteTextures(
                    2,
                    intArrayOf(resources.glyphTexture, resources.lookupTexture),
                    0
                )
            }
        }

        private fun configureFullscreenQuad(program: GlProgram) {
            program.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
            val identity = GlUtil.create4x4IdentityMatrix()
            program.setFloatsUniform("uTransformationMatrix", identity)
            program.setFloatsUniform("uTexTransformationMatrix", identity)
        }

        /**
         * Allocates a tiny RGBA texture/FBO at character-grid resolution.
         * Unlike a 4K intermediate bitmap, this is only columns × rows pixels.
         */
        private fun ensureGlyphIndexTarget(width: Int, height: Int) {
            if (glyphIndexTexture != 0 &&
                glyphIndexFramebuffer != 0 &&
                indexTargetWidth == width &&
                indexTargetHeight == height
            ) {
                return
            }

            if (glyphIndexTexture != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(glyphIndexTexture), 0)
                glyphIndexTexture = 0
            }
            if (glyphIndexFramebuffer != 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(glyphIndexFramebuffer), 0)
                glyphIndexFramebuffer = 0
            }
            if (previousStateTexture != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(previousStateTexture), 0)
                previousStateTexture = 0
            }
            hasPreviousFrame = false
            lastPresentationTimeUs = Long.MIN_VALUE

            val previousFramebuffer = IntArray(1)
            val previousTexture = IntArray(1)
            GLES20.glGetIntegerv(
                GLES20.GL_FRAMEBUFFER_BINDING,
                previousFramebuffer,
                0
            )
            GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, previousTexture, 0)

            val textureIds = IntArray(2)
            GLES20.glGenTextures(2, textureIds, 0)
            glyphIndexTexture = textureIds[0]
            previousStateTexture = textureIds[1]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glyphIndexTexture)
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
                GLES20.GL_RGBA,
                width,
                height,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null
            )

            val framebufferIds = IntArray(1)
            GLES20.glGenFramebuffers(1, framebufferIds, 0)
            glyphIndexFramebuffer = framebufferIds[0]
            GLES20.glBindFramebuffer(
                GLES20.GL_FRAMEBUFFER,
                glyphIndexFramebuffer
            )
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                glyphIndexTexture,
                0
            )
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)

            // Persistent previous-frame state, same small dimensions as the glyph grid.
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousStateTexture)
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
                GLES20.GL_RGBA,
                width,
                height,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null
            )

            GLES20.glBindFramebuffer(
                GLES20.GL_FRAMEBUFFER,
                previousFramebuffer[0]
            )
            GLES20.glBindTexture(
                GLES20.GL_TEXTURE_2D,
                previousTexture[0]
            )

            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                throw VideoFrameProcessingException(
                    IllegalStateException(
                        "Could not create character-grid framebuffer: status $status"
                    )
                )
            }
            indexTargetWidth = width
            indexTargetHeight = height
        }

        private fun calculateTemporalWeight(presentationTimeUs: Long): Float {
            // Roughly 0.23 previous-frame contribution at 30 fps; the policy
            // reduces it for larger timestamp gaps and bypasses invalid seeks.
            return TemporalStabilityPolicy.previousFrameWeight(
                temporalStabilization && renderMode < 2 && hasPreviousFrame,
                lastPresentationTimeUs,
                presentationTimeUs
            )
        }

        private fun copyCurrentStateToHistory() {
            val activeTexture = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, activeTexture, 0)

            // The glyph-grid FBO is still bound after analysis pass 1.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousStateTexture)
            GLES20.glCopyTexSubImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                0,
                0,
                0,
                0,
                gridWidth,
                gridHeight
            )
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glActiveTexture(activeTexture[0])

            val glError = GLES20.glGetError()
            if (glError != GLES20.GL_NO_ERROR) {
                throw GlUtil.GlException("Temporal state copy failed: GL error $glError")
            }
        }

        private fun createAtlasResources(): AtlasResources {
            if (renderMode == 3) return createBrailleAtlasResources()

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

            // Normalize each feature axis independently to preserve thin stems,
            // ascenders and edge strokes that otherwise occupy only a few pixels.
            val maxByDimension = FloatArray(ShapeCodebook.DIMENSIONS) { dimension ->
                glyphs.maxOf { it.features[dimension] }.coerceAtLeast(0.015f)
            }
            val normalizedFeatures = glyphs.map { glyph ->
                FloatArray(ShapeCodebook.DIMENSIONS) { dimension ->
                    (glyph.features[dimension] / maxByDimension[dimension])
                        .coerceIn(0f, 1f)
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

        /**
         * Creates the 256 Unicode Braille dot patterns as actual anti-aliased
         * vector circles. This avoids depending on whether the device font has
         * complete Braille Unicode coverage. Atlas index == Braille bit mask.
         */
        private fun createBrailleAtlasResources(): AtlasResources {
            val brailleColumns = 16
            val brailleRows = 16
            val atlasBitmap = Bitmap.createBitmap(
                brailleColumns * GLYPH_WIDTH,
                brailleRows * GLYPH_HEIGHT,
                Bitmap.Config.ARGB_8888
            )
            atlasBitmap.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(atlasBitmap)
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }

            // Unicode Braille bit order: left column dots 1,2,3,7 then
            // right column dots 4,5,6,8.
            val dotPositions = arrayOf(
                17f to 15f,
                17f to 36f,
                17f to 57f,
                39f to 15f,
                39f to 36f,
                39f to 57f,
                17f to 78f,
                39f to 78f
            )
            val radius = 5.2f

            for (pattern in 0 until 256) {
                val tileX = pattern % brailleColumns
                val tileY = pattern / brailleColumns
                val left = tileX * GLYPH_WIDTH
                val top = tileY * GLYPH_HEIGHT

                for (bit in 0 until 8) {
                    if ((pattern and (1 shl bit)) != 0) {
                        val point = dotPositions[bit]
                        canvas.drawCircle(
                            left + point.first,
                            top + point.second,
                            radius,
                            dotPaint
                        )
                    }
                }
            }

            val glyphTexture = uploadBitmapTexture(atlasBitmap)
            atlasBitmap.recycle()

            // Braille mode does not perform a six-dimensional lookup. Bind a
            // valid, neutral lookup texture anyway because the analysis shader
            // shares one program across the ASCII and Braille render modes.
            val lookupTexture = uploadLookupTexture(ByteArray(ShapeCodebook.ENTRY_COUNT))

            return AtlasResources(
                glyphTexture = glyphTexture,
                lookupTexture = lookupTexture,
                glyphCount = 256,
                atlasColumns = brailleColumns,
                atlasRows = brailleRows
            )
        }

        private fun measureSixRegionShape(
            pixels: IntArray,
            bitmapWidth: Int,
            tileX: Int,
            tileY: Int
        ): FloatArray {
            val result = FloatArray(ShapeCodebook.DIMENSIONS)
            // Staggered six-region sampling better captures diagonals and
            // gaps than a rigid 3×2 rectangle of sampling points.
            val sampleCenters = arrayOf(
                0.22f to 0.32f,
                0.50f to 0.22f,
                0.78f to 0.32f,
                0.22f to 0.68f,
                0.50f to 0.78f,
                0.78f to 0.68f
            )
            val radiusX = 6
            val radiusY = 10

            // Dense one-time supersampling for glyph vectors. The input video
            // uses a cheaper nine-point approximation of this same circular
            // footprint, which keeps per-frame GPU work affordable.
            val offsets = ArrayList<Pair<Int, Int>>()
            for (dy in -radiusY..radiusY) {
                for (dx in -radiusX..radiusX) {
                    val distance =
                        (dx.toFloat() * dx / (radiusX * radiusX)) +
                        (dy.toFloat() * dy / (radiusY * radiusY))
                    if (distance <= 1f) offsets.add(dx to dy)
                }
            }

            sampleCenters.forEachIndexed { region, center ->
                val xCenter = (GLYPH_WIDTH * center.first).roundToInt()
                val yCenter = (GLYPH_HEIGHT * center.second).roundToInt()
                var alphaSum = 0L
                for ((dx, dy) in offsets) {
                    val x = (xCenter + dx).coerceIn(0, GLYPH_WIDTH - 1)
                    val y = (yCenter + dy).coerceIn(0, GLYPH_HEIGHT - 1)
                    val offset = (tileY + y) * bitmapWidth + tileX + x
                    alphaSum += Color.alpha(pixels[offset])
                }
                result[region] =
                    alphaSum.toFloat() / (offsets.size * 255f)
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
