package com.stackbot

import kotlin.math.abs

/**
 * Predicts the next time a moving platform center reaches the target center.
 * All coordinates use the captured screen's pixel coordinate system.
 */
object MotionPredictor {
    fun predictTapDelayMs(
        currentX: Float,
        velocityPxPerSecond: Float,
        minX: Float,
        maxX: Float,
        targetX: Float
    ): Long? {
        if (!currentX.isFinite() || !velocityPxPerSecond.isFinite() ||
            !minX.isFinite() || !maxX.isFinite() || !targetX.isFinite()
        ) return null
        if (maxX <= minX || targetX !in minX..maxX) return null

        val speed = abs(velocityPxPerSecond)
        if (speed < 1f) return null

        var x = currentX.coerceIn(minX, maxX)
        var direction = if (velocityPxPerSecond >= 0f) 1f else -1f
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
                    return (elapsedSeconds * 1000f).toLong()
                }
            }

            elapsedSeconds += distanceToBoundary / speed
            x = boundary
            direction = -direction

            if (distanceToBoundary == 0f) {
                x = (x + direction * 0.01f).coerceIn(minX, maxX)
            }
        }
        return null
    }
}