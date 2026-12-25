package com.example

import android.app.Activity
import android.os.Bundle

class AssistTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenTranslateController.startScreenTranslate(this, extraDelayMs = 100L)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
