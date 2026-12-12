package com.stackbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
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
                statusText?.text = "ЗАПУЩЕН · ЖДУ КАДРЫ ЭКРАНА"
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
            updateStatus()
        } catch (_: Exception) {
            controlPanel = null
        }
    }

    private fun updateStatus() {
        statusText?.text = if (PlatformVision.isEnabled()) {
            "STACK BOT: РАБОТАЕТ"
        } else {
            "STACK BOT: ОСТАНОВЛЕН"
        }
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
        } catch (_: Exception) {
        }
        controlPanel = null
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
            service.mainHandler.post { service.statusText?.text = message }
        }
    }
}