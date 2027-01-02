package com.tinyflow.app.cursor

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * FullCursor (Wispr Flow-equivalent) CursorBridge backed by AccessibilityService.
 *
 * Uses the exact real-world strategy Wispr Flow uses on Android:
 * - Tracks editable text cursor focus, password-field privacy, cursor screen bounds, and IME height.
 * - Uses ClipboardManager + ACTION_PASTE (with 60ms sync delay for Samsung/MIUI + WhatsApp/Telegram/Slack
 *   compatibility so Send buttons enable and drafts stay in sync!) and falls back to ACTION_SET_TEXT.
 * - Backs up and restores the user's previous clipboard item after pasting.
 */
object CursorBridge {
    const val supportsAccessibility: Boolean = true

    internal var instanceRef: WeakReference<TinyFlowAccessibilityService>? = null

    private val _isCursorActive = MutableStateFlow(false)
    val isCursorActive: StateFlow<Boolean> = _isCursorActive.asStateFlow()

    private val _isSensitiveField = MutableStateFlow(false)
    val isSensitiveField: StateFlow<Boolean> = _isSensitiveField.asStateFlow()

    private val _imeTopPx = MutableStateFlow(-1)
    val imeTopPx: StateFlow<Int> = _imeTopPx.asStateFlow()

    private val _cursorBounds = MutableStateFlow<Rect?>(null)
    val cursorBounds: StateFlow<Rect?> = _cursorBounds.asStateFlow()

    fun isServiceEnabled(): Boolean = instanceRef?.get() != null

    suspend fun pasteAtCursor(context: Context, text: String): Boolean {
        val svc = instanceRef?.get() ?: return false
        return svc.pasteLikeWisprFlow(context, text)
    }

    internal fun updateStates(
        cursorActive: Boolean,
        sensitive: Boolean,
        imeTop: Int,
        bounds: Rect?,
    ) {
        _isCursorActive.value = cursorActive
        _isSensitiveField.value = sensitive
        _imeTopPx.value = imeTop
        _cursorBounds.value = bounds
    }
}

class TinyFlowAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        CursorBridge.instanceRef = WeakReference(this)
        refreshState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        refreshState()
    }

    override fun onInterrupt() {
        CursorBridge.updateStates(cursorActive = false, sensitive = false, imeTop = -1, bounds = null)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (CursorBridge.instanceRef?.get() === this) {
            CursorBridge.instanceRef = null
        }
        CursorBridge.updateStates(cursorActive = false, sensitive = false, imeTop = -1, bounds = null)
    }

    private fun refreshState() {
        val imeWin = runCatching {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrNull()

        val imeTop = if (imeWin != null) {
            val r = Rect()
            imeWin.getBoundsInScreen(r)
            if (r.top > 0) r.top else -1
        } else {
            -1
        }

        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val editable = focused?.isEditable == true && focused.isFocusable
        val isPassword = focused?.isPassword == true
        val bounds = if (editable && !isPassword) {
            Rect().also { focused?.getBoundsInScreen(it) }.takeIf { !it.isEmpty }
        } else {
            null
        }

        CursorBridge.updateStates(
            cursorActive = editable && !isPassword,
            sensitive = isPassword,
            imeTop = imeTop,
            bounds = bounds,
        )
    }

    suspend fun pasteLikeWisprFlow(context: Context, text: String): Boolean = withContext(Dispatchers.Main) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext false

        refreshState()
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return@withContext false
        if (!focused.isEditable || !focused.isFocusable || focused.isPassword) {
            return@withContext false
        }

        // Compute smart leading space based on text before cursor
        val existing = focused.text?.toString().orEmpty()
        val selStart = focused.textSelectionStart.coerceIn(0, existing.length)
        val selEnd = focused.textSelectionEnd.coerceIn(selStart, existing.length)
        val isHintOnly = focused.hintText?.toString()?.equals(existing) == true
        val needLead = !isHintOnly && selStart > 0 && !existing[selStart - 1].isWhitespace()
        val toInsert = if (needLead) " $clean" else clean

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previousClip = runCatching {
            if (clipboard.hasPrimaryClip()) clipboard.primaryClip else null
        }.getOrNull()

        // Preferred path (WhatsApp / Telegram / Slack / Gmail): ACTION_PASTE triggers native TextWatchers & Send button!
        clipboard.setPrimaryClip(ClipData.newPlainText("TinyFlow", toInsert))
        // Short delay prevents Samsung / MIUI clipboard sync race conditions
        delay(65L)

        val pasted = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (pasted) {
            // Restore previous clipboard item after the target app finishes reading it
            delay(280L)
            if (previousClip != null) {
                runCatching { clipboard.setPrimaryClip(previousClip) }
            }
            return@withContext true
        }

        // Fallback path: ACTION_SET_TEXT + explicit selection update
        val merged = if (isHintOnly) clean else existing.substring(0, selStart) + toInsert + existing.substring(selEnd)
        val ok = focused.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
            },
        )
        if (ok) {
            val newPos = (if (isHintOnly) clean.length else selStart + toInsert.length).coerceIn(0, merged.length)
            focused.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newPos)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newPos)
                },
            )
            if (previousClip != null) {
                runCatching { clipboard.setPrimaryClip(previousClip) }
            }
            return@withContext true
        }

        false
    }
}
