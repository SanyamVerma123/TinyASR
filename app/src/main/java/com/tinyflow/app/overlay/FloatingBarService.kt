package com.tinyflow.app.overlay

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
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.tinyflow.app.MainActivity
import com.tinyflow.app.accessibility.TinyFlowAccessibilityService
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrModelManager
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
    PASTING,
    PASTED,
    COPIED,
    ERROR,
}

/**
 * Floating VoiceInput pill modeled after @molecule-lab-rushil/voice-input:
 * - Idle: compact rounded pill with Mic icon.
 * - Listening: expands smoothly to Rotating Square + 12-bar frequency visualizer + MM:SS timer.
 * - Movable to ANY vertical position on Left or Right side, auto-shifts up when keyboard opens.
 * - Visible only when a text cursor is active (via Accessibility), pastes directly at cursor,
 *   or copies to clipboard if the cursor vanished during recording.
 */
class FloatingBarService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: TinyFlowPreferences
    private lateinit var db: TinyFlowDatabase
    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var asrEngine: TinyAsrEngine

    private var pillView: VoiceInputPillView? = null
    private var params: WindowManager.LayoutParams? = null

    private var latestPrefs = TinyFlowPrefsState()
    private var uiState = VoicePillState.IDLE
    private var isAdded = false
    private var screenW = 1080
    private var screenH = 2200
    private var currentImeTopPx = -1
    private var timerJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = TinyFlowPreferences(this)
        db = TinyFlowDatabase.getInstance(this)
        modelManager = TinyAsrModelManager(this)
        asrEngine = TinyAsrEngine(this, modelManager)

        val dm = resources.displayMetrics
        screenW = dm.widthPixels
        screenH = dm.heightPixels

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

    override fun onDestroy() {
        _isRunning.value = false
        timerJob?.cancel()
        asrEngine.releaseAll()
        removeOverlayPill()
        super.onDestroy()
    }

    private fun startAsForeground() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "TinyFlow Voice Pill",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Keeps TinyFlow ready when typing" }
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
            .setContentText("Voice button appears when your text cursor is active")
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
                TinyFlowAccessibilityService.isCursorActive,
                TinyFlowAccessibilityService.isSensitiveField,
                TinyFlowAccessibilityService.imeTopPx,
            ) { p, cursorActive, sensitive, imeTop ->
                Quad(p, cursorActive, sensitive, imeTop)
            }.collect { (p, cursorActive, sensitive, imeTop) ->
                val positionChanged = latestPrefs.dockSide != p.dockSide ||
                    abs(latestPrefs.barYFraction - p.barYFraction) > 0.01f ||
                    currentImeTopPx != imeTop
                latestPrefs = p
                currentImeTopPx = imeTop
                pillView?.opacityFactor = p.barOpacity / 100f

                val shouldShow = when {
                    uiState != VoicePillState.IDLE -> true
                    sensitive -> false
                    !p.onlyShowOnCursor -> true
                    !TinyFlowAccessibilityService.isServiceEnabled() -> true
                    else -> cursorActive
                }
                pillView?.visibility = if (shouldShow) View.VISIBLE else View.GONE
                if (positionChanged) {
                    applyLayoutForState(uiState)
                }
            }
        }

        lifecycleScope.launch {
            asrEngine.liveAmplitude.collect { amp ->
                pillView?.amplitude = amp
            }
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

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
                            // Snap to Left or Right edge at ANY vertical position
                            val snapRight = (lp.x + lp.width / 2) >= screenW / 2
                            val side = if (snapRight) DockSide.RIGHT else DockSide.LEFT
                            val yFrac = (lp.y.toFloat() / screenH.coerceAtLeast(1)).coerceIn(0.08f, 0.88f)
                            latestPrefs = latestPrefs.copy(dockSide = side, barYFraction = yFrac)
                            lifecycleScope.launch { prefs.setDockPosition(side, yFrac) }
                            applyLayoutForState(uiState)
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
            applyLayoutForState(VoicePillState.IDLE)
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

    private fun applyLayoutForState(state: VoicePillState) {
        val lp = params ?: return
        val v = pillView ?: return
        val d = resources.displayMetrics.density

        val (wDp, hDp) = when (state) {
            VoicePillState.IDLE -> IDLE_SIZE_DP to IDLE_SIZE_DP
            VoicePillState.LISTENING -> LISTENING_W_DP to PILL_H_DP
            VoicePillState.PASTING -> PASTING_W_DP to PILL_H_DP
            VoicePillState.PASTED, VoicePillState.COPIED, VoicePillState.ERROR -> FEEDBACK_W_DP to PILL_H_DP
        }

        val w = (wDp * d).toInt()
        val h = (hDp * d).toInt()
        val edgePad = (12 * d).toInt()

        lp.width = w
        lp.height = h
        lp.x = if (latestPrefs.dockSide == DockSide.RIGHT) screenW - w - edgePad else edgePad

        val desiredY = (screenH * latestPrefs.barYFraction).toInt().coerceIn(
            (56 * d).toInt(),
            screenH - h - (40 * d).toInt(),
        )
        // Auto-move up if keyboard is open!
        lp.y = if (currentImeTopPx > 0) {
            val aboveIme = currentImeTopPx - h - (14 * d).toInt()
            minOf(desiredY, aboveIme).coerceAtLeast((56 * d).toInt())
        } else {
            desiredY
        }

        v.state = state
        runCatching { windowManager.updateViewLayout(v, lp) }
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
            Toast.makeText(this, "Download a language pack in TinyFlow first", Toast.LENGTH_SHORT).show()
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
                applyLayoutForState(VoicePillState.LISTENING)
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
                applyLayoutForState(VoicePillState.ERROR)
                delay(700)
                uiState = VoicePillState.IDLE
                applyLayoutForState(VoicePillState.IDLE)
            }
        }
    }

    private fun finishAndPaste() {
        hapticTick()
        timerJob?.cancel()
        uiState = VoicePillState.PASTING
        applyLayoutForState(VoicePillState.PASTING)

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
                val pasted = withContext(Dispatchers.Main) {
                    TinyFlowAccessibilityService.insertAtActiveCursor(result.refinedText) ||
                        TinyFlowVoiceImeService.tryInsertAtCursor(result.refinedText)
                }

                if (pasted) {
                    uiState = VoicePillState.PASTED
                    applyLayoutForState(VoicePillState.PASTED)
                } else {
                    // Cursor vanished during recording -> copy straight to clipboard
                    val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", result.refinedText))
                    uiState = VoicePillState.COPIED
                    applyLayoutForState(VoicePillState.COPIED)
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
                // Fast, crisp feedback pulse so long text never feels sluggish
                delay(480)
            } else {
                uiState = VoicePillState.ERROR
                applyLayoutForState(VoicePillState.ERROR)
                delay(550)
            }

            uiState = VoicePillState.IDLE
            applyLayoutForState(VoicePillState.IDLE)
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

        private const val IDLE_SIZE_DP = 46f
        private const val PILL_H_DP = 46f
        private const val LISTENING_W_DP = 178f
        private const val PASTING_W_DP = 114f
        private const val FEEDBACK_W_DP = 118f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}

/**
 * Native 60fps implementation of @molecule-lab-rushil/voice-input:
 * - Idle: Rounded pill with clean Mic icon
 * - Listening: Rotating rounded square + 12 frequency bars + MM:SS timer
 * - Pasting: High-speed directional pulse ("Pasting" -> "Pasted ✓" / "Copied ✓")
 */
private class VoiceInputPillView(context: Context) : View(context) {

    var state: VoicePillState = VoicePillState.IDLE
        set(value) {
            field = value
            invalidate()
        }

    var amplitude: Float = 0f
        set(value) {
            field = field * 0.5f + value * 0.5f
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

    private var phase = 0f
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

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            if (state == VoicePillState.LISTENING || state == VoicePillState.PASTING) {
                invalidate()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim.start()
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val pad = 2f * d
        rect.set(pad, pad, width - pad, height - pad)
        val radius = rect.height() / 2f

        val alpha = (opacityFactor * 244).toInt().coerceIn(120, 246)
        bgPaint.color = Color.argb(alpha, 15, 20, 30)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        borderPaint.strokeWidth = 1.4f * d
        borderPaint.color = when (state) {
            VoicePillState.LISTENING -> Color.parseColor("#38BDF8")
            VoicePillState.PASTING -> Color.parseColor("#818CF8")
            VoicePillState.PASTED, VoicePillState.COPIED -> Color.parseColor("#34D399")
            VoicePillState.ERROR -> Color.parseColor("#FB7185")
            VoicePillState.IDLE -> Color.argb(145, 56, 189, 248)
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cy = height / 2f
        val cx = width / 2f

        when (state) {
            VoicePillState.IDLE -> {
                // Crisp Mic icon matching lucide-react Mic
                strokePaint.color = Color.parseColor("#F1F5F9")
                strokePaint.strokeWidth = 1.9f * d
                val capW = 3.2f * d
                val capH = 5.5f * d
                sqRect.set(cx - capW, cy - capH - 1.5f * d, cx + capW, cy + 2.5f * d)
                canvas.drawRoundRect(sqRect, capW, capW, strokePaint)

                micPath.reset()
                micPath.addArc(
                    cx - 6.2f * d, cy - 3.5f * d,
                    cx + 6.2f * d, cy + 6.5f * d,
                    0f, 180f,
                )
                canvas.drawPath(micPath, strokePaint)
                canvas.drawLine(cx, cy + 6.5f * d, cx, cy + 9.2f * d, strokePaint)
                canvas.drawLine(cx - 3.2f * d, cy + 9.2f * d, cx + 3.2f * d, cy + 9.2f * d, strokePaint)
            }

            VoicePillState.LISTENING -> {
                // 1) Rotating rounded square (left)
                val sqCenterX = 22f * d
                val halfSq = 6.5f * d
                canvas.save()
                canvas.rotate(phase * 360f, sqCenterX, cy)
                primaryPaint.color = Color.parseColor("#38BDF8")
                sqRect.set(sqCenterX - halfSq, cy - halfSq, sqCenterX + halfSq, cy + halfSq)
                canvas.drawRoundRect(sqRect, 3f * d, 3f * d, primaryPaint)
                canvas.restore()

                // 2) 12-bar frequency animation (middle)
                val bars = 12
                val barW = 2.2f * d
                val gap = 2.8f * d
                val totalW = bars * barW + (bars - 1) * gap
                var bx = 42f * d
                val baseAmp = amplitude.coerceAtLeast(0.22f)
                primaryPaint.shader = LinearGradient(
                    bx, 0f, bx + totalW, 0f,
                    Color.parseColor("#38BDF8"),
                    Color.parseColor("#818CF8"),
                    Shader.TileMode.CLAMP,
                )
                for (i in 0 until bars) {
                    val wave = (0.35f + 0.65f * abs(sin(phase * 6.283f * 2f + i * 0.55f))).toFloat()
                    val h = ((3f + 16f * baseAmp * wave) * d).coerceAtMost(height - 14f * d)
                    canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, primaryPaint)
                    bx += barW + gap
                }
                primaryPaint.shader = null

                // 3) MM:SS timer (right)
                val mins = elapsedSeconds / 60
                val secs = elapsedSeconds % 60
                val timeStr = String.format("%02d:%02d", mins, secs)
                timerPaint.color = Color.parseColor("#94A3B8")
                timerPaint.textSize = 11.5f * d
                canvas.drawText(timeStr, width - 28f * d, cy + 4f * d, timerPaint)
            }

            VoicePillState.PASTING -> {
                // High-speed directional fly-out pulse from the compact pill
                val slide = ((phase * 3f) % 1f) * 8f * d
                labelPaint.textSize = 12.5f * d
                labelPaint.color = Color.parseColor("#E0F2FE")
                canvas.drawText("Pasting", cx - 4f * d, cy + 4.5f * d, labelPaint)
                strokePaint.color = Color.parseColor("#38BDF8")
                strokePaint.strokeWidth = 2f * d
                val ax = width - 22f * d + slide * 0.5f
                canvas.drawLine(ax - 4f * d, cy - 3.5f * d, ax, cy, strokePaint)
                canvas.drawLine(ax - 4f * d, cy + 3.5f * d, ax, cy, strokePaint)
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
