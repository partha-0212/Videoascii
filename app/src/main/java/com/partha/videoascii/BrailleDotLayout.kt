package com.partha.videoascii

/**
 * Unicode Braille Pattern dot layout.
 *
 * Bit order follows the Unicode Braille cell convention:
 * 1, 2, 3, 4, 5, 6, 7, 8 are stored in bits 0 through 7.
 */
internal object BrailleDotLayout {
    const val PATTERN_COUNT = 256
    const val UNICODE_BASE = 0x2800

    data class Position(val x: Float, val y: Float)

    private val positions = arrayOf(
        Position(17f, 15f), // dot 1: left top
        Position(17f, 36f), // dot 2: left row 2
        Position(17f, 57f), // dot 3: left row 3
        Position(39f, 15f), // dot 4: right top
        Position(39f, 36f), // dot 5: right row 2
        Position(39f, 57f), // dot 6: right row 3
        Position(17f, 78f), // dot 7: left bottom
        Position(39f, 78f)  // dot 8: right bottom
    )

    fun isDotSet(pattern: Int, bit: Int): Boolean {
        require(pattern in 0 until PATTERN_COUNT)
        require(bit in 0..7)
        return (pattern and (1 shl bit)) != 0
    }

    fun position(bit: Int): Position {
        require(bit in 0..7)
        return positions[bit]
    }

    fun unicodeCodePoint(pattern: Int): Int {
        require(pattern in 0 until PATTERN_COUNT)
        return UNICODE_BASE + pattern
    }
}
