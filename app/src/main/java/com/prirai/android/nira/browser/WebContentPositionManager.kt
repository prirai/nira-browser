package com.prirai.android.nira.browser

import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import mozilla.components.concept.engine.EngineView

/**
 * Manages web content positioning to prevent overlap with system bars and keyboard.
 * 
 * This manager:
 * - Applies padding to engine view for system bars (status bar, navigation bar)
 * - Deliberately leaves the keyboard (IME) alone: GeckoView reads the IME inset itself and
 *   scrolls the focused field into view. Resizing the engine view for the keyboard changes
 *   the layout viewport, which makes sites like Telegram Web blur the field and close it.
 * - Follows Android best practices for edge-to-edge display
 */
class WebContentPositionManager(
    private val engineView: EngineView,
    private val swipeRefreshView: View,
    private val rootView: View,
    private val getTopToolbarHeight: () -> Int,
    private val getBottomToolbarHeight: () -> Int
) {
    
    private var statusBarHeight = 0
    private var navigationBarHeight = 0
    
    private var isDestroyed = false
    
    /**
     * Initialize window insets handling for web content positioning
     */
    fun initialize() {
        // Listen to window insets for system bars and keyboard (IME) changes
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            handleWindowInsets(insets)
            insets
        }
        
        // Force initial insets application
        rootView.post {
            ViewCompat.requestApplyInsets(rootView)
        }
    }
    
    /**
     * Update engine view padding to position web content correctly.
     * Apply padding to prevent web content from drawing under system bars.
     */
    private fun updateEnginePadding() {
        val engineViewInstance = (engineView as? View) ?: return
        val bottomSystemBarPadding = navigationBarHeight
        
        // Apply padding to engine view to prevent content under system bars
        // Status bar at top, navigation bar at bottom
        engineViewInstance.setPadding(
            0,
            statusBarHeight,  // Top padding for status bar
            0,
            bottomSystemBarPadding  // Avoid double padding when bottom toolbars handle nav bar
        )
    }
    
    /**
     * Handle window insets for system bars
     */
    private fun handleWindowInsets(insets: WindowInsetsCompat) {
        // Get system bars insets (status bar at top, navigation bar at bottom)
        // This properly handles both gesture navigation and button navigation
        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        statusBarHeight = systemBars.top
        navigationBarHeight = systemBars.bottom
        
        // Update engine view padding with system bar insets
        updateEnginePadding()
    }

    /**
     * Manually trigger update (useful when toolbar visibility changes)
     */
    fun requestUpdate() {
        updateEnginePadding()
    }
    
    /**
     * Clean up resources
     */
    fun destroy() {
        isDestroyed = true
        ViewCompat.setOnApplyWindowInsetsListener(rootView, null)
    }
}
