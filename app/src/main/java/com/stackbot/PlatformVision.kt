package com.stackbot

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.max

/**
 * Detects the moving platform and the fixed platform directly below it.
 * Automation is deliberately disabled until the user presses START.
 */
object PlatformVision {
    private data class Bar(val left: Float, val right: Float, val y: Int) {
        val center: Float get() = (left + right) / 2f
        val width: Float get() = right - left
    }

    private const val MIN_SPEED_PX_S = 65f
    private const val TAP_LEAD_MS = 18L
    private const val TAP_COOLDOWN_MS = 480L

    @Volatile private var enabled = false
    private var previousCenter = Float.NaN
    private var previousY = -1
    private var previousTime = 0L
    private var filteredVelocity = 0f
    private var directionSign = 0
    private var pendingTap = false
    private var pendingRunnable: Runnable? = null
    private var lastTapTime = 0L
    private var generation = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    @Synchronized
    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        cancelPendingLocked()
        clearTrackingLocked()
        if (!value) {
            lastTapTime = 0L
        }
    }

    fun isEnabled(): Boolean = enabled

    @Synchronized
    fun reset() {
        enabled = false
        cancelPendingLocked()
        clearTrackingLocked()
        lastTapTime = 0L
    }

    private fun clearTrackingLocked() {
        previousCenter = Float.NaN
        previousY = -1
        previousTime = 0L
        filteredVelocity = 0f
        directionSign = 0
        generation++
    }

    private fun cancelPendingLocked() {
        pendingRunnable?.let(mainHandler::removeCallbacks)
        pendingRunnable = null
        pendingTap = false
    }

    @Synchronized
    fun process(bitmap: Bitmap, now: Long) {
        if (!enabled) return

        val screenWidth = bitmap.width
        val screenHeight = bitmap.height
        val bars = detectBars(bitmap)
        if (bars.isEmpty()) {
            previousCenter = Float.NaN
            previousY = -1
            previousTime = now
            filteredVelocity = 0f
            directionSign = 0
            return
        }

        // The uppermost detected bar is the moving one. A fixed target below it is mandatory.
        val moving = bars.first()
        val target = bars
            .filter { it.y - moving.y in 20..125 }
            .minByOrNull { it.y }

        if (target == null) {
            previousCenter = Float.NaN
            previousY = moving.y
            previousTime = now
            filteredVelocity = 0f
            directionSign = 0
            return
        }

        if (previousY >= 0 && abs(moving.y - previousY) > 18) {
            cancelPendingLocked()
            clearTrackingLocked()
        }

        if (!previousCenter.isFinite() || previousTime <= 0L || now <= previousTime) {
            previousCenter = moving.center
            previousY = moving.y
            previousTime = now
            return
        }

        val dt = (now - previousTime).coerceAtLeast(1L)
        val delta = moving.center - previousCenter
        val rawVelocity = delta * 1000f / dt
        previousCenter = moving.center
        previousY = moving.y
        previousTime = now

        if (!rawVelocity.isFinite() || abs(rawVelocity) < MIN_SPEED_PX_S) return

        val sign = if (rawVelocity > 0f) 1 else -1
        if (directionSign != sign) {
            directionSign = sign
            filteredVelocity = rawVelocity
            return
        }
        filteredVelocity = if (filteredVelocity == 0f) rawVelocity
            else filteredVelocity * 0.55f + rawVelocity * 0.45f

        if (pendingTap || now - lastTapTime < TAP_COOLDOWN_MS) return

        val halfWidth = moving.width / 2f
        val minX = halfWidth
        val maxX = screenWidth - halfWidth
        val targetX = target.center
        if (maxX <= minX || targetX !in minX..maxX) return

        val crossingMs = MotionPredictor.predictTapDelayMs(
            currentX = moving.center,
            velocityPxPerSecond = filteredVelocity,
            minX = minX,
            maxX = maxX,
            targetX = targetX
        ) ?: return

        if (crossingMs > 1500L) return

        pendingTap = true
        val token = generation
        val waitMs = max(0L, crossingMs - TAP_LEAD_MS)
        val tapX = targetX
        val tapY = moving.y.toFloat().coerceIn(0f, screenHeight - 1f)

        val task = Runnable {
            synchronized(this) {
                if (token != generation || !enabled) {
                    pendingTap = false
                    pendingRunnable = null
                    return@Runnable
                }

                val accepted = TapAccessibilityService.tapAt(tapX, tapY)
                pendingTap = false
                pendingRunnable = null
                if (accepted) lastTapTime = SystemClock.elapsedRealtime()
            }
        }
        pendingRunnable = task
        mainHandler.postDelayed(task, waitMs)
    }

    private fun detectBars(bitmap: Bitmap): List<Bar> {
        val width = bitmap.width
        val height = bitmap.height
        val firstY = (height * 0.52f).toInt()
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
                if (i - start in 5..34) groups += (firstY + start)..(firstY + i - 1)
                start = -1
            }
        }
        if (start >= 0 && rowCounts.size - start in 5..34) {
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