package com.partha.videoascii

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererQualityTest {

    @Test
    fun shapeSignatureRoundTripsThroughBaseFiveEncoding() {
        val values = floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f, 0.50f)
        val decoded = ShapeCodebook.decode(ShapeCodebook.encode(values))
        assertEquals(0, decoded[0])
        assertEquals(1, decoded[1])
        assertEquals(2, decoded[2])
        assertEquals(3, decoded[3])
        assertEquals(4, decoded[4])
        assertEquals(2, decoded[5])
    }

    @Test
    fun nearestGlyphLookupMapsBlankAndDenseSignatures() {
        val blank = FloatArray(ShapeCodebook.DIMENSIONS) { 0f }
        val dense = FloatArray(ShapeCodebook.DIMENSIONS) { 1f }
        val middle = FloatArray(ShapeCodebook.DIMENSIONS) { 0.5f }
        val lookup = ShapeCodebook.buildLookup(listOf(blank, middle, dense))

        assertEquals(ShapeCodebook.ENTRY_COUNT, lookup.size)
        assertEquals(0, lookup[ShapeCodebook.encode(blank)].toInt() and 0xff)
        assertEquals(255, lookup[ShapeCodebook.encode(dense)].toInt() and 0xff)
        assertTrue((lookup[ShapeCodebook.encode(middle)].toInt() and 0xff) in 120..135)
    }

    @Test
    fun portraitSourceKeepsPortraitGrid() {
        val grid = RendererGeometry.resolve(
            inputWidth = 544,
            inputHeight = 960,
            expectedDisplayAspect = 544f / 960f,
            columns = 120,
            glyphWidth = 56,
            glyphHeight = 96
        )
        assertFalse(grid.rotateGridForDisplay)
        assertEquals(544, grid.displayWidth)
        assertEquals(960, grid.displayHeight)
        assertTrue(grid.rows > 0)
    }

    @Test
    fun landscapeSourceKeepsLandscapeGrid() {
        val grid = RendererGeometry.resolve(
            inputWidth = 1920,
            inputHeight = 1080,
            expectedDisplayAspect = 16f / 9f,
            columns = 420,
            glyphWidth = 56,
            glyphHeight = 96
        )
        assertFalse(grid.rotateGridForDisplay)
        assertEquals(1920, grid.displayWidth)
        assertEquals(1080, grid.displayHeight)
    }

    @Test
    fun media3RotatedBufferIsMappedBackToPortraitDisplaySpace() {
        val grid = RendererGeometry.resolve(
            inputWidth = 1920,
            inputHeight = 1080,
            expectedDisplayAspect = 9f / 16f,
            columns = 120,
            glyphWidth = 56,
            glyphHeight = 96
        )
        assertTrue(grid.rotateGridForDisplay)
        assertEquals(1080, grid.displayWidth)
        assertEquals(1920, grid.displayHeight)
    }
}
