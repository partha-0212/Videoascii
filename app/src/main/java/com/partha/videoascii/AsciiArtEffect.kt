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
 * Turns every decoded video frame into a grid of anti-aliased glyphs.
 *
 * The effect runs on Media3's GL thread. It does not allocate a Bitmap per frame:
 * the input frame remains a GPU texture and the shader samples it directly.
 */
@UnstableApi
class AsciiArtEffect(
    private val columns: Int,
    private val colored: Boolean
) : GlEffect {

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram {
        return AsciiShaderProgram(context, columns.coerceIn(48, 900), colored, useHdr)
    }

    @UnstableApi
    private class AsciiShaderProgram(
        context: Context,
        private val columns: Int,
        colored: Boolean,
        useHdr: Boolean
    ) : BaseGlShaderProgram(useHdr, 1) {

        companion object {
            // 24 levels, from a blank cell to a very dense glyph.
            private const val GLYPHS = " .,:;irsXA253hMHGS#9B&@"
            private const val GLYPH_WIDTH = 64
            private const val GLYPH_HEIGHT = 96
            private const val GLYPH_ASPECT = GLYPH_WIDTH.toFloat() / GLYPH_HEIGHT.toFloat()
        }

        private val program: GlProgram
        private val atlasTextureId: Int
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
            atlasTextureId = createGlyphAtlasTexture()
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val rows = max(
                1,
                (inputHeight.toFloat() / inputWidth.toFloat() * columns * GLYPH_ASPECT).roundToInt()
            )
            try {
                program.setFloatUniform("uCellColumns", columns.toFloat())
                program.setFloatUniform("uCellRows", rows.toFloat())
                program.setFloatUniform("uCharCount", GLYPHS.length.toFloat())
                program.setFloatUniform("uColorMode", colorMode)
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

        private fun createGlyphAtlasTexture(): Int {
            val bitmap = Bitmap.createBitmap(
                GLYPH_WIDTH * GLYPHS.length,
                GLYPH_HEIGHT,
                Bitmap.Config.ARGB_8888
            )
            bitmap.eraseColor(Color.TRANSPARENT)

            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = Color.WHITE
                textSize = 76f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                style = Paint.Style.FILL
            }
            val metrics = paint.fontMetrics
            val baseline = GLYPH_HEIGHT / 2f - (metrics.ascent + metrics.descent) / 2f

            GLYPHS.forEachIndexed { index, character ->
                val centerX = (index + 0.5f) * GLYPH_WIDTH
                canvas.drawText(character.toString(), centerX, baseline, paint)
            }

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val textureId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            bitmap.recycle()

            val glError = GLES20.glGetError()
            if (glError != GLES20.GL_NO_ERROR) {
                GLES20.glDeleteTextures(1, ids, 0)
                throw VideoFrameProcessingException(
                    IllegalStateException("Could not create glyph atlas texture: GL error $glError")
                )
            }
            return textureId
        }
    }
}
