package com.tinyflow.app.cursor

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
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
 * FullCursor CursorBridge backed by AccessibilityService.
 *
 * - Direct zero-clipboard insertion via ACTION_SET_TEXT + ACTION_SET_SELECTION FIRST
 *   (no "Copied to clipboard" toast, no Gboard clipboard popup — just like Desktop SendInput!).
 * - Exact blinking caret screen coordinates via API 26+ EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
 *   (with left-edge EditText fallback so Dictation Dune grains fly straight to the cursor, not center).
 * - Falls back to stealth ACTION_PASTE (EXTRA_IS_SENSITIVE + immediate restore/clear) only if
 *   a custom editor rejects ACTION_SET_TEXT.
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

    private val _caretPoint = MutableStateFlow<PointF?>(null)
    val caretPoint: StateFlow<PointF?> = _caretPoint.asStateFlow()

    fun isServiceEnabled(): Boolean = instanceRef?.get() != null

    fun getLiveCaretPoint(): PointF? = instanceRef?.get()?.computeLiveCaretPoint()

    suspend fun pasteAtCursor(context: Context, text: String): Boolean {
        val svc = instanceRef?.get() ?: return false
        return svc.insertDirectlyAtCursor(context, text)
    }

    internal fun updateStates(
        cursorActive: Boolean,
        sensitive: Boolean,
        imeTop: Int,
        bounds: Rect?,
        caret: PointF?,
    ) {
        _isCursorActive.value = cursorActive
        _isSensitiveField.value = sensitive
        _imeTopPx.value = imeTop
        _cursorBounds.value = bounds
        _caretPoint.value = caret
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
        CursorBridge.updateStates(cursorActive = false, sensitive = false, imeTop = -1, bounds = null, caret = null)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (CursorBridge.instanceRef?.get() === this) {
            CursorBridge.instanceRef = null
        }
        CursorBridge.updateStates(cursorActive = false, sensitive = false, imeTop = -1, bounds = null, caret = null)
    }

    private val COMMON_PLACEHOLDERS = setOf(
        "message", "type a message", "send a message", "write a message",
        "text message", "chat message", "reply", "add a reply",
        "search", "search here", "search or type web address", "search or type url",
        "ask meta ai or search", "ask anything", "ask me anything",
        "add a comment", "write a comment", "comment", "add a caption", "write a caption",
        "compose email", "subject", "to", "cc", "bcc",
        "title", "note", "take a note", "write a note", "start typing",
        "type here", "enter text", "enter your message", "write something",
        "what's on your mind", "whats on your mind", "what's happening",
        "send a chat", "chat", "say something", "post your reply", "describe your issue",
    )

    private fun normalizeHint(s: String?): String = (s ?: "")
        .trim()
        .lowercase()
        .replace('…', ' ')
        .replace(Regex("[.!?]+$"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun isLikelyPlaceholder(focused: AccessibilityNodeInfo, existing: String): Boolean {
        if (existing.isBlank()) return true
        if (focused.isShowingHintText) return true

        val normExisting = normalizeHint(existing)
        val normHint = normalizeHint(focused.hintText?.toString())
        if (normHint.isNotEmpty() && normExisting == normHint && focused.textSelectionStart <= 0) {
            return true
        }

        // Many apps (WhatsApp, Telegram, search bars) mirror placeholder into contentDescription
        val normDesc = normalizeHint(focused.contentDescription?.toString())
        if (normDesc.isNotEmpty() && normExisting == normDesc && focused.textSelectionStart <= 0) {
            return true
        }

        // If cursor is at start (0 or -1) and text matches a universal app placeholder, treat as empty!
        if (focused.textSelectionStart <= 0 && focused.textSelectionEnd <= 0) {
            if (normExisting in COMMON_PLACEHOLDERS) return true
            if (normExisting.startsWith("search ") || normExisting.startsWith("type ") ||
                normExisting.startsWith("enter ") || normExisting.startsWith("write ") ||
                normExisting.startsWith("add a ")
            ) {
                return true
            }
        }
        return false
    }

    private fun extractCaretScreenPoint(focused: AccessibilityNodeInfo, bounds: Rect?): PointF? {
        val d = resources.displayMetrics.density
        val existing = focused.text?.toString().orEmpty()
        val isHint = isLikelyPlaceholder(focused, existing)

        if (!isHint && existing.isNotEmpty()) {
            val rawSel = focused.textSelectionStart
            val selPos = if (rawSel in 0..existing.length) rawSel else existing.length
            val useRightEdge = selPos > 0
            val charIdx = if (useRightEdge) selPos - 1 else 0

            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, charIdx)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
            }
            val got = runCatching {
                focused.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, args)
            }.getOrDefault(false)

            if (got) {
                val parcelables = runCatching {
                    @Suppress("DEPRECATION")
                    focused.extras?.getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)
                }.getOrNull()
                val loc = parcelables?.firstOrNull() as? RectF
                if (loc != null && !loc.isEmpty && loc.left.isFinite() && loc.top.isFinite() && loc.bottom > loc.top) {
                    val x = if (useRightEdge) loc.right else loc.left
                    val y = loc.centerY()
                    if (x >= 0f && y >= 0f) return PointF(x, y)
                }
            }
        }

        // Smart fallback: left text-start edge of the editable box (NOT center of a wide screen box!)
        if (bounds != null && !bounds.isEmpty) {
            val x = (bounds.left + 18f * d).coerceAtMost(bounds.right.toFloat())
            val y = bounds.top + minOf(22f * d, bounds.height() / 2f)
            return PointF(x, y)
        }
        return null
    }

    fun computeLiveCaretPoint(): PointF? {
        refreshState()
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        if (!focused.isEditable || !focused.isFocusable || focused.isPassword) return null
        val bounds = Rect().also { focused.getBoundsInScreen(it) }.takeIf { !it.isEmpty }
        return extractCaretScreenPoint(focused, bounds)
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
        val caret = if (editable && !isPassword && focused != null) {
            extractCaretScreenPoint(focused, bounds)
        } else {
            null
        }

        CursorBridge.updateStates(
            cursorActive = editable && !isPassword,
            sensitive = isPassword,
            imeTop = imeTop,
            bounds = bounds,
            caret = caret,
        )
    }

    suspend fun insertDirectlyAtCursor(context: Context, text: String): Boolean = withContext(Dispatchers.Main) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext false

        refreshState()
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return@withContext false
        if (!focused.isEditable || !focused.isFocusable || focused.isPassword) {
            return@withContext false
        }

        val existing = focused.text?.toString().orEmpty()
        val isHintOnly = isLikelyPlaceholder(focused, existing)
        val rawStart = focused.textSelectionStart
        val rawEnd = focused.textSelectionEnd
        val selStart = if (isHintOnly) 0 else if (rawStart in 0..existing.length) rawStart else existing.length
        val selEnd = if (isHintOnly) 0 else if (rawEnd in selStart..existing.length) rawEnd else selStart
        val needLead = !isHintOnly && selStart > 0 && !existing[selStart - 1].isWhitespace()
        val toInsert = if (needLead) " $clean" else clean

        // 1. PREFERRED: Direct zero-clipboard insertion via ACTION_SET_TEXT + ACTION_SET_SELECTION
        //    (Zero "Copied to clipboard" popup, zero Gboard clipboard strip, matches Desktop SendInput!)
        val merged = if (isHintOnly) clean else existing.substring(0, selStart) + toInsert + existing.substring(selEnd)
        val directOk = focused.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
            },
        )
        if (directOk) {
            val newPos = (if (isHintOnly) clean.length else selStart + toInsert.length).coerceIn(0, merged.length)
            focused.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newPos)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newPos)
                },
            )
            return@withContext true
        }

        // 2. FALLBACK ONLY (rare custom WebViews/editors rejecting ACTION_SET_TEXT):
        //    Stealth ACTION_PASTE marked EXTRA_IS_SENSITIVE so Android 13+ hides the clipboard preview,
        //    then immediately restore previous clipboard (or clear it completely).
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previousClip = runCatching {
            if (clipboard.hasPrimaryClip()) clipboard.primaryClip else null
        }.getOrNull()

        val stealthClip = ClipData.newPlainText("TinyFlow", toInsert).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }
        clipboard.setPrimaryClip(stealthClip)
        delay(55L)

        val pasted = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        delay(180L)
        if (previousClip != null) {
            runCatching { clipboard.setPrimaryClip(previousClip) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { clipboard.clearPrimaryClip() }
        }
        pasted
    }
}
