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
 * Tracks active editable text fields & soft keyboard visibility across Android apps,
 * hides the floating bubble over password/sensitive fields (Wispr Flow-style privacy),
 * and inserts formatted TinyASR transcripts directly at the focused cursor position.
 */
class TinyFlowAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        updateCursorState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        updateCursorState()
    }

    override fun onInterrupt() {
        _isCursorActive.value = false
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        _isCursorActive.value = false
        _isSensitiveField.value = false
    }

    private fun updateCursorState() {
        val imeVisible = runCatching {
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
        val inputFocus = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val editable = inputFocus?.isEditable == true && inputFocus.isFocusable
        val isPassword = inputFocus?.isPassword == true
        _isSensitiveField.value = isPassword
        _isCursorActive.value = editable && imeVisible && !isPassword
        _activePackage.value = rootInActiveWindow?.packageName?.toString().orEmpty()
    }

    private fun insertAtCursor(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused == null || !focused.isEditable || !focused.isFocusable || focused.isPassword) {
            clipboard.setPrimaryClip(ClipData.newPlainText("TinyFlow Dictation", clean))
            return false
        }

        // Preferred: paste via clipboard directly at the real cursor selection
        val existing = focused.text?.toString().orEmpty()
        val selStart = focused.textSelectionStart.coerceIn(0, existing.length)
        val selEnd = focused.textSelectionEnd.coerceIn(selStart, existing.length)

        val needLeadingSpace = selStart > 0 && !existing[selStart - 1].isWhitespace()
        val needTrailingSpace = selEnd < existing.length && !existing[selEnd].isWhitespace()
        val toInsert = buildString {
            if (needLeadingSpace) append(' ')
            append(clean)
            if (needTrailingSpace) append(' ')
        }

        val replaced = existing.substring(0, selStart) + toInsert + existing.substring(selEnd)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, replaced)
        }
        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val newPos = (selStart + toInsert.length).coerceIn(0, replaced.length)
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newPos)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newPos)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return true
        }

        // Fallback: ACTION_PASTE
        clipboard.setPrimaryClip(ClipData.newPlainText("TinyFlow Dictation", toInsert))
        return focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        private var instanceRef: WeakReference<TinyFlowAccessibilityService>? = null
        private val _isCursorActive = MutableStateFlow(false)
        val isCursorActive: StateFlow<Boolean> = _isCursorActive.asStateFlow()

        private val _isSensitiveField = MutableStateFlow(false)
        val isSensitiveField: StateFlow<Boolean> = _isSensitiveField.asStateFlow()

        private val _activePackage = MutableStateFlow("")
        val activePackage: StateFlow<String> = _activePackage.asStateFlow()

        fun isServiceEnabled(): Boolean = instanceRef?.get() != null

        fun insertTextAtFocusedCursor(text: String): Boolean {
            return instanceRef?.get()?.insertAtCursor(text) ?: false
        }
    }
}
