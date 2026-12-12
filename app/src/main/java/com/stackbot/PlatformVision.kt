package com.stackbot

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.max

/**
 * Finds the upper moving platform and the fixed platform below it.
 * The game video shows bright lavender horizontal platforms against a dark background.
 */
object PlatformVision {
    private data class Bar(val left: Float, val right: Float, val y: Int) {
        val center: Float get() = (left + right) / 2f
        val width: Float get() = right - left
    }

    private var previousCenter = Float.NaN
    private var previousY = -1
    private var previousTime = 0L
    private var pendingTap = false
    private var lastTapTime = 0L
    private var generation = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    @Synchronized
    fun reset() {
        previousCenter = Float.NaN
        previousY = -1
        previousTime = 0L
        pendingTap = false
        generation++
    }

    @Synchronized
    fun process(bitmap: Bitmap, now: Long) {
        val screenWidth = bitmap.width
        val screenHeight = bitmap.height
        val bars = detectBars(bitmap)
        if (bars.isEmpty()) {
            previousCenter = Float.NaN
            previousY = -1
            previousTime = now
            return
        }

        // The active platform is the highest bright horizontal bar in the play area.
        val moving = bars.minByOrNull { it.y } ?: return
        val target = bars
            .filter { it.y > moving.y + 30 && it.y - moving.y <= 95 }
            .minByOrNull { it.y }
        val targetX = target?.center ?: screenWidth / 2f

        if (previousY < 0 || abs(moving.y - previousY) > 25 ||
            !previousCenter.isFinite() || now <= previousTime
        ) {
            previousCenter = moving.center
            previousY = moving.y
            previousTime = now
            return
        }

        val dt = (now - previousTime).coerceAtLeast(1L)
        val velocity = (moving.center - previousCenter) * 1000f / dt
        previousCenter = moving.center
        previousY = moving.y
        previousTime = now

        if (abs(velocity) < 70f || pendingTap || now - lastTapTime < 650L) return

        val halfWidth = moving.width / 2f
        val minX = halfWidth
        val maxX = screenWidth - halfWidth
        if (maxX <= minX || targetX !in minX..maxX) return

        // The predictor returns the crossing time. Submit the gesture slightly before it
        // to compensate for frame processing and Android gesture dispatch latency.
        val crossingMs = MotionPredictor.predictTapDelayMs(
            currentX = moving.center,
            velocityPxPerSecond = velocity,
            minX = minX,
            maxX = maxX,
            targetX = targetX,
            latencyMs = 70L
        ) ?: return

        if (crossingMs > 900L) return

        pendingTap = true
        val token = generation
        val waitMs = max(0L, crossingMs - 70L)
        mainHandler.postDelayed({
            synchronized(this) {
                if (token != generation) {
                    pendingTap = false
                    return@postDelayed
                }
                val accepted = TapAccessibilityService.tapAt(
                    screenWidth / 2f,
                    screenHeight * 0.62f
                )
                pendingTap = false
                if (accepted) lastTapTime = SystemClock.elapsedRealtime()
            }
        }, waitMs)
    }

    private fun detectBars(bitmap: Bitmap): List<Bar> {
        val width = bitmap.width
        val height = bitmap.height
        val firstY = (height * 0.53f).toInt()
        val lastY = (height * 0.96f).toInt()
        val threshold = max(70, (width * 0.075f).toInt())
        val rowCounts = IntArray(lastY - firstY)

        for (y in firstY until lastY) {
            var count = 0
            for (x in 0 until width step 2) {
                if (isPlatformPixel(bitmap.getPixel(x, y))) count += 2
            }
            rowCounts[y - firstY] = count
        }

        val groups = mutableListOf<IntRange>()
        var start = -1
        for (i in rowCounts.indices) {
            if (rowCounts[i] >= threshold) {
                if (start < 0) start = i
            } else if (start >= 0) {
                if (i - start in 5..28) groups += (firstY + start)..(firstY + i - 1)
                start = -1
            }
        }
        if (start >= 0 && rowCounts.size - start in 5..28) {
            groups += (firstY + start)..(lastY - 1)
        }

        val result = mutableListOf<Bar>()
        for (group in groups) {
            val y = (group.first + group.last) / 2
            var firstX = -1
            var lastX = -1
            var bestStart = -1
            var bestEnd = -1
            for (x in 0 until width) {
                if (isPlatformPixel(bitmap.getPixel(x, y))) {
                    if (firstX < 0) firstX = x
                    lastX = x
                } else if (firstX >= 0 && x - lastX > 7) {
                    if (bestStart < 0 || lastX - firstX > bestEnd - bestStart) {
                        bestStart = firstX
                        bestEnd = lastX
                    }
                    firstX = -1
                    lastX = -1
                }
            }
            if (firstX >= 0 && (bestStart < 0 || lastX - firstX > bestEnd - bestStart)) {
                bestStart = firstX
                bestEnd = lastX
            }
            if (bestStart >= 0 && bestEnd - bestStart >= max(100, width / 10)) {
                result += Bar(bestStart.toFloat(), bestEnd.toFloat(), y)
            }
        }
        return result.sortedBy { it.y }
    }

    private fun isPlatformPixel(color: Int): Boolean {
        val r = (color shr 16) and 0xff
        val g = (color shr 8) and 0xff
        val b = color and 0xff
        return r > 145 && g > 125 && b > 135 && (r + g + b) / 3 > 165
    }
}
