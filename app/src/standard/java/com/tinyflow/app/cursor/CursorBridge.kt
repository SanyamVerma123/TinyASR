package com.tinyflow.app.cursor

import android.content.Context
import android.graphics.Rect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Standard (Play Protect-safe) CursorBridge: no BIND_ACCESSIBILITY_SERVICE.
 * Installs cleanly from browser / file manager on all Android devices.
 */
object CursorBridge {
    const val supportsAccessibility: Boolean = false

    private val _isCursorActive = MutableStateFlow(false)
    val isCursorActive: StateFlow<Boolean> = _isCursorActive.asStateFlow()

    private val _isSensitiveField = MutableStateFlow(false)
    val isSensitiveField: StateFlow<Boolean> = _isSensitiveField.asStateFlow()

    private val _imeTopPx = MutableStateFlow(-1)
    val imeTopPx: StateFlow<Int> = _imeTopPx.asStateFlow()

    private val _cursorBounds = MutableStateFlow<Rect?>(null)
    val cursorBounds: StateFlow<Rect?> = _cursorBounds.asStateFlow()

    fun isServiceEnabled(): Boolean = false

    suspend fun pasteAtCursor(context: Context, text: String): Boolean = false
}
