package com.partha.videoascii

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporalStabilityTest {
    @Test
    fun firstFrameHasNoHistoryContribution() {
        assertEquals(
            0f,
            TemporalStabilityPolicy.previousFrameWeight(false, Long.MIN_VALUE, 33_333L),
            0f
        )
    }

    @Test
    fun normalVideoFrameUsesGentleHistoryWeight() {
        val weight = TemporalStabilityPolicy.previousFrameWeight(
            true,
            0L,
            33_333L
        )
        assertTrue(weight in 0.20f..0.25f)
    }

    @Test
    fun invalidOrLargeTimestampGapDisablesHistory() {
        assertEquals(
            0f,
            TemporalStabilityPolicy.previousFrameWeight(true, 10_000L, 9_000L),
            0f
        )
        assertEquals(
            0f,
            TemporalStabilityPolicy.previousFrameWeight(true, 0L, 200_000L),
            0f
        )
    }

    @Test
    fun sceneCutThresholdRejectsLargeFeatureChange() {
        assertTrue(TemporalStabilityPolicy.shouldResetForSceneChange(0.43f))
        assertTrue(!TemporalStabilityPolicy.shouldResetForSceneChange(0.15f))
    }
}
