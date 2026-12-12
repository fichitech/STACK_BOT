package com.stackbot

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

class TapAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    // Жесты будут вызываться модулем игрового анализа после его реализации.
}
