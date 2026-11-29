package com.example.inbetween

import android.view.HapticFeedbackConstants
import android.view.View

/** Short vibration feedback, gated by Settings > Feedback > Haptics (off by default, so nothing changes until it is switched on). */
object AppHaptics {
    fun tick(view: View?) {
        if (!AppSettings.haptics || view == null) return
        runCatching {
            view.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CLOCK_TICK else HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
}
