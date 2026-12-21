package com.partha.videoascii

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleDotLayoutTest {
    @Test
    fun supportsAll256Patterns() {
        assertEquals(256, BrailleDotLayout.PATTERN_COUNT)
        assertEquals(0x2800, BrailleDotLayout.unicodeCodePoint(0))
        assertEquals(0x28FF, BrailleDotLayout.unicodeCodePoint(255))
    }

    @Test
    fun bitOrderMatchesUnicodeBraillePattern() {
        val leftTop = BrailleDotLayout.position(0)
        val leftSecond = BrailleDotLayout.position(1)
        val leftThird = BrailleDotLayout.position(2)
        val rightTop = BrailleDotLayout.position(3)
        val rightSecond = BrailleDotLayout.position(4)
        val rightThird = BrailleDotLayout.position(5)
        val leftBottom = BrailleDotLayout.position(6)
        val rightBottom = BrailleDotLayout.position(7)

        assertTrue(leftTop.x < rightTop.x)
        assertTrue(leftSecond.x < rightSecond.x)
        assertTrue(leftThird.x < rightThird.x)
        assertTrue(leftBottom.x < rightBottom.x)
        assertTrue(leftTop.y < leftSecond.y)
        assertTrue(leftSecond.y < leftThird.y)
        assertTrue(leftThird.y < leftBottom.y)
    }

    @Test
    fun patternBitsAreIndependent() {
        assertTrue(BrailleDotLayout.isDotSet(1, 0))
        assertFalse(BrailleDotLayout.isDotSet(1, 1))
        assertTrue(BrailleDotLayout.isDotSet(128, 7))
        assertTrue(BrailleDotLayout.isDotSet(255, 6))
    }
}
