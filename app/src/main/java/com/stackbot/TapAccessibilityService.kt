package com.stackbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class TapAccessibilityService : AccessibilityService() {
    private var controlPanel: LinearLayout? = null
    private var statusText: TextView? = null
    private var windowManager: WindowManager? = null
    private var debugView: DebugOverlay? = null
    private var debugLine = "КАДРЫ: ОЖИДАНИЕ · ПЛАТФОРМЫ: 0"
    private var frameCount = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        showControlPanel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        PlatformVision.setEnabled(false)
        updateStatus()
    }

    private fun showControlPanel() {
        if (controlPanel != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(10, 8, 10, 8)
            setBackgroundColor(0xDD20242A.toInt())
        }
        statusText = TextView(this).apply {
            text = "STACK BOT: ОСТАНОВЛЕН"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(8, 4, 8, 8)
        }
        panel.addView(statusText)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        buttons.addView(Button(this).apply {
            text = "▶ ЗАПУСК"
            setOnClickListener {
                PlatformVision.setEnabled(true)
                showBotStatus("ЗАПУЩЕН · ЖДУ КАДРЫ ЭКРАНА")
            }
        })
        buttons.addView(Button(this).apply {
            text = "ПРОВЕРКА"
            setOnClickListener {
                val metrics = resources.displayMetrics
                val x = metrics.widthPixels * 0.5f
                val y = metrics.heightPixels * 0.68f
                statusText?.text = "ПРОВЕРКА: ОТПРАВЛЯЮ КАСАНИЕ"
                val accepted = tap(x, y) { completed ->
                    statusText?.text = if (completed) {
                        if (PlatformVision.isEnabled()) "STACK BOT: РАБОТАЕТ · КАСАНИЕ OK"
                        else "ПРОВЕРКА: КАСАНИЕ ДОСТАВЛЕНО"
                    } else {
                        "ОШИБКА: ANDROID ОТМЕНИЛ КАСАНИЕ"
                    }
                }
                if (!accepted) statusText?.text = "ОШИБКА: СЛУЖБА НЕ ПРИНЯЛА КАСАНИЕ"
            }
        })
        buttons.addView(Button(this).apply {
            text = "■ СТОП"
            setOnClickListener {
                PlatformVision.setEnabled(false)
                updateStatus()
            }
        })
        panel.addView(buttons)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (280 * resources.displayMetrics.density).toInt()
        }

        try {
            windowManager?.addView(panel, params)
            controlPanel = panel
            addDebugOverlay()
            updateStatus()
        } catch (_: Exception) {
            controlPanel = null
        }
    }

    private fun updateStatus() {
        showBotStatus(if (PlatformVision.isEnabled()) "STACK BOT: РАБОТАЕТ" else "STACK BOT: ОСТАНОВЛЕН")
    }

    private inner class DebugOverlay : View(this@TapAccessibilityService) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var bars: List<PlatformVision.DebugBar> = emptyList()
        var movingIndex = -1
        var tapX = 0f
        var tapY = 0f
        fun update(b: List<PlatformVision.DebugBar>, moving: Int, x: Float, y: Float) {
            bars = b; movingIndex = moving; tapX = x; tapY = y; postInvalidate()
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val sx = width.toFloat() / resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val sy = height.toFloat() / resources.displayMetrics.heightPixels.coerceAtLeast(1)
            bars.forEachIndexed { index, bar ->
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 4f
                paint.color = if (index == movingIndex) 0xFFFF3B30.toInt() else 0xFF00E676.toInt()
                canvas.drawRect(bar.left*sx, (bar.y-7f)*sy, bar.right*sx, (bar.y+7f)*sy, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle((bar.left+bar.right)*0.5f*sx, bar.y*sy, 7f, paint)
            }
            if (tapX > 0f && tapY > 0f) {
                paint.color = 0xFFFFFF00.toInt()
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f
                canvas.drawCircle(tapX*sx, tapY*sy, 15f, paint)
            }
        }
    }

    private fun addDebugOverlay() {
        val overlay = DebugOverlay()
        debugView = overlay
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try { windowManager?.addView(overlay, params) } catch (_: Exception) { debugView = null }
    }

    private fun updateVisionDebug(bars: List<PlatformVision.DebugBar>, movingIndex: Int,
                                  velocity: Float, tapX: Float, tapY: Float) {
        frameCount++
        val moving = bars.getOrNull(movingIndex)
        debugLine = "КАДРЫ: " + frameCount + " · ПЛАТФОРМЫ: " + bars.size + "\\n" +
            (moving?.let { "ДВИЖУЩАЯСЯ: x=" + it.left.toInt() + ".." + it.right.toInt() +
                " y=" + it.y.toInt() + " · " + velocity.toInt() + " px/s" }
                ?: "ДВИЖУЩАЯСЯ: НЕ ОПРЕДЕЛЕНА") +
            "\\nТОЧКА КАСАНИЯ: " + tapX.toInt() + ", " + tapY.toInt()
        statusText?.text = debugLine
        debugView?.update(bars, movingIndex, tapX, tapY)
    }

    fun tap(x: Float, y: Float, onResult: ((Boolean) -> Unit)? = null): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 45))
            .build()
        return dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult?.invoke(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult?.invoke(false)
                }
            },
            null
        )
    }

    override fun onDestroy() {
        PlatformVision.setEnabled(false)
        try {
            controlPanel?.let { windowManager?.removeView(it) }
            debugView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {
        }
        controlPanel = null
        debugView = null
        statusText = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: TapAccessibilityService? = null

        fun tapAt(
            x: Float,
            y: Float,
            onResult: ((Boolean) -> Unit)? = null
        ): Boolean = instance?.tap(x, y, onResult) ?: false

        fun isConnected(): Boolean = instance != null

        fun showBotStatus(message: String) {
            val service = instance ?: return
            service.mainHandler.post { service.statusText?.text = message + "\\n" + service.debugLine }
        }

        fun showVisionDebug(width: Int, height: Int, bars: List<PlatformVision.DebugBar>,
                            movingIndex: Int, velocity: Float, tapX: Float, tapY: Float) {
            val service = instance ?: return
            service.mainHandler.post {
                service.updateVisionDebug(bars, movingIndex, velocity, tapX, tapY)
            }
        }
    }
}