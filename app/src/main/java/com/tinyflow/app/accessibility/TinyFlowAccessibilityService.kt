package com.tinyflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Detects active editable text cursors & soft keyboard bounds across apps,
 * auto-shifts the floating button above the keyboard when open, and pastes
 * formatted dictation directly at the cursor (falling back to clipboard if vanished).
 */
class TinyFlowAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        updateCursorAndKeyboardState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        updateCursorAndKeyboardState()
    }

    override fun onInterrupt() {
        _isCursorActive.value = false
        _imeTopPx.value = -1
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instanceRef?.get() === this) instanceRef = null
        _isCursorActive.value = false
        _isSensitiveField.value = false
        _imeTopPx.value = -1
    }

    private fun updateCursorAndKeyboardState() {
        val imeWin = runCatching {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrNull()

        if (imeWin != null) {
            val rect = Rect()
            imeWin.getBoundsInScreen(rect)
            _imeTopPx.value = if (rect.top > 0) rect.top else -1
        } else {
            _imeTopPx.value = -1
        }

        val inputFocus = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val editable = inputFocus?.isEditable == true && inputFocus.isFocusable
        val isPassword = inputFocus?.isPassword == true
        _isSensitiveField.value = isPassword
        _isCursorActive.value = editable && !isPassword
    }

    private fun pasteAtCursor(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false

        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused == null || !focused.isEditable || !focused.isFocusable || focused.isPassword) {
            return false
        }

        val existing = focused.text?.toString().orEmpty()
        val selStart = focused.textSelectionStart.coerceIn(0, existing.length)
        val selEnd = focused.textSelectionEnd.coerceIn(selStart, existing.length)

        val needLead = selStart > 0 && !existing[selStart - 1].isWhitespace()
        val needTrail = selEnd < existing.length && !existing[selEnd].isWhitespace()
        val toInsert = buildString {
            if (needLead) append(' ')
            append(clean)
            if (needTrail) append(' ')
        }

        val merged = existing.substring(0, selStart) + toInsert + existing.substring(selEnd)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
        }
        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val newPos = (selStart + toInsert.length).coerceIn(0, merged.length)
            focused.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newPos)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newPos)
                },
            )
            return true
        }

        val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", toInsert))
        return focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        private var instanceRef: WeakReference<TinyFlowAccessibilityService>? = null

        private val _isCursorActive = MutableStateFlow(false)
        val isCursorActive: StateFlow<Boolean> = _isCursorActive.asStateFlow()

        private val _isSensitiveField = MutableStateFlow(false)
        val isSensitiveField: StateFlow<Boolean> = _isSensitiveField.asStateFlow()

        private val _imeTopPx = MutableStateFlow(-1)
        val imeTopPx: StateFlow<Int> = _imeTopPx.asStateFlow()

        fun isServiceEnabled(): Boolean = instanceRef?.get() != null

        fun insertAtActiveCursor(text: String): Boolean {
            return instanceRef?.get()?.pasteAtCursor(text) ?: false
        }
    }
}
