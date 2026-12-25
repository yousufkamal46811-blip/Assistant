package com.example

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class TranslateTileService : TileService() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (QuickAccessibilityService.instance != null) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
            label = getString(R.string.tile_screen_translate_label)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val service = QuickAccessibilityService.instance
        if (service != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                service.performGlobalAction(
                    AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
                )
            }
            handler.postDelayed({
                ScreenTranslateController.startScreenTranslate(this)
            }, 350L)
        } else {
            ScreenTranslateController.startScreenTranslate(this, extraDelayMs = 350L)
        }
    }
}
