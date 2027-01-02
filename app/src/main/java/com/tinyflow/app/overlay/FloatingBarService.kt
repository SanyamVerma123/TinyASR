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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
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
import kotlin.math.sin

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
    private var timerJob: Job? = null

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
                OverlaySnapshot(p, cursorActive, sensitive, imeTop, bounds)
            }.collect { snap ->
                val posChanged = latestPrefs.dockSide != snap.prefs.dockSide ||
                    abs(latestPrefs.barYFraction - snap.prefs.barYFraction) > 0.01f ||
                    currentImeTopPx != snap.imeTop

                latestPrefs = snap.prefs
                currentImeTopPx = snap.imeTop
                if (snap.bounds != null) lastCursorBounds = Rect(snap.bounds)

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
    }

    private data class OverlaySnapshot(
        val prefs: TinyFlowPrefsState,
        val cursorActive: Boolean,
        val sensitive: Boolean,
        val imeTop: Int,
        val bounds: Rect?,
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
                // Capture pill origin before animation
                val lp = params
                val startPt = if (lp != null) {
                    PointF(lp.x + lp.width / 2f, lp.y + lp.height / 2f)
                } else {
                    PointF(screenW - 80f, screenH * 0.5f)
                }

                val pasted = CursorBridge.pasteAtCursor(this@FloatingBarService, result.refinedText) ||
                    withContext(Dispatchers.Main) {
                        TinyFlowVoiceImeService.tryInsertAtCursor(result.refinedText)
                    }

                // Target real cursor bounds if known, else center-above-keyboard area
                val targetBounds = lastCursorBounds
                val endPt = if (targetBounds != null && !targetBounds.isEmpty) {
                    PointF(
                        targetBounds.centerX().toFloat().coerceIn(screenW * 0.15f, screenW * 0.85f),
                        targetBounds.centerY().toFloat().coerceIn(screenH * 0.12f, screenH * 0.88f),
                    )
                } else {
                    val estY = if (currentImeTopPx > 0) currentImeTopPx - 48f else screenH * 0.58f
                    PointF(screenW * 0.5f, estY)
                }

                // Fire ultra-fast fly-to-cursor Bezier animation (constant 340ms regardless of text length!)
                launchFlyToCursorAnimation(startPt, endPt, success = pasted)

                if (pasted) {
                    uiState = VoicePillState.PASTED
                    applyLayoutForState(VoicePillState.PASTED, animate = true)
                } else {
                    // Cursor vanished or standard mode -> copy straight to clipboard
                    val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", result.refinedText))
                    uiState = VoicePillState.COPIED
                    applyLayoutForState(VoicePillState.COPIED, animate = true)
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
                delay(520)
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
     * Spawns a lightweight transparent non-touchable overlay that flies a sleek glowing
     * mini-orb + condensed text streaks along a curved Bezier path straight from the floating
     * pill to the cursor in 340ms — zero lag even for very long transcripts!
     */
    private fun launchFlyToCursorAnimation(start: PointF, end: PointF, success: Boolean) {
        if (!Settings.canDrawOverlays(this)) return
        val flyView = FlyToCursorView(this, start, end, success)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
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

        private const val IDLE_SIZE_DP = 44f
        private const val PILL_H_DP = 44f
        private const val LISTENING_W_DP = 174f
        private const val REFINING_W_DP = 118f
        private const val FEEDBACK_W_DP = 118f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}

/**
 * Exact native recreation of @molecule-lab-rushil/voice-input:
 * - p-2 rounded-full border container
 * - 24x24dp left icon slot: Mic (idle) / 16x16dp rounded-sm rotating square (listening, 2s easeInOut)
 * - 12 frequency bars (w-0.5 = 2dp, gap-0.5 = 2dp, staggered 50ms) + MM:SS timer (w-10 = 40dp)
 */
private class VoiceInputPillView(context: Context) : View(context) {

    var state: VoicePillState = VoicePillState.IDLE
        set(value) {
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
    private var barPhase = 0f
    private val rect = RectF()
    private val sqRect = RectF()
    private val micPath = Path()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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

    // Exact 2000ms ease-in-out rotation matching motion.div animate={{ rotate: [0,180,360] }}
    private val rotateAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = FastOutSlowInInterpolator()
        addUpdateListener {
            rotPhase = it.animatedValue as Float
            if (state == VoicePillState.LISTENING || state == VoicePillState.REFINING) {
                invalidate()
            }
        }
    }

    // 1000ms wave animator matching the 12-bar frequency animation duration: 1
    private val barAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            barPhase = it.animatedFraction
            if (state == VoicePillState.LISTENING) invalidate()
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

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val pad = 1.5f * d
        rect.set(pad, pad, width - pad, height - pad)
        val radius = rect.height() / 2f

        val alpha = (opacityFactor * 246).toInt().coerceIn(120, 248)
        bgPaint.color = Color.argb(alpha, 15, 20, 30)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        borderPaint.strokeWidth = 1.25f * d
        borderPaint.color = when (state) {
            VoicePillState.LISTENING -> Color.parseColor("#38BDF8")
            VoicePillState.REFINING -> Color.parseColor("#818CF8")
            VoicePillState.PASTED, VoicePillState.COPIED -> Color.parseColor("#34D399")
            VoicePillState.ERROR -> Color.parseColor("#FB7185")
            VoicePillState.IDLE -> Color.argb(140, 148, 163, 184)
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cy = height / 2f
        val cx = width / 2f

        when (state) {
            VoicePillState.IDLE -> {
                // Crisp lucide-react Mic icon centered inside the 24x24dp slot
                strokePaint.color = Color.parseColor("#F1F5F9")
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
                // Left 24x24dp slot (p-2 = 8dp padding -> center at 20dp)
                val slotCx = 22f * d
                val halfSq = 7.5f * d // ~15-16dp (w-4 h-4)
                canvas.save()
                canvas.rotate(rotPhase * 360f, slotCx, cy)
                primaryPaint.color = Color.parseColor("#38BDF8")
                sqRect.set(slotCx - halfSq, cy - halfSq, slotCx + halfSq, cy + halfSq)
                canvas.drawRoundRect(sqRect, 3.0f * d, 3.0f * d, primaryPaint)
                canvas.restore()

                // Expanding content clipped smoothly (AnimatePresence width: 0 -> auto)
                val contentAlpha = (expandFraction * 255).toInt().coerceIn(0, 255)
                if (contentAlpha > 15) {
                    canvas.save()
                    canvas.clipRect(36f * d, 0f, width - 8f * d, height.toFloat())

                    // 12-bar frequency visualizer: w-0.5 (2dp), gap-0.5 (2dp), staggered 50ms delay
                    val barCount = 12
                    val barW = 2.0f * d
                    val gap = 2.4f * d
                    var bx = 42f * d
                    val ampBoost = 0.35f + 0.65f * amplitude.coerceIn(0f, 1f)
                    primaryPaint.color = Color.argb(contentAlpha, 56, 189, 248)
                    for (i in 0 until barCount) {
                        val t = (barPhase + i * 0.05f) % 1f
                        val s = abs(sin(t * Math.PI.toFloat() * 2f))
                        val h = (2.5f + 13.5f * s * ampBoost) * d
                        canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, primaryPaint)
                        bx += barW + gap
                    }

                    // MM:SS timer (text-xs text-muted-foreground w-10 text-center)
                    val mins = elapsedSeconds / 60
                    val secs = elapsedSeconds % 60
                    timerPaint.color = Color.argb(contentAlpha, 148, 163, 184)
                    timerPaint.textSize = 11.5f * d
                    canvas.drawText(String.format("%02d:%02d", mins, secs), width - 29f * d, cy + 4f * d, timerPaint)

                    canvas.restore()
                }
            }

            VoicePillState.REFINING -> {
                val spinnerCx = 23f * d
                val spinAngle = (rotPhase * 720f) % 360f
                strokePaint.color = Color.parseColor("#38BDF8")
                strokePaint.strokeWidth = 2.2f * d
                sqRect.set(spinnerCx - 7.5f * d, cy - 7.5f * d, spinnerCx + 7.5f * d, cy + 7.5f * d)
                canvas.drawArc(sqRect, spinAngle, 250f, false, strokePaint)

                labelPaint.textSize = 12.5f * d
                labelPaint.color = Color.parseColor("#E0F2FE")
                canvas.drawText("Refining", cx + 10f * d, cy + 4.5f * d, labelPaint)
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
 * Full-screen non-touchable transparent Bezier fly-to-cursor animation:
 * Sends a sleek glowing pill + 3 condensed word-streak particles curving rapidly
 * from the floating VoiceInput button directly to the cursor position in 340ms,
 * merging with a soft ripple burst right where the words appear.
 */
private class FlyToCursorView(
    context: Context,
    private val start: PointF,
    private val end: PointF,
    private val isPaste: Boolean,
) : View(context) {

    private var progress = 0f
    private val ctrl = PointF(
        (start.x + end.x) / 2f,
        minOf(start.y, end.y) - 110f,
    )

    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun bezier(t: Float): PointF {
        val u = 1f - t
        return PointF(
            u * u * start.x + 2 * u * t * ctrl.x + t * t * end.x,
            u * u * start.y + 2 * u * t * ctrl.y + t * t * end.y,
        )
    }

    fun start(onDone: () -> Unit) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                progress = it.animatedFraction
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
        val d = resources.displayMetrics.density
        val accent = if (isPaste) Color.parseColor("#34D399") else Color.parseColor("#38BDF8")
        val indigo = Color.parseColor("#818CF8")

        // Stage 1 (0.0 -> 0.72): 3 condensed glowing word-streaks flying & merging toward cursor
        if (progress < 0.78f) {
            val f = (progress / 0.72f).coerceIn(0f, 1f)
            val tailT = (f - 0.22f).coerceAtLeast(0f)
            val head = bezier(f)
            val tail = bezier(tailT)

            val alpha = ((1f - (progress - 0.55f).coerceAtLeast(0f) / 0.23f) * 235).toInt().coerceIn(0, 235)
            streakPaint.shader = LinearGradient(
                tail.x, tail.y, head.x, head.y,
                Color.argb(0, 129, 140, 248),
                Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Shader.TileMode.CLAMP,
            )

            // Main center stream + 2 subtle converging mini-streams
            for (i in -1..1) {
                val spread = (1f - f) * 14f * d * i
                streakPaint.strokeWidth = (if (i == 0) 5.5f else 2.6f) * d * (1f - f * 0.35f)
                canvas.drawLine(tail.x, tail.y + spread, head.x, head.y + spread * 0.2f, streakPaint)
            }
            streakPaint.shader = null

            // Glowing head orb
            orbPaint.color = Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(head.x, head.y, (6.5f - f * 1.5f) * d, orbPaint)
            orbPaint.color = Color.argb((alpha * 0.45f).toInt(), Color.red(indigo), Color.green(indigo), Color.blue(indigo))
            canvas.drawCircle(head.x, head.y, 12f * d, orbPaint)
        }

        // Stage 2 (0.62 -> 1.0): Crisp combining ripple burst right at the cursor
        if (progress > 0.62f) {
            val rf = ((progress - 0.62f) / 0.38f).coerceIn(0f, 1f)
            val rAlpha = ((1f - rf) * 230).toInt().coerceIn(0, 230)
            ripplePaint.color = Color.argb(rAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
            ripplePaint.strokeWidth = (3.2f * (1f - rf * 0.6f)) * d
            canvas.drawCircle(end.x, end.y, (6f + rf * 34f) * d, ripplePaint)
        }
    }
}
