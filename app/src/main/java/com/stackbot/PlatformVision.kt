package com.stackbot

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.max

/**
 * Tracks the moving platform against the nearest fixed platform below it.
 * Predictions are refreshed from every captured frame; failed gestures and
 * missed platform transitions cannot leave the controller permanently locked.
 */
object PlatformVision {
    data class DebugBar(val left: Float, val right: Float, val y: Float)
    private data class Bar(val left: Float, val right: Float, val y: Int) {
        val center: Float get() = (left + right) / 2f
        val width: Float get() = right - left
    }

    private const val MIN_SPEED_PX_S = 18f
    private const val TAP_LEAD_MS = 42L
    private const val TAP_COOLDOWN_MS = 400L
    private const val MAX_PREDICTION_MS = 6000L
    private const val PLATFORM_CHANGE_TIMEOUT_MS = 1800L

    @Volatile private var enabled = false
    private var previousCenter = Float.NaN
    private var previousBars: List<Bar> = emptyList()
    private var previousBarsTime = 0L
    private var trackedMoving: Bar? = null
    private var trackedMovingTime = 0L
    private var trackedVelocity = 0f
    private var movingMissCount = 0
    private val MAX_MOVING_MISSES = 7
    // Platforms already placed in the stack remain visible as green references.
    private val landedPlatforms = mutableListOf<Bar>()
    private var previousY = -1
    private var previousTime = 0L
    private var filteredVelocity = 0f
    private var directionSign = 0
    private var pendingRunnable: Runnable? = null
    private var lastTapTime = 0L
    private var generation = 0
    private var awaitingPlatformChange = false
    private var awaitingSince = 0L
    private var tappedPlatformY = -1
    private var tappedTargetY = -1
    private var lastStatusAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    @Synchronized
    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        cancelPendingLocked()
        clearTrackingLocked()
        // Keep placed platform references when the bot is toggled; they are the stack anchor.
        awaitingPlatformChange = false
        awaitingSince = 0L
        tappedPlatformY = -1
        tappedTargetY = -1
        if (!value) lastTapTime = 0L
    }

    fun isEnabled(): Boolean = enabled

    @Synchronized
    fun reset() {
        enabled = false
        cancelPendingLocked()
        clearTrackingLocked()
        awaitingPlatformChange = false
        awaitingSince = 0L
        tappedPlatformY = -1
        tappedTargetY = -1
        lastTapTime = 0L
    }

    private fun clearTrackingLocked() {
        previousCenter = Float.NaN
        previousBars = emptyList()
        previousBarsTime = 0L
        trackedMoving = null
        trackedMovingTime = 0L
        trackedVelocity = 0f
        movingMissCount = 0
        previousY = -1
        previousTime = 0L
        filteredVelocity = 0f
        directionSign = 0
        generation++
    }

    private fun reportStatus(now: Long, message: String) {
        if (now - lastStatusAt >= 700L) {
            lastStatusAt = now
            TapAccessibilityService.showBotStatus(message)
        }
    }

    private fun cancelPendingLocked() {
        pendingRunnable?.let(mainHandler::removeCallbacks)
        pendingRunnable = null
    }

    @Synchronized
    fun process(bitmap: Bitmap, now: Long) {
        if (!enabled) return
        reportStatus(now, "АНАЛИЗ: ЭКРАН ПОЛУЧЕН")

        // A tap may be accepted by Android but ignored by the game. Never wait forever.
        if (awaitingPlatformChange &&
            now - awaitingSince >= PLATFORM_CHANGE_TIMEOUT_MS
        ) {
            awaitingPlatformChange = false
            awaitingSince = 0L
            tappedPlatformY = -1
            tappedTargetY = -1
            cancelPendingLocked()
            clearTrackingLocked()
        }

        val bars = detectBars(bitmap)
        val frameDt = if (previousBarsTime > 0L) (now - previousBarsTime).coerceAtLeast(1L) else 0L
        var movingIndex = -1
        var bestSpeed = 0f
        var bestDelta = 0f
        val oldTrack = trackedMoving

        // Only accept a platform that is visibly detected in this frame and
        // also matches a real detection from the immediately preceding frame.
        // Never let a free-running prediction become a new red-box position.
        // The newest placed platform is the uppermost green platform (smallest screen Y).
        // Once the stack has a green reference, only search the playfield ABOVE it.
        val stackAnchor = landedPlatforms.minByOrNull { it.y }

        if (frameDt > 0L) {
            val candidates = mutableListOf<Triple<Int, Float, Float>>()
            bars.forEachIndexed { index, bar ->
                if (stackAnchor != null && bar.y >= stackAnchor.y - 8) return@forEachIndexed
                val match = previousBars
                    .filter {
                        abs(it.y - bar.y) <= 3 && it.width > 0f &&
                            bar.width / it.width in 0.65f..1.45f
                    }
                    .minByOrNull { abs(it.y - bar.y) * 4f + abs(it.width - bar.width) * 0.15f }
                if (match != null) {
                    val delta = bar.center - match.center
                    val speed = abs(delta) * 1000f / frameDt
                    if (speed >= MIN_SPEED_PX_S) candidates += Triple(index, delta, speed)
                }
            }

            val selected = if (oldTrack != null && trackedMovingTime > 0L) {
                val expected = oldTrack.center + trackedVelocity * frameDt / 1000f
                candidates
                    .filter { (i, _, _) ->
                        val candidate = bars[i]
                        // Scale the search gate to the elapsed frame time and
                        // last measured speed. A fixed 70px gate loses fast-moving
                        // platforms and leaves the overlay stuck at an old location.
                        val travelAllowance = (abs(trackedVelocity) * frameDt / 1000f + 48f)
                            .coerceIn(70f, bitmap.width * 0.48f)
                        abs(candidate.y - oldTrack.y) <= 4 &&
                            abs(candidate.center - expected) <= travelAllowance &&
                            oldTrack.width > 0f &&
                            candidate.width / oldTrack.width in 0.65f..1.45f
                    }
                    .minByOrNull { (i, _, _) ->
                        abs(bars[i].center - expected) + abs(bars[i].y - oldTrack.y) * 8f
                    }
            } else {
                candidates.maxByOrNull { it.third }
            }

            if (selected != null) {
                movingIndex = selected.first
                bestDelta = selected.second
                bestSpeed = selected.third
            }
        }

        previousBars = bars
        previousBarsTime = now

        if (movingIndex < 0) {
            cancelPendingLocked()
            previousCenter = Float.NaN
            previousY = -1
            previousTime = now
            filteredVelocity = 0f
            directionSign = 0
            // Never draw a stale red box: if the platform is not detected
            // in the current frame, show only the persistent green references.
            // Reacquire from fresh frame-to-frame motion on the next frames.
            trackedMoving = null
            trackedMovingTime = 0L
            trackedVelocity = 0f
            movingMissCount = 0
            TapAccessibilityService.showVisionDebug(bitmap.width, bitmap.height,
                landedPlatforms.map { DebugBar(it.left, it.right, it.y.toFloat()) }, -1, 0f, 0f, 0f)
            reportStatus(now, "ПЛАТФОРМЫ: ${bars.size} · ИЩУ ДВИЖУЩУЮСЯ")
            return
        }

        val moving = bars[movingIndex]
        if (oldTrack != null && trackedMovingTime > 0L) {
            val trackDt = (now - trackedMovingTime).coerceAtLeast(1L)
            val measured = (moving.center - oldTrack.center) * 1000f / trackDt
            if (measured.isFinite() && abs(measured) >= MIN_SPEED_PX_S) {
                trackedVelocity = measured
            }
        } else {
            trackedVelocity = bestDelta * 1000f / frameDt.coerceAtLeast(1L)
        }
        trackedMoving = moving
        trackedMovingTime = now
        movingMissCount = 0

        // Always target the newest (uppermost) installed green platform.
        // Never switch to an older green platform or a detected bar below it.
        // Before the first successful placement, use the detected stack below.
        val target = if (stackAnchor != null) {
            if (stackAnchor.y - moving.y in 10..300) stackAnchor else null
        } else {
            bars.filter { it.y - moving.y in 10..300 }.minByOrNull { it.y }
        }

        // Draw only the confirmed moving platform, not unrelated bright UI stripes.
        val overlayBars = landedPlatforms.map {
            DebugBar(it.left, it.right, it.y.toFloat())
        } + DebugBar(moving.left, moving.right, moving.y.toFloat())
        TapAccessibilityService.showVisionDebug(bitmap.width, bitmap.height,
            overlayBars, overlayBars.lastIndex,
            bestDelta * 1000f / frameDt.coerceAtLeast(1L), 0f, 0f)

        if (target == null) {
            cancelPendingLocked()
            previousCenter = moving.center
            previousY = moving.y
            previousTime = now
            filteredVelocity = 0f
            directionSign = 0
            reportStatus(now, "ДВИЖУЩАЯСЯ НАЙДЕНА · НЕТ ПЛАТФОРМЫ НИЖЕ")
            return
        }

        if (awaitingPlatformChange) {
            reportStatus(now, "ЖДУ УСТАНОВКУ НОВОЙ ПЛАТФОРМЫ")
            if (abs(moving.y - tappedPlatformY) >= 8 ||
                abs(target.y - tappedTargetY) >= 8
            ) {
                awaitingPlatformChange = false
                awaitingSince = 0L
                tappedPlatformY = -1
                tappedTargetY = -1
                cancelPendingLocked()
                clearTrackingLocked()
            } else {
                previousCenter = moving.center
                previousY = moving.y
                previousTime = now
                return
            }
        }

        if (previousY >= 0 && abs(moving.y - previousY) > 18) {
            cancelPendingLocked()
            clearTrackingLocked()
        }

        if (!previousCenter.isFinite() || previousTime <= 0L || now <= previousTime) {
            reportStatus(now, "ПЛАТФОРМЫ НАЙДЕНЫ · ИЩУ ДВИЖЕНИЕ")
            previousCenter = moving.center
            previousY = moving.y
            previousTime = now
            return
        }

        val dt = (now - previousTime).coerceAtLeast(1L)
        val delta = moving.center - previousCenter
        val rawVelocity = delta * 1000f / dt
        // Keep the filtered overlay above; drawing every raw detection here
        // reintroduced snowflakes and unrelated UI as green boxes.
        previousCenter = moving.center
        previousY = moving.y

        if (!rawVelocity.isFinite() || abs(rawVelocity) < MIN_SPEED_PX_S) {
            reportStatus(now, "ЖДУ ДВИЖЕНИЕ ПЛАТФОРМЫ")
            cancelPendingLocked()
            filteredVelocity = 0f
            directionSign = 0
            return
        }

        val sign = if (rawVelocity > 0f) 1 else -1
        if (directionSign != sign) {
            cancelPendingLocked()
            directionSign = sign
            filteredVelocity = rawVelocity
            return
        }

        // Use the latest measured velocity. Heavy smoothing made the prediction
        // lag behind a fast platform after every speed change.
        filteredVelocity = rawVelocity

        if (now - lastTapTime < TAP_COOLDOWN_MS) {
            cancelPendingLocked()
            return
        }

        // Aim for maximum overlap, including when platform widths differ.
        val halfWidth = moving.width / 2f
        val minX = halfWidth
        val maxX = bitmap.width - halfWidth
        if (maxX <= minX) {
            cancelPendingLocked()
            return
        }
        // If the target center is beyond the moving platform's reachable center
        // range, aim at the nearest reachable point instead of disabling tapping.
        val targetX = target.center.coerceIn(minX, maxX)

        val crossingMs = MotionPredictor.predictTapDelayMs(
            currentX = moving.center,
            velocityPxPerSecond = filteredVelocity,
            minX = minX,
            maxX = maxX,
            targetX = targetX
        )

        if (crossingMs == null || crossingMs > MAX_PREDICTION_MS) {
            cancelPendingLocked()
            return
        }

        // Replace stale predictions as the measured speed/direction changes.
        cancelPendingLocked()
        val token = generation
        val waitMs = max(0L, crossingMs - TAP_LEAD_MS)
        // STACK responds to a screen touch, not a touch on the platform sprite.
        // Use a stable unobstructed playfield point rather than the detected bar.
        val tapX = bitmap.width * 0.50f
        val tapY = bitmap.height * 0.68f

        val task = Runnable {
            synchronized(this) {
                if (token != generation || !enabled || awaitingPlatformChange) return@Runnable

                val accepted = TapAccessibilityService.tapAt(tapX, tapY) { completed ->
                    synchronized(this) {
                        if (!enabled || generation != token + 1 || !awaitingPlatformChange) {
                            return@synchronized
                        }
                        if (!completed) {
                            // Android cancelled the gesture: unlock and reacquire motion.
                            awaitingPlatformChange = false
                            awaitingSince = 0L
                            tappedPlatformY = -1
                            tappedTargetY = -1
                            clearTrackingLocked()
                        }
                    }
                }
                pendingRunnable = null

                if (accepted) {
                    TapAccessibilityService.showBotStatus("АВТОНАЖАТИЕ ОТПРАВЛЕНО")
                    lastTapTime = SystemClock.elapsedRealtime()
                    awaitingPlatformChange = true
                    awaitingSince = lastTapTime
                    // The moving platform has just been placed: retain it as
                    // a green reference for the next platform in the stack.
                    landedPlatforms.removeAll { abs(it.y - moving.y) <= 5 }
                    landedPlatforms.add(moving)
                    tappedPlatformY = moving.y
                    tappedTargetY = target.y
                    previousCenter = Float.NaN
                    previousTime = 0L
                    filteredVelocity = 0f
                    directionSign = 0
                    generation++
                }
            }
        }
        pendingRunnable = task
        mainHandler.postDelayed(task, waitMs)
    }

    private fun detectBars(bitmap: Bitmap): List<Bar> {
        val width = bitmap.width
        val height = bitmap.height
        val firstY = (height * 0.18f).toInt()
        val lastY = (height * 0.98f).toInt()
        val threshold = max(18, (width * 0.025f).toInt())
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
                if (i - start in 3..60) groups += (firstY + start)..(firstY + i - 1)
                start = -1
            }
        }
        if (start >= 0 && rowCounts.size - start in 3..60) {
            groups += (firstY + start)..(lastY - 1)
        }

        val result = mutableListOf<Bar>()
        for (group in groups) {
            val y = (group.first + group.last) / 2
            var runStart = -1
            var runEnd = -1
            var bestStart = -1
            var bestEnd = -1
            for (x in 0 until width) {
                if (isPlatformPixel(bitmap.getPixel(x, y))) {
                    if (runStart < 0) runStart = x
                    runEnd = x
                } else if (runStart >= 0 && x - runEnd > 9) {
                    if (bestStart < 0 || runEnd - runStart > bestEnd - bestStart) {
                        bestStart = runStart
                        bestEnd = runEnd
                    }
                    runStart = -1
                    runEnd = -1
                }
            }
            if (runStart >= 0 && (bestStart < 0 || runEnd - runStart > bestEnd - bestStart)) {
                bestStart = runStart
                bestEnd = runEnd
            }
            if (bestStart >= 0 && bestEnd - bestStart >= max(24, width / 35)) {
                result += Bar(bestStart.toFloat(), bestEnd.toFloat(), y)
            }
        }
        return result.sortedBy { it.y }
    }

    private fun isPlatformPixel(color: Int): Boolean {
        val r = (color shr 16) and 0xff
        val g = (color shr 8) and 0xff
        val b = color and 0xff
        return r > 150 && g > 125 && b > 140 &&
            max(r, max(g, b)) - minOf(r, g, b) < 105 &&
            (r + g + b) / 3 > 170
    }
}