package com.stackbot

import kotlin.math.abs

/**
 * Predicts when a horizontally moving platform will cross the target X coordinate.
 * The platform is assumed to bounce elastically between minX and maxX.
 *
 * Coordinates must be measured in the same screen-pixel coordinate system.
 */
object MotionPredictor {
    /**
     * @param currentX current center of the moving platform, in px
     * @param velocityPxPerSecond signed velocity; positive means moving right
     * @param minX leftmost allowed center coordinate
     * @param maxX rightmost allowed center coordinate
     * @param targetX desired center coordinate of the stationary stack
     * @param latencyMs estimated delay between analysis and the actual tap
     * @return delay from now until the predicted crossing, or null if input is invalid
     */
    fun predictTapDelayMs(
        currentX: Float,
        velocityPxPerSecond: Float,
        minX: Float,
        maxX: Float,
        targetX: Float,
        latencyMs: Long = 0L
    ): Long? {
        if (!currentX.isFinite() || !velocityPxPerSecond.isFinite() ||
            !minX.isFinite() || !maxX.isFinite() || !targetX.isFinite()
        ) return null
        if (maxX <= minX || targetX !in minX..maxX || latencyMs < 0L) return null

        val speed = abs(velocityPxPerSecond)
        if (speed < 1f) return null

        // Advance the state by the known capture-to-tap latency first.
        var x = currentX.coerceIn(minX, maxX)
        var direction = if (velocityPxPerSecond >= 0f) 1f else -1f
        var remaining = speed * latencyMs / 1000f

        while (remaining > 0f) {
            val boundary = if (direction > 0f) maxX else minX
            val distance = abs(boundary - x)
            if (remaining <= distance) {
                x += direction * remaining
                remaining = 0f
            } else {
                x = boundary
                remaining -= distance
                direction = -direction
            }
        }

        // Find the first future crossing of targetX, reflecting at either edge.
        var elapsedSeconds = 0f
        val maxTravelSeconds = 30f
        while (elapsedSeconds < maxTravelSeconds) {
            val boundary = if (direction > 0f) maxX else minX
            val distanceToBoundary = abs(boundary - x)
            val targetIsAhead = if (direction > 0f) targetX >= x else targetX <= x
            if (targetIsAhead) {
                val distanceToTarget = abs(targetX - x)
                if (distanceToTarget <= distanceToBoundary) {
                    elapsedSeconds += distanceToTarget / speed
                    return (latencyMs + elapsedSeconds * 1000f).toLong()
                }
            }

            elapsedSeconds += distanceToBoundary / speed
            x = boundary
            direction = -direction
            // Avoid an infinite loop if the platform is exactly at an edge.
            if (distanceToBoundary == 0f) {
                x = (x + direction * 0.01f).coerceIn(minX, maxX)
            }
        }
        return null
    }
}
