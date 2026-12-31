package com.tinyflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Tracks active text cursor & soft keyboard state across Android apps so
 * FloatingBubbleService only displays the floating ball while an editable cursor
 * or keyboard is open, and inserts finalized TinyASR transcripts directly at the cursor.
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
        _isCursorOrKeyboardActive.value = false
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        _isCursorOrKeyboardActive.value = false
    }

    private fun updateCursorAndKeyboardState() {
        val imeVisible = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val inputFocus = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val hasEditableFocus = inputFocus?.isEditable == true && inputFocus.isFocusable
        _isCursorOrKeyboardActive.value = imeVisible && hasEditableFocus
    }

    private fun performTextInsertion(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        updateCursorAndKeyboardState()
        if (!_isCursorOrKeyboardActive.value) return false
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!focused.isEditable || !focused.isFocusable) return false

        val existing = focused.text?.toString().orEmpty()
        val separator = if (existing.isNotEmpty() && !existing.last().isWhitespace()) " " else ""
        val merged = "$existing$separator$clean"

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
        }
        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("TinyFlow Dictation", clean))
        return focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        private var instanceRef: WeakReference<TinyFlowAccessibilityService>? = null
        private val _isCursorOrKeyboardActive = MutableStateFlow(false)
        val isCursorOrKeyboardActive: StateFlow<Boolean> = _isCursorOrKeyboardActive.asStateFlow()

        fun isServiceEnabled(): Boolean = instanceRef?.get() != null

        fun insertTextAtFocusedCursor(text: String): Boolean {
            return instanceRef?.get()?.performTextInsertion(text) ?: false
        }
    }
}
