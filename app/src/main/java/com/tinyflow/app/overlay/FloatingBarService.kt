package com.tinyflow.app.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.tinyflow.app.MainActivity
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.cursor.CursorBridge
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.DockSide
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import com.tinyflow.app.ime.TinyFlowVoiceImeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.random.Random

private enum class VoicePillState {
    IDLE,
    LISTENING,
    REFINING,
    PASTED,
    COPIED,
    ERROR,
}

/**
 * Floating VoiceInput pill faithfully implementing @molecule-lab-rushil/voice-input:
 * - Idle: 44x44dp rounded pill with p-2, 1dp border, and crisp Mic icon.
 * - Listening: smooth 400ms width expansion to rotating 16x16dp rounded-sm square (2s ease-in-out)
 *   + 12 staggered 2dp frequency bars (live amplitude reactive) + MM:SS timer.
 * - Refining: compact pill with rotating circular spinner arc + "Refining".
 * - Finish: high-speed 340ms curved fly-to-cursor particle/orb animation launching directly
 *   from the pill to the real focused cursor bounds (never slows down on long text!).
 */
class FloatingBarService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: TinyFlowPreferences
    private lateinit var db: TinyFlowDatabase
    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var asrEngine: TinyAsrEngine

    private var pillView: VoiceInputPillView? = null
    private var params: WindowManager.LayoutParams? = null
    private var widthAnimator: ValueAnimator? = null

    private var latestPrefs = TinyFlowPrefsState()
    private var uiState = VoicePillState.IDLE
    private var isAdded = false
    private var screenW = 1080
    private var screenH = 2200
    private var currentImeTopPx = -1
    private var lastCursorBounds: Rect? = null
    private var lastCaretPoint: PointF? = null
    private var timerJob: Job? = null
    private var liveStreamedWords = 0
    private var liveInsertedAny = false
    private var lastLivePushMs = 0L

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = TinyFlowPreferences(this)
        db = TinyFlowDatabase.getInstance(this)
        modelManager = TinyAsrModelManager(this)
        asrEngine = TinyAsrEngine(this, modelManager)

        refreshScreenSize()
        startAsForeground()
        _isRunning.value = true
        createOverlayPill()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshScreenSize()
        applyLayoutForState(uiState, animate = false)
    }

    override fun onDestroy() {
        _isRunning.value = false
        timerJob?.cancel()
        widthAnimator?.cancel()
        asrEngine.releaseAll()
        removeOverlayPill()
        super.onDestroy()
    }

    private fun refreshScreenSize() {
        val dm = resources.displayMetrics
        screenW = dm.widthPixels
        screenH = dm.heightPixels
    }

    private fun startAsForeground() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "TinyFlow Voice Button",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Keeps the TinyFlow voice button ready" }
        mgr.createNotificationChannel(ch)

        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, FloatingBarService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TinyFlow active")
            .setContentText(
                if (CursorBridge.supportsAccessibility && CursorBridge.isServiceEnabled())
                    "Voice button shows automatically when typing"
                else "Tap the floating mic anywhere to dictate"
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            combine(
                prefs.prefsFlow,
                CursorBridge.isCursorActive,
                CursorBridge.isSensitiveField,
                CursorBridge.imeTopPx,
                CursorBridge.cursorBounds,
            ) { p, cursorActive, sensitive, imeTop, bounds ->
                OverlaySnapshot(p, cursorActive, sensitive, imeTop, bounds, CursorBridge.caretPoint.value)
            }.collect { snap ->
                val posChanged = latestPrefs.dockSide != snap.prefs.dockSide ||
                    abs(latestPrefs.barYFraction - snap.prefs.barYFraction) > 0.01f ||
                    currentImeTopPx != snap.imeTop

                latestPrefs = snap.prefs
                currentImeTopPx = snap.imeTop
                if (snap.bounds != null) lastCursorBounds = Rect(snap.bounds)
                if (snap.caret != null) lastCaretPoint = PointF(snap.caret.x, snap.caret.y)

                pillView?.opacityFactor = snap.prefs.barOpacity / 100f
                pillView?.dockSide = snap.prefs.dockSide

                val shouldShow = when {
                    uiState != VoicePillState.IDLE -> true
                    !CursorBridge.supportsAccessibility -> true
                    !CursorBridge.isServiceEnabled() -> true
                    snap.sensitive -> false
                    !snap.prefs.onlyShowOnCursor -> true
                    else -> snap.cursorActive
                }
                pillView?.visibility = if (shouldShow) View.VISIBLE else View.GONE

                if (posChanged) {
                    applyLayoutForState(uiState, animate = false)
                }
            }
        }

        lifecycleScope.launch {
            asrEngine.liveAmplitude.collect { amp ->
                pillView?.amplitude = amp
            }
        }

        lifecycleScope.launch {
            CursorBridge.caretPoint.collect { pt ->
                if (pt != null) lastCaretPoint = PointF(pt.x, pt.y)
            }
        }

        // Optional: stream newly stabilized words directly to the cursor with fast grain animation as you speak
        lifecycleScope.launch {
            asrEngine.livePartial.collect { partial ->
                if (uiState != VoicePillState.LISTENING || !latestPrefs.liveAnimatedInsert) return@collect
                val words = partial.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val stableCount = words.size - 1
                val now = System.currentTimeMillis()
                if (stableCount > liveStreamedWords && (now - lastLivePushMs) >= 260L) {
                    val deltaRaw = words.subList(liveStreamedWords, stableCount).joinToString(" ")
                    liveStreamedWords = stableCount
                    lastLivePushMs = now
                    val delta = com.tinyflow.app.asr.LocalDictationRefiner.refine(
                        rawText = deltaRaw,
                        styleId = "style-clean",
                        autoPunctuation = false,
                        smartFormatting = latestPrefs.smartFormatting,
                        splitParagraphs = false,
                    ).trim().removeSuffix(".")
                    if (delta.isNotEmpty()) {
                        val sPt = getPillScreenCenter()
                        val ePt = getTargetCaretPoint()
                        launchDictationDuneFlight(sPt, ePt, delta, durationMs = 460L, compact = true)
                        delay(200L)
                        val ok = withContext(Dispatchers.Main) {
                            TinyFlowVoiceImeService.tryInsertAtCursor(delta)
                        } || CursorBridge.pasteAtCursor(this@FloatingBarService, delta)
                        if (ok) liveInsertedAny = true
                    }
                }
            }
        }
    }

    private fun getPillScreenCenter(): PointF {
        val pillLoc = IntArray(2)
        val pv = pillView
        val lp = params
        return if (pv != null && pv.isAttachedToWindow) {
            pv.getLocationOnScreen(pillLoc)
            PointF(pillLoc[0] + pv.width / 2f, pillLoc[1] + pv.height / 2f)
        } else if (lp != null) {
            PointF(lp.x + lp.width / 2f, lp.y + lp.height / 2f)
        } else {
            PointF(screenW - 80f, screenH * 0.5f)
        }
    }

    private fun getTargetCaretPoint(): PointF {
        val d = resources.displayMetrics.density
        val liveCaret = CursorBridge.getLiveCaretPoint() ?: lastCaretPoint
        val targetBounds = lastCursorBounds
        return when {
            liveCaret != null -> PointF(
                liveCaret.x.coerceIn(16f * d, screenW - 24f * d),
                liveCaret.y.coerceIn(28f * d, screenH - 28f * d),
            )
            targetBounds != null && !targetBounds.isEmpty -> PointF(
                (targetBounds.left + 18f * d).coerceIn(16f * d, screenW - 24f * d),
                (targetBounds.top + minOf(22f * d, targetBounds.height() / 2f)).coerceIn(28f * d, screenH - 28f * d),
            )
            else -> {
                val estY = if (currentImeTopPx > 0) currentImeTopPx - 56f else screenH * 0.58f
                PointF(screenW * 0.25f, estY)
            }
        }
    }

    private data class OverlaySnapshot(
        val prefs: TinyFlowPrefsState,
        val cursorActive: Boolean,
        val sensitive: Boolean,
        val imeTop: Int,
        val bounds: Rect?,
        val caret: PointF?,
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayPill() {
        if (!Settings.canDrawOverlays(this)) return
        val d = resources.displayMetrics.density
        val size = (IDLE_SIZE_DP * d).toInt()
        val edgePad = (12 * d).toInt()

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - size - edgePad
            y = (screenH * latestPrefs.barYFraction).toInt()
        }

        val view = VoiceInputPillView(this).apply {
            var startX = 0
            var startY = 0
            var downRawX = 0f
            var downRawY = 0f
            var moved = false

            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downRawX
                        val dy = ev.rawY - downRawY
                        if (abs(dx) > 10 || abs(dy) > 10) moved = true
                        if (moved) {
                            lp.x = (startX + dx.toInt()).coerceIn(0, screenW - lp.width)
                            val maxBottom = if (currentImeTopPx > 0) {
                                (currentImeTopPx - lp.height - (10 * d).toInt()).coerceAtLeast((80 * d).toInt())
                            } else {
                                screenH - lp.height - (36 * d).toInt()
                            }
                            lp.y = (startY + dy.toInt()).coerceIn((56 * d).toInt(), maxBottom)
                            runCatching { windowManager.updateViewLayout(this, lp) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            onPillClicked()
                        } else {
                            // Snap smoothly to Left or Right edge at ANY vertical height
                            val snapRight = (lp.x + lp.width / 2) >= screenW / 2
                            val side = if (snapRight) DockSide.RIGHT else DockSide.LEFT
                            val yFrac = (lp.y.toFloat() / screenH.coerceAtLeast(1)).coerceIn(0.08f, 0.88f)
                            latestPrefs = latestPrefs.copy(dockSide = side, barYFraction = yFrac)
                            lifecycleScope.launch { prefs.setDockPosition(side, yFrac) }
                            applyLayoutForState(uiState, animate = true)
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        params = lp
        pillView = view
        runCatching {
            windowManager.addView(view, lp)
            isAdded = true
            applyLayoutForState(VoicePillState.IDLE, animate = false)
        }
    }

    private fun removeOverlayPill() {
        val v = pillView ?: return
        if (isAdded) {
            runCatching { windowManager.removeView(v) }
            isAdded = false
        }
        pillView = null
    }

    private fun targetWidthPx(state: VoicePillState): Int {
        val d = resources.displayMetrics.density
        val wDp = when (state) {
            VoicePillState.IDLE -> IDLE_SIZE_DP
            VoicePillState.LISTENING -> LISTENING_W_DP
            VoicePillState.REFINING -> REFINING_W_DP
            VoicePillState.PASTED, VoicePillState.COPIED, VoicePillState.ERROR -> FEEDBACK_W_DP
        }
        return (wDp * d).toInt()
    }

    private fun targetXForWidth(w: Int): Int {
        val d = resources.displayMetrics.density
        val edgePad = (12 * d).toInt()
        return if (latestPrefs.dockSide == DockSide.RIGHT) screenW - w - edgePad else edgePad
    }

    private fun targetYForHeight(h: Int): Int {
        val d = resources.displayMetrics.density
        val desiredY = (screenH * latestPrefs.barYFraction).toInt().coerceIn(
            (56 * d).toInt(),
            screenH - h - (40 * d).toInt(),
        )
        return if (currentImeTopPx > 0) {
            val aboveIme = currentImeTopPx - h - (14 * d).toInt()
            minOf(desiredY, aboveIme).coerceAtLeast((56 * d).toInt())
        } else {
            desiredY
        }
    }

    private fun applyLayoutForState(state: VoicePillState, animate: Boolean) {
        val lp = params ?: return
        val v = pillView ?: return
        val d = resources.displayMetrics.density

        val h = (PILL_H_DP * d).toInt()
        val endW = targetWidthPx(state)
        val endX = targetXForWidth(endW)
        val endY = targetYForHeight(h)

        v.state = state
        v.dockSide = latestPrefs.dockSide
        widthAnimator?.cancel()

        if (!animate || !isAdded) {
            lp.width = endW
            lp.height = h
            lp.x = endX
            lp.y = endY
            v.expandFraction = if (state == VoicePillState.LISTENING) 1f else 0f
            runCatching { windowManager.updateViewLayout(v, lp) }
            return
        }

        val startW = lp.width
        val startX = lp.x
        val startY = lp.y
        val startExpand = v.expandFraction
        val endExpand = if (state == VoicePillState.LISTENING) 1f else 0f

        widthAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L // mirrors VoiceInput's layout transition duration (~0.4s)
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedFraction
                lp.width = (startW + (endW - startW) * f).toInt()
                lp.height = h
                lp.x = (startX + (endX - startX) * f).toInt()
                lp.y = (startY + (endY - startY) * f).toInt()
                v.expandFraction = startExpand + (endExpand - startExpand) * f
                if (isAdded) {
                    runCatching { windowManager.updateViewLayout(v, lp) }
                }
            }
            start()
        }
    }

    private fun onPillClicked() {
        when (uiState) {
            VoicePillState.IDLE -> startDictation()
            VoicePillState.LISTENING -> finishAndPaste()
            else -> Unit
        }
    }

    private fun startDictation() {
        if (!modelManager.hasAnySpeechPack() || !modelManager.hasRequiredHelpers()) {
            hapticTick()
            Toast.makeText(this, "Download a language in TinyFlow first", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        hapticTick()
        lifecycleScope.launch {
            val vocab = db.libraryDao().observeVocabulary().first()
            val ok = asrEngine.startListening(
                preferredLanguage = latestPrefs.activeLanguageCode,
                fallbackLanguage = latestPrefs.lastConfidentLanguage,
                threads = latestPrefs.tinyAsrThreads,
                usePara = latestPrefs.tinyParEnabled,
                dictionaryTerms = vocab,
            )
            if (ok) {
                liveStreamedWords = 0
                liveInsertedAny = false
                lastLivePushMs = 0L
                uiState = VoicePillState.LISTENING
                pillView?.elapsedSeconds = 0
                applyLayoutForState(VoicePillState.LISTENING, animate = true)
                timerJob?.cancel()
                timerJob = lifecycleScope.launch {
                    var secs = 0
                    while (isActive && uiState == VoicePillState.LISTENING) {
                        delay(1000L)
                        secs++
                        pillView?.elapsedSeconds = secs
                    }
                }
            } else {
                uiState = VoicePillState.ERROR
                applyLayoutForState(VoicePillState.ERROR, animate = true)
                delay(750)
                uiState = VoicePillState.IDLE
                applyLayoutForState(VoicePillState.IDLE, animate = true)
            }
        }
    }

    private fun finishAndPaste() {
        hapticTick()
        timerJob?.cancel()
        val refineStartMs = System.currentTimeMillis()
        uiState = VoicePillState.REFINING
        applyLayoutForState(VoicePillState.REFINING, animate = true)

        lifecycleScope.launch {
            val snippets = db.libraryDao().observeSnippets().first()
            val vocab = db.libraryDao().observeVocabulary().first()
            val result = asrEngine.stopAndTranscribe(
                preferredLanguage = latestPrefs.activeLanguageCode,
                styleId = latestPrefs.activeStyleId,
                autoPunctuation = latestPrefs.autoPunctuation,
                smartFormatting = latestPrefs.smartFormatting,
                usePara = latestPrefs.tinyParEnabled,
                fullContextPass = latestPrefs.fullContextPass,
                threads = latestPrefs.tinyAsrThreads,
                snippets = snippets,
                dictionaryTerms = vocab,
            )

            if (result.refinedText.isNotBlank()) {
                val finalWords = result.refinedText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val textToSend = when {
                    liveInsertedAny && liveStreamedWords > 0 && finalWords.size > liveStreamedWords ->
                        finalWords.drop(liveStreamedWords).joinToString(" ").trim()
                    liveInsertedAny && liveStreamedWords >= finalWords.size -> ""
                    else -> result.refinedText
                }

                // Short crisp visual beat so the pill fills with swirling scramble glyphs
                val elapsedRefine = System.currentTimeMillis() - refineStartMs
                if (elapsedRefine < 220L) {
                    delay(220L - elapsedRefine)
                }

                var feedbackDelay = 380L
                if (textToSend.isNotEmpty()) {
                    val startPt = getPillScreenCenter()
                    val endPt = getTargetCaretPoint()

                    // Adaptive duration matched 1:1 with Desktop
                    val wordCount = textToSend.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                    val durationMs = (680L + wordCount * 38L).coerceIn(720L, 1550L)

                    // Launch Dictation Dune scramble-grain flight pill -> EXACT cursor pixel!
                    launchDictationDuneFlight(startPt, endPt, textToSend, durationMs, compact = false)

                    // Insert directly at cursor as grains arrive & sharpen (matched to Desktop timing!)
                    val insertDelayMs = minOf(680L, (durationMs * 0.58f).toLong())
                    delay(insertDelayMs)

                    // Zero-clipboard direct insertion FIRST (IME InputConnection -> Accessibility ACTION_SET_TEXT)
                    val inserted = withContext(Dispatchers.Main) {
                        TinyFlowVoiceImeService.tryInsertAtCursor(textToSend)
                    } || CursorBridge.pasteAtCursor(this@FloatingBarService, textToSend)

                    if (inserted) {
                        uiState = VoicePillState.PASTED
                        applyLayoutForState(VoicePillState.PASTED, animate = true)
                    } else {
                        val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", result.refinedText))
                        uiState = VoicePillState.COPIED
                        applyLayoutForState(VoicePillState.COPIED, animate = true)
                    }
                    feedbackDelay = (durationMs * 0.45f).toLong().coerceIn(360L, 620L)
                } else {
                    uiState = VoicePillState.PASTED
                    applyLayoutForState(VoicePillState.PASTED, animate = true)
                }

                db.dictationDao().insert(
                    DictationEntity(
                        createdAtMillis = System.currentTimeMillis(),
                        durationSec = result.durationSec,
                        rawText = result.rawText,
                        refinedText = result.refinedText,
                        styleName = latestPrefs.activeStyleId.removePrefix("style-").replaceFirstChar { it.uppercaseChar() },
                        modelName = result.engineLabel,
                        languageCode = result.detectedLanguage,
                        wordCount = result.wordCount,
                    )
                )
                prefs.setLastConfidentLanguage(result.detectedLanguage)
                delay(feedbackDelay)
            } else {
                uiState = VoicePillState.ERROR
                applyLayoutForState(VoicePillState.ERROR, animate = true)
                delay(650)
            }

            uiState = VoicePillState.IDLE
            applyLayoutForState(VoicePillState.IDLE, animate = true)
        }
    }

    /**
     * Full-screen non-touchable transparent Dictation Dune overlay:
     * Streams pixel-sampled ASCII scramble grains (RAMP + DUST) upward like flowing water
     * from the pill mound along exact e = 1 - (1 - u^1.4)^2.3 Bezier arcs directly to the
     * active cursor area, landing with settle jitter and sharpening from blur into text.
     */
    private fun launchDictationDuneFlight(
        start: PointF,
        end: PointF,
        text: String,
        durationMs: Long,
        compact: Boolean = false,
    ) {
        if (!Settings.canDrawOverlays(this)) return
        val flyView = DictationDuneFlightView(this, start, end, text, durationMs, compact)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { windowManager.addView(flyView, lp) }.onSuccess {
            flyView.start {
                runCatching { windowManager.removeView(flyView) }
            }
        }
    }

    private fun hapticTick() {
        if (!latestPrefs.hapticsEnabled) return
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vib.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    companion object {
        private const val CHANNEL_ID = "tinyflow_voice_pill_ch"
        private const val NOTIF_ID = 4401
        const val ACTION_STOP = "com.tinyflow.app.ACTION_STOP_BAR"

        private const val IDLE_SIZE_DP = 48f
        private const val PILL_H_DP = 48f
        private const val LISTENING_W_DP = 186f
        private const val REFINING_W_DP = 196f
        private const val FEEDBACK_W_DP = 122f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}

/**
 * Shared Louis Studios Dictation Dune noise, glyph ramp & easing helpers.
 */
private object DictationDune {
    const val RAMP = "/|()1?jtfrxnuvczYUJCLQ0OZmwqpdbkhao*#MW&8%B@$"
    const val DUST = ";:+~=-'"

    private val NOISE = FloatArray(512).also { arr ->
        var s = 1234567L
        for (i in 0 until 512) {
            s = (s * 1664525L + 1013904223L) and 0xFFFFFFFFL
            arr[i] = s.toFloat() / 4294967296f
        }
    }

    fun nh(i: Int, j: Int, k: Int): Float = NOISE[(i * 73 + j * 151 + k * 211) and 511]

    fun noise3(x: Float, y: Float, z: Float): Float {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val zi = floor(z).toInt()
        var fx = x - xi
        var fy = y - yi
        var fz = z - zi
        fx = fx * fx * (3f - 2f * fx)
        fy = fy * fy * (3f - 2f * fy)
        fz = fz * fz * (3f - 2f * fz)
        val a = nh(xi, yi, zi) + (nh(xi + 1, yi, zi) - nh(xi, yi, zi)) * fx
        val b = nh(xi, yi + 1, zi) + (nh(xi + 1, yi + 1, zi) - nh(xi, yi + 1, zi)) * fx
        val c = nh(xi, yi, zi + 1) + (nh(xi + 1, yi, zi + 1) - nh(xi, yi, zi + 1)) * fx
        val d = nh(xi, yi + 1, zi + 1) + (nh(xi + 1, yi + 1, zi + 1) - nh(xi, yi + 1, zi + 1)) * fx
        val e = a + (b - a) * fy
        val f = c + (d - c) * fy
        return e + (f - e) * fz
    }

    fun clamp01(v: Float): Float = when {
        v < 0f -> 0f
        v > 1f -> 1f
        else -> v
    }

    fun smooth(a: Float, b: Float, v: Float): Float {
        val t = clamp01((v - a) / (b - a))
        return t * t * (3f - 2f * t)
    }
}

/**
 * Exact native recreation of @molecule-lab-rushil/voice-input + live Dictation Dune
 * ASCII scramble-glyph mound inside the pill during LISTENING & REFINING.
 */
private class VoiceInputPillView(context: Context) : View(context) {

    var state: VoicePillState = VoicePillState.IDLE
        set(value) {
            if (value == VoicePillState.LISTENING && field != VoicePillState.LISTENING) {
                listenStartMs = System.currentTimeMillis()
                barElapsedSec = 0f
            }
            field = value
            invalidate()
        }

    var dockSide: DockSide = DockSide.RIGHT

    var expandFraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var amplitude: Float = 0f
        set(value) {
            field = field * 0.45f + value * 0.55f
            if (state == VoicePillState.LISTENING) invalidate()
        }

    var elapsedSeconds: Int = 0
        set(value) {
            field = value
            if (state == VoicePillState.LISTENING) invalidate()
        }

    var opacityFactor: Float = 0.95f
        set(value) {
            field = value.coerceIn(0.45f, 1f)
            invalidate()
        }

    private var rotPhase = 0f
    private var barElapsedSec = 0f
    private var listenStartMs = 0L
    private val pillStartMs = System.currentTimeMillis()
    private val rect = RectF()
    private val sqRect = RectF()
    private val micPath = Path()
    private val clipPath = Path()

    // Exact 12 independent keyframe bars matching @molecule-lab-rushil/voice-input:
    // height: [2, 3 + Math.random()*10, 3 + Math.random()*5, 2], duration: 1s, delay: i*0.05s
    private val barH1 = FloatArray(12) { 3f + Random.nextFloat() * 10f }
    private val barH2 = FloatArray(12) { 3f + Random.nextFloat() * 5f }

    private fun easeInOut(t: Float): Float {
        return if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f
    }

    private fun halfTurnEase(phase: Float): Float {
        return if (phase < 0.5f) {
            180f * easeInOut(phase * 2f)
        } else {
            180f + 180f * easeInOut((phase - 0.5f) * 2f)
        }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val rotateAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            rotPhase = it.animatedFraction
            if (state == VoicePillState.LISTENING || state == VoicePillState.REFINING) {
                invalidate()
            }
        }
    }

    private val barAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            if (listenStartMs == 0L) listenStartMs = System.currentTimeMillis()
            barElapsedSec = (System.currentTimeMillis() - listenStartMs) / 1000f
            if (state == VoicePillState.LISTENING || state == VoicePillState.REFINING) invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rotateAnim.start()
        barAnim.start()
    }

    override fun onDetachedFromWindow() {
        rotateAnim.cancel()
        barAnim.cancel()
        super.onDetachedFromWindow()
    }

    private fun drawPillDune(canvas: Canvas, d: Float, radius: Float, isRefining: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cw = (if (isRefining) 5.6f else 6.0f) * d
        val ch = (if (isRefining) 7.8f else 8.2f) * d
        val cols = (w / cw).toInt() + 1
        val rows = (h / ch).toInt() + 1
        val level = if (isRefining) 1.0f else (0.20f + minOf(0.75f, amplitude * 0.72f))
        val nowSec = (System.currentTimeMillis() - pillStartMs) / 1000f
        val tz = nowSec * (if (isRefining) 3.5f else 1.7f)

        glyphPaint.textSize = (if (isRefining) 8.2f else 7.6f) * d
        val ramp = DictationDune.RAMP
        val dust = DictationDune.DUST
        val rampLen = ramp.length

        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        for (i in 0 until cols) {
            val x = i * cw + cw * 0.5f
            val u = abs(x - w / 2f) / (w * 0.52f)
            val wave = if (isRefining) {
                0.92f + 0.18f * DictationDune.noise3(i * 0.28f, tz * 0.95f, 2.1f)
            } else {
                maxOf(0f, 1f - u * 0.9f) * (0.65f + 0.45f * (DictationDune.noise3(x * 0.035f / d, tz * 0.85f, 3.7f) - 0.5f))
            }
            val maxR = rows * level * wave

            for (j in 0 until rows) {
                val y = h - j * ch - ch * 0.25f
                val n = DictationDune.clamp01((DictationDune.noise3(i * 1.65f, j * 1.3f + 20f, tz) - 0.5f) * 1.7f + 0.5f)
                if (j <= maxR) {
                    val v = DictationDune.clamp01((maxR - j + 0.65f) / (if (isRefining) 2.4f else 1.6f))
                    val idx = minOf(rampLen - 1, ((v * 0.74f + n * 0.26f) * rampLen).toInt())
                    val a = ((if (isRefining) 0.34f + 0.58f * v else 0.14f + 0.40f * v) * 255f).toInt().coerceIn(0, 245)
                    glyphPaint.color = if (isRefining) {
                        if (n > 0.62f) Color.argb(a, 56, 189, 248) else Color.argb(a, 237, 237, 237)
                    } else {
                        Color.argb(a, 56, 189, 248)
                    }
                    canvas.drawText(ramp[idx].toString(), x, y, glyphPaint)
                } else if (j - maxR < 1.8f && DictationDune.nh(i, j, (tz * 2.5f).toInt()) > 0.88f) {
                    glyphPaint.color = Color.argb(76, 237, 237, 237)
                    canvas.drawText(dust[(i * 7 + j * 3) % dust.length].toString(), x, y, glyphPaint)
                }
            }
        }
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val pad = 1.5f * d
        rect.set(pad, pad, width - pad, height - pad)
        val radius = rect.height() / 2f

        val alpha = (opacityFactor * 246).toInt().coerceIn(120, 248)
        bgPaint.color = Color.argb(alpha, 18, 18, 22)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        borderPaint.strokeWidth = 1.25f * d
        borderPaint.color = when (state) {
            VoicePillState.LISTENING -> Color.argb(215, 56, 189, 248)
            VoicePillState.REFINING -> Color.argb(175, 237, 237, 237)
            VoicePillState.PASTED, VoicePillState.COPIED -> Color.parseColor("#34D399")
            VoicePillState.ERROR -> Color.parseColor("#FB7185")
            VoicePillState.IDLE -> Color.argb(140, 148, 163, 184)
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cy = height / 2f
        val cx = width / 2f

        when (state) {
            VoicePillState.IDLE -> {
                strokePaint.color = Color.parseColor("#EDEDED")
                strokePaint.strokeWidth = 1.9f * d
                val capW = 3.1f * d
                val capH = 5.4f * d
                sqRect.set(cx - capW, cy - capH - 1.5f * d, cx + capW, cy + 2.3f * d)
                canvas.drawRoundRect(sqRect, capW, capW, strokePaint)

                micPath.reset()
                micPath.addArc(
                    cx - 6.0f * d, cy - 3.3f * d,
                    cx + 6.0f * d, cy + 6.3f * d,
                    0f, 180f,
                )
                canvas.drawPath(micPath, strokePaint)
                canvas.drawLine(cx, cy + 6.3f * d, cx, cy + 9.0f * d, strokePaint)
                canvas.drawLine(cx - 3.1f * d, cy + 9.0f * d, cx + 3.1f * d, cy + 9.0f * d, strokePaint)
            }

            VoicePillState.LISTENING -> {
                // Live shimmering Dictation Dune glyph mound at bottom of the pill
                drawPillDune(canvas, d, radius, isRefining = false)

                // Left 24x24dp slot: w-4 h-4 rounded-sm rotating [0, 180, 360] half-turn easeInOut
                val slotCx = 24f * d
                val halfSq = 7.5f * d
                canvas.save()
                canvas.rotate(halfTurnEase(rotPhase), slotCx, cy)
                primaryPaint.color = Color.parseColor("#38BDF8")
                sqRect.set(slotCx - halfSq, cy - halfSq, slotCx + halfSq, cy + halfSq)
                canvas.drawRoundRect(sqRect, 3.0f * d, 3.0f * d, primaryPaint)
                canvas.restore()

                val contentAlpha = (expandFraction * 255).toInt().coerceIn(0, 255)
                if (contentAlpha > 15) {
                    canvas.save()
                    canvas.clipRect(38f * d, 0f, width - 8f * d, height.toFloat())

                    // 12 independent [2, 3+r1*10, 3+r2*5, 2] keyframe bars (delay = i*0.05s, dur = 1s)
                    val barCount = 12
                    val barW = 2.0f * d
                    val gap = 2.5f * d
                    var bx = 44f * d
                    val boost = 0.55f + 0.85f * amplitude.coerceIn(0f, 1f)
                    primaryPaint.color = Color.argb(contentAlpha, 237, 237, 237)
                    for (i in 0 until barCount) {
                        val t = barElapsedSec - i * 0.05f
                        val hDp = if (t < 0f) {
                            2f
                        } else {
                            val cyc = t % 1.0f
                            val h1 = barH1[i] * boost
                            val h2 = barH2[i] * boost
                            when {
                                cyc < 1f / 3f -> 2f + (h1 - 2f) * easeInOut(cyc * 3f)
                                cyc < 2f / 3f -> h1 + (h2 - h1) * easeInOut((cyc - 1f / 3f) * 3f)
                                else -> h2 + (2f - h2) * easeInOut((cyc - 2f / 3f) * 3f)
                            }
                        }
                        val h = hDp.coerceIn(2f, 18f) * d
                        canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, primaryPaint)
                        bx += barW + gap
                    }

                    val mins = elapsedSeconds / 60
                    val secs = elapsedSeconds % 60
                    timerPaint.color = Color.argb(contentAlpha, 203, 213, 225)
                    timerPaint.textSize = 11.5f * d
                    canvas.drawText(String.format("%02d:%02d", mins, secs), width - 30f * d, cy + 4f * d, timerPaint)

                    canvas.restore()
                }
            }

            VoicePillState.REFINING -> {
                // Fill the ENTIRE floating pill with swirling Dictation Dune scramble glyphs!
                drawPillDune(canvas, d, radius, isRefining = true)

                val spinnerCx = cx - 28f * d
                val spinAngle = (rotPhase * 720f) % 360f
                strokePaint.color = Color.parseColor("#EDEDED")
                strokePaint.strokeWidth = 2.2f * d
                sqRect.set(spinnerCx - 7.5f * d, cy - 7.5f * d, spinnerCx + 7.5f * d, cy + 7.5f * d)
                canvas.drawArc(sqRect, spinAngle, 250f, false, strokePaint)

                labelPaint.textSize = 13f * d
                labelPaint.color = Color.parseColor("#FFFFFF")
                labelPaint.setShadowLayer(6f * d, 0f, 1f * d, Color.argb(230, 0, 0, 0))
                canvas.drawText("Refining", cx + 10f * d, cy + 4.5f * d, labelPaint)
                labelPaint.clearShadowLayer()
            }

            VoicePillState.PASTED -> {
                labelPaint.textSize = 12.5f * d
                labelPaint.color = Color.parseColor("#34D399")
                canvas.drawText("Pasted ✓", cx, cy + 4.5f * d, labelPaint)
            }

            VoicePillState.COPIED -> {
                labelPaint.textSize = 12.5f * d
                labelPaint.color = Color.parseColor("#34D399")
                canvas.drawText("Copied ✓", cx, cy + 4.5f * d, labelPaint)
            }

            VoicePillState.ERROR -> {
                labelPaint.textSize = 12f * d
                labelPaint.color = Color.parseColor("#FB7185")
                canvas.drawText("No speech", cx, cy + 4.5f * d, labelPaint)
            }
        }
    }
}

/**
 * Full-screen non-touchable Dictation Dune flowing-water grain flight:
 * Samples real letter pixels of the dictated preview text, launches up to 240 ASCII scramble
 * grains (RAMP + DUST) out of the floating pill mound along exact cubic-bezier curves
 * (e = 1 - (1 - u^1.4)^2.3), draws motion-blur streaks, settles with exponential jitter,
 * and sharpens smeared preview text directly at the cursor position.
 */
private class DictationDuneFlightView(
    context: Context,
    private val start: PointF,
    private val end: PointF,
    rawText: String,
    durationMs: Long,
    private val compact: Boolean = false,
) : View(context) {

    private class Grain(
        val sx: Float,
        val sy: Float,
        val cx: Float,
        val cy: Float,
        val tx: Float,
        val ty: Float,
        val t0: Float,
        val dur: Float,
        val jx: Float,
        val jy: Float,
        val ch: String,
        val isCyan: Boolean,
    )

    private val d = resources.displayMetrics.density
    private val preview: String = rawText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(7).joinToString(" ").take(42)
    private val durSec: Float = (durationMs / 1000f).coerceIn(if (compact) 0.40f else 0.72f, 1.55f)
    private val totalSec: Float = durSec + 0.42f
    private var elapsedSec: Float = 0f

    private val grains = mutableListOf<Grain>()
    private var boxLeft = end.x
    private var boxTop = end.y
    private var textH = 28f * d
    private val textPx = 16f * d

    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 9.2f * d
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * d
    }
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = textPx
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val smearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = textPx
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            maskFilter = BlurMaskFilter(3.6f * d, BlurMaskFilter.Blur.NORMAL)
        }
    }

    private val pa = FloatArray(2)
    private val pb = FloatArray(2)
    private val winLoc = IntArray(2)
    private var offsetX = 0f
    private var offsetY = 0f

    init {
        buildGrains()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Align screen-absolute caret/pill coords perfectly with this overlay window origin
        getLocationOnScreen(winLoc)
        offsetX = -winLoc[0].toFloat()
        offsetY = -winLoc[1].toFloat()
    }

    private fun gauss(): Float = (Random.nextFloat() + Random.nextFloat() + Random.nextFloat() - 1.5f) / 1.5f

    private fun buildGrains() {
        val dm = resources.displayMetrics
        val swScreen = dm.widthPixels.toFloat()
        val shScreen = dm.heightPixels.toFloat()
        val safePreview = preview.ifEmpty { "text" }

        val gStep = 2.6f * d
        val measuredW = previewPaint.measureText(safePreview)
        val textW = measuredW.coerceIn(60f * d, 320f * d)
        textH = 26f * d

        val sw = (textW / gStep).toInt().coerceAtLeast(8) + 2
        val sh = (textH / gStep).toInt().coerceAtLeast(6) + 2

        val samp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val sc = Canvas(samp)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = textPx / gStep
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val fm = sp.fontMetrics
        val baseY = (sh - (fm.descent + fm.ascent)) / 2f
        sc.drawText(safePreview, 1f, baseY, sp)

        val pixels = IntArray(sw * sh)
        samp.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        samp.recycle()

        val ptsX = mutableListOf<Float>()
        val ptsY = mutableListOf<Float>()
        for (py in 0 until sh) {
            val rowOff = py * sw
            for (px in 0 until sw) {
                if (((pixels[rowOff + px] ushr 24) and 0xFF) > 72) {
                    ptsX.add(px * gStep)
                    ptsY.add(py * gStep)
                }
            }
        }

        val maxG = if (compact) 85 else 240
        val count = ptsX.size
        val pickIndices: List<Int> = if (count > maxG) {
            List(maxG) { k -> (((k + Random.nextFloat()) / maxG) * count).toInt().coerceIn(0, count - 1) }
        } else if (count > 0) {
            (0 until count).toList()
        } else {
            List(70) { k ->
                ptsX.add((k / 70f) * textW)
                ptsY.add(textH / 2f + gauss() * 4f * d)
                k
            }
        }

        boxLeft = (end.x - 4f * d).coerceIn(18f * d, (swScreen - textW - 18f * d).coerceAtLeast(18f * d))
        boxTop = (end.y - textH / 2f).coerceIn(24f * d, (shScreen - textH - 24f * d).coerceAtLeast(24f * d))

        val ramp = DictationDune.RAMP
        val dust = DictationDune.DUST
        for (idx in pickIndices) {
            val lx = ptsX[idx]
            val ly = ptsY[idx]
            val tx = boxLeft + lx
            val ty = boxTop + ly
            val sx = start.x + gauss() * 38f * d
            val sy = start.y + gauss() * 12f * d
            val lead = (lx / maxOf(1f, textW)).coerceIn(0f, 1f)
            val dist = hypot(tx - sx, ty - sy)
            val isDust = Random.nextFloat() > 0.82f
            val ch = if (isDust) {
                dust[Random.nextInt(dust.length)].toString()
            } else {
                ramp[Random.nextInt(ramp.length)].toString()
            }
            val cx = sx + (tx - sx) * (0.22f + 0.24f * Random.nextFloat()) + gauss() * 18f * d
            val cy = minOf(sy, ty) - 42f * d - minOf(115f * d, dist * 0.16f) + gauss() * 16f * d

            grains.add(
                Grain(
                    sx = sx, sy = sy, cx = cx, cy = cy, tx = tx, ty = ty,
                    t0 = lead * (durSec * 0.28f) + Random.nextFloat() * (durSec * 0.16f),
                    dur = durSec * 0.34f + (dist / swScreen.coerceAtLeast(1f)) * 0.14f + Random.nextFloat() * 0.08f,
                    jx = gauss() * 5.0f * d,
                    jy = gauss() * 2.5f * d,
                    ch = ch,
                    isCyan = Random.nextFloat() <= 0.38f,
                )
            )
        }
    }

    private fun grainPos(g: Grain, t: Float, out: FloatArray): Int {
        val u = (t - g.t0) / g.dur
        if (u >= 1f) {
            val k = 1f - exp(-(t - g.t0 - g.dur) * 13f)
            out[0] = g.tx + g.jx * (1f - k)
            out[1] = g.ty + g.jy * (1f - k)
            return 2
        }
        if (u <= 0f) {
            out[0] = g.sx
            out[1] = g.sy
            return 0
        }
        // Exact Louis Studios Dictation Dune easing curve: e = 1 - (1 - u^1.4)^2.3
        val e = 1f - (1f - u.pow(1.4f)).coerceIn(0f, 1f).pow(2.3f)
        val a = (1f - e) * (1f - e)
        val b = 2f * (1f - e) * e
        val c = e * e
        out[0] = a * g.sx + b * g.cx + c * (g.tx + g.jx)
        out[1] = a * g.sy + b * g.cy + c * (g.ty + g.jy)
        return 1
    }

    fun start(onDone: () -> Unit) {
        ValueAnimator.ofFloat(0f, totalSec).apply {
            duration = (totalSec * 1000f).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                elapsedSec = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onDone()
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val t = elapsedSec
        val fadeOut = 1f - DictationDune.smooth(durSec + 0.08f, totalSec, t)
        val dotFade = 1f - DictationDune.smooth(durSec * 0.72f, durSec + 0.06f, t)

        canvas.save()
        canvas.translate(offsetX, offsetY)

        // 1) Flowing water scramble grains + motion-blur streaks
        for (i in 0 until grains.size) {
            val g = grains[i]
            val st = grainPos(g, t, pa)
            if (st == 0) continue
            val r = if (g.isCyan) 56 else 237
            val gr = if (g.isCyan) 189 else 237
            val b = if (g.isCyan) 248 else 237

            if (st == 1) {
                grainPos(g, t - 0.014f, pb)
                val sp = hypot(pa[0] - pb[0], pa[1] - pb[1])
                if (sp > 1.8f * d) {
                    val sa = (minOf(0.42f, 0.1f + sp / (26f * d)) * 255f).toInt().coerceIn(0, 140)
                    streakPaint.color = Color.argb(sa, r, gr, b)
                    canvas.drawLine(pb[0], pb[1], pa[0], pa[1], streakPaint)
                }
                grainPaint.color = Color.argb(235, r, gr, b)
                canvas.drawText(g.ch, pa[0], pa[1], grainPaint)
            } else if (dotFade > 0.01f) {
                dotPaint.color = Color.argb((0.85f * dotFade * 255f).toInt().coerceIn(0, 230), r, gr, b)
                canvas.drawRect(pa[0] - 1.0f * d, pa[1] - 1.0f * d, pa[0] + 1.0f * d, pa[1] + 1.0f * d, dotPaint)
            }
        }

        // 2) Smear-to-sharp preview text emerging right at the cursor as grains land!
        val textOp = DictationDune.smooth(durSec * 0.56f, durSec * 0.84f, t) * fadeOut
        val blurAmt = 1f - DictationDune.smooth(durSec * 0.65f, durSec * 0.96f, t)
        if (textOp > 0.02f && preview.isNotEmpty()) {
            val fm = previewPaint.fontMetrics
            val textBaseY = boxTop + (textH - (fm.descent + fm.ascent)) / 2f
            if (blurAmt > 0.05f) {
                val sa = (textOp * blurAmt * 210f).toInt().coerceIn(0, 210)
                smearPaint.color = Color.argb(sa, 237, 237, 237)
                canvas.drawText(preview, boxLeft + 2f * d, textBaseY, smearPaint)
            }
            val ca = (textOp * (1f - blurAmt * 0.65f) * 255f).toInt().coerceIn(0, 255)
            previewPaint.color = Color.argb(ca, 237, 237, 237)
            canvas.drawText(preview, boxLeft + 2f * d, textBaseY, previewPaint)
        }

        // 3) Soft emerald arrival ring right at cursor
        val glowT = DictationDune.smooth(durSec * 0.58f, durSec * 0.95f, t)
        if (glowT > 0f && fadeOut > 0f) {
            ringPaint.color = Color.argb((0.36f * glowT * fadeOut * 255f).toInt().coerceIn(0, 120), 52, 211, 153)
            canvas.drawCircle(end.x, end.y, (6f + glowT * 20f) * d, ringPaint)
        }
        canvas.restore()
    }
}
