package com.partha.videoascii

import kotlin.math.exp

/**
 * Frame-time-aware history weighting for character-grid feature stabilization.
 *
 * The policy is deliberately mild: it reduces one-frame glyph shimmer but
 * leaves enough current-frame contribution to follow motion.
 */
internal object TemporalStabilityPolicy {
    const val SCENE_CUT_THRESHOLD = 0.34f

    fun previousFrameWeight(
        hasPreviousFrame: Boolean,
        previousPresentationTimeUs: Long,
        currentPresentationTimeUs: Long
    ): Float {
        if (!hasPreviousFrame || previousPresentationTimeUs == Long.MIN_VALUE) return 0f
        val deltaUs = currentPresentationTimeUs - previousPresentationTimeUs
        if (deltaUs <= 0L || deltaUs > 150_000L) return 0f

        val deltaMs = deltaUs / 1000f
        return (0.35f * exp(-deltaMs / 80f)).coerceIn(0f, 0.30f)
    }

    fun shouldResetForSceneChange(normalizedFeatureDifference: Float): Boolean {
        return !normalizedFeatureDifference.isFinite() ||
            normalizedFeatureDifference > SCENE_CUT_THRESHOLD
    }
}
