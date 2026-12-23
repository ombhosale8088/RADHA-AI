package com.radha.ai

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import java.util.Locale

class RadhaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately unused: RADHA AI only performs explicit global system actions.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: RadhaAccessibilityService? = null

        fun isEnabled(): Boolean = instance != null

        fun perform(rawAction: String): String {
            val svc = instance
                ?: return "RADHA Accessibility Service is not enabled yet. Ask the user to enable it under Settings -> Accessibility -> RADHA AI."
            val action = rawAction.trim().lowercase(Locale.ENGLISH)
            val code = when (action) {
                "back" -> GLOBAL_ACTION_BACK
                "home" -> GLOBAL_ACTION_HOME
                "recents" -> GLOBAL_ACTION_RECENTS
                "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
                "lock_screen" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN
                    else return "Lock screen action requires Android 9 or newer."
                }
                "screenshot" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT
                    else return "Screenshot action requires Android 9 or newer."
                }
                else -> return "Unknown system action: $rawAction"
            }
            return if (svc.performGlobalAction(code)) {
                "Performed system action: $action."
            } else {
                "Android declined the system action: $action."
            }
        }
    }
}
