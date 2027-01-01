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
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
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
import com.tinyflow.app.data.DockEdge
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPrefsState
import com.tinyflow.app.data.TinyFlowPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin

enum class PillUiState {
    IDLE,
    LISTENING,
    PROCESSING,
    SUCCESS,
    ERROR,
}

/**
 * Floating Obsidian + Electric Cyan / Soft Indigo glassmorphic Flow Pill.
 * - Ultra-lightweight 60fps custom View (zero Compose overlay jank or memory overhead).
 * - Tap when idle to start hands-free streaming TinyASR dictation.
 * - Tap right side (✓) while listening to finish & format, or left side (✕) to cancel.
 * - Animated Cyan→Indigo→Violet sweeping gradient border while formatting.
 * - Drag to reposition along left/right screen edges with smooth snap.
 */
class FloatingBubbleService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: TinyFlowPreferences
    private lateinit var db: TinyFlowDatabase
    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var asrEngine: TinyAsrEngine

    private var pillView: FlowPillView? = null
    private var params: WindowManager.LayoutParams? = null

    private var latestPrefs = TinyFlowPrefsState()
    private var uiState = PillUiState.IDLE
    private var isAdded = false
    private var screenW = 1080
    private var screenH = 2200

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
        createOverlayView()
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
        asrEngine.releaseAll()
        removeOverlayView()
        super.onDestroy()
    }

    private fun startAsForeground() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "TinyFlow Bubble",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the floating TinyFlow dictation pill ready"
        }
        mgr.createNotificationChannel(ch)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingBubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TinyFlow ready")
            .setContentText("Tap the floating pill anywhere to dictate with TinyASR")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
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
            ) { p, cursorActive, sensitive ->
                Triple(p, cursorActive, sensitive)
            }.collect { (p, cursorActive, sensitive) ->
                latestPrefs = p
                pillView?.opacityFactor = p.bubbleOpacity / 100f
                val shouldShow = when {
                    uiState != PillUiState.IDLE -> true
                    sensitive -> false
                    !p.onlyShowOnTextCursor -> true
                    !TinyFlowAccessibilityService.isServiceEnabled() -> true
                    else -> cursorActive
                }
                pillView?.visibility = if (shouldShow) View.VISIBLE else View.GONE
            }
        }

        lifecycleScope.launch {
            asrEngine.liveAmplitude.collect { amp ->
                pillView?.amplitude = amp
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayView() {
        if (!Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val initW = (IDLE_SIZE_DP * density).toInt()
        val initH = (IDLE_SIZE_DP * density).toInt()

        val lp = WindowManager.LayoutParams(
            initW,
            initH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - initW - (14 * density).toInt()
            y = (screenH * 0.56f).toInt()
        }

        val view = FlowPillView(this).apply {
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
                        if (moved && uiState == PillUiState.IDLE) {
                            lp.x = (startX + dx.toInt()).coerceIn(0, screenW - lp.width)
                            lp.y = (startY + dy.toInt()).coerceIn(
                                (48 * density).toInt(),
                                screenH - lp.height - (64 * density).toInt(),
                            )
                            runCatching { windowManager.updateViewLayout(this, lp) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            handlePillTap(ev.x / width.coerceAtLeast(1))
                        } else if (uiState == PillUiState.IDLE) {
                            val snapRight = (lp.x + lp.width / 2) >= screenW / 2
                            val edgePad = (12 * density).toInt()
                            lp.x = if (snapRight) screenW - lp.width - edgePad else edgePad
                            runCatching { windowManager.updateViewLayout(this, lp) }
                            lifecycleScope.launch {
                                prefs.setDockEdge(if (snapRight) DockEdge.RIGHT else DockEdge.LEFT)
                            }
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
        }
    }

    private fun removeOverlayView() {
        val v = pillView ?: return
        if (isAdded) {
            runCatching { windowManager.removeView(v) }
            isAdded = false
        }
        pillView = null
    }

    private fun resizePill(widthDp: Float, heightDp: Float) {
        val lp = params ?: return
        val v = pillView ?: return
        val d = resources.displayMetrics.density
        val newW = (widthDp * d).toInt()
        val newH = (heightDp * d).toInt()
        val edgePad = (12 * d).toInt()

        lp.width = newW
        lp.height = newH
        lp.x = if (latestPrefs.dockEdge == DockEdge.RIGHT) {
            screenW - newW - edgePad
        } else {
            edgePad
        }
        runCatching { windowManager.updateViewLayout(v, lp) }
    }

    private fun setPillState(state: PillUiState) {
        uiState = state
        pillView?.state = state
        when (state) {
            PillUiState.IDLE -> resizePill(IDLE_SIZE_DP, IDLE_SIZE_DP)
            PillUiState.LISTENING -> resizePill(LISTENING_W_DP, PILL_H_DP)
            PillUiState.PROCESSING -> resizePill(PROCESSING_W_DP, PILL_H_DP)
            PillUiState.SUCCESS, PillUiState.ERROR -> resizePill(IDLE_SIZE_DP, IDLE_SIZE_DP)
        }
    }

    private fun handlePillTap(normalizedX: Float) {
        when (uiState) {
            PillUiState.IDLE -> startDictation()
            PillUiState.LISTENING -> {
                if (normalizedX < 0.28f) {
                    cancelDictation()
                } else {
                    finishDictation()
                }
            }
            else -> Unit
        }
    }

    private fun startDictation() {
        if (!modelManager.hasAnySpeechPack() || !modelManager.hasRequiredHelpers()) {
            hapticTick()
            Toast.makeText(
                this,
                "Download a TinyASR language pack in TinyFlow first",
                Toast.LENGTH_SHORT,
            ).show()
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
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
                setPillState(PillUiState.LISTENING)
            } else {
                setPillState(PillUiState.ERROR)
                delay(900)
                setPillState(PillUiState.IDLE)
            }
        }
    }

    private fun cancelDictation() {
        hapticTick()
        lifecycleScope.launch {
            asrEngine.cancel()
            setPillState(PillUiState.IDLE)
        }
    }

    private fun finishDictation() {
        hapticTick()
        setPillState(PillUiState.PROCESSING)
        lifecycleScope.launch {
            val snippets = db.libraryDao().observeSnippets().first()
            val vocab = db.libraryDao().observeVocabulary().first()
            val result = asrEngine.stopAndTranscribe(
                styleId = latestPrefs.activeStyleId,
                autoPunctuation = latestPrefs.autoPunctuation,
                smartFormatting = latestPrefs.smartFormatting,
                usePara = latestPrefs.tinyParEnabled,
                snippets = snippets,
                dictionaryTerms = vocab,
            )

            if (result.refinedText.isNotBlank()) {
                val inserted = withContext(Dispatchers.Main) {
                    TinyFlowAccessibilityService.insertTextAtFocusedCursor(result.refinedText)
                }
                if (!inserted) {
                    val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", result.refinedText))
                    Toast.makeText(this@FloatingBubbleService, "Copied formatted text", Toast.LENGTH_SHORT).show()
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
                    ),
                )
                prefs.setLastConfidentLanguage(result.detectedLanguage)
                setPillState(PillUiState.SUCCESS)
                delay(750)
            } else {
                setPillState(PillUiState.ERROR)
                delay(650)
            }
            setPillState(PillUiState.IDLE)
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
            vib.vibrate(VibrationEffect.createOneShot(22, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    companion object {
        private const val CHANNEL_ID = "tinyflow_overlay_channel"
        private const val NOTIF_ID = 4201
        const val ACTION_STOP = "com.tinyflow.app.ACTION_STOP_BUBBLE"

        private const val IDLE_SIZE_DP = 52f
        private const val PILL_H_DP = 46f
        private const val LISTENING_W_DP = 172f
        private const val PROCESSING_W_DP = 148f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}

/**
 * Custom hardware-accelerated Dark Obsidian + Electric Cyan / Soft Indigo Glassmorphic Pill.
 */
private class FlowPillView(context: Context) : View(context) {

    var state: PillUiState = PillUiState.IDLE
        set(value) {
            field = value
            invalidate()
        }

    var amplitude: Float = 0f
        set(value) {
            field = field * 0.55f + value * 0.45f
            if (state == PillUiState.LISTENING) invalidate()
        }

    var opacityFactor: Float = 0.92f
        set(value) {
            field = value.coerceIn(0.4f, 1f)
            invalidate()
        }

    private var phase = 0f
    private val rect = RectF()
    private val shaderMatrix = Matrix()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F4FE")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val sweepColors = intArrayOf(
        Color.parseColor("#22D3EE"), // Electric Cyan
        Color.parseColor("#818CF8"), // Soft Indigo
        Color.parseColor("#A78BFA"), // Violet
        Color.parseColor("#06B6D4"), // Deep Cyan
        Color.parseColor("#22D3EE"),
    )

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            if (state == PillUiState.LISTENING || state == PillUiState.PROCESSING) {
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
        val pad = 2.5f * d
        rect.set(pad, pad, width - pad, height - pad)
        val radius = rect.height() / 2f

        // Obsidian frosted background
        val alphaInt = (opacityFactor * 242).toInt().coerceIn(110, 245)
        bgPaint.color = Color.argb(alphaInt, 10, 14, 22)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // Glowing border
        borderPaint.strokeWidth = if (state == PillUiState.PROCESSING) 2.6f * d else 1.5f * d
        when (state) {
            PillUiState.PROCESSING -> {
                val sg = SweepGradient(width / 2f, height / 2f, sweepColors, null)
                shaderMatrix.setRotate(phase * 360f, width / 2f, height / 2f)
                sg.setLocalMatrix(shaderMatrix)
                borderPaint.shader = sg
            }
            PillUiState.LISTENING -> {
                borderPaint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#818CF8"),
                    Shader.TileMode.CLAMP,
                )
            }
            PillUiState.SUCCESS -> {
                borderPaint.shader = null
                borderPaint.color = Color.parseColor("#34D399")
            }
            PillUiState.ERROR -> {
                borderPaint.shader = null
                borderPaint.color = Color.parseColor("#FB7185")
            }
            PillUiState.IDLE -> {
                borderPaint.shader = null
                borderPaint.color = Color.argb(150, 56, 189, 248)
            }
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cy = height / 2f
        val cx = width / 2f

        when (state) {
            PillUiState.IDLE -> {
                // Minimal 5-bar Cyan→Indigo TinyFlow mark
                val heights = floatArrayOf(8f, 14f, 20f, 14f, 8f)
                val barW = 3.2f * d
                val gap = 3.2f * d
                val totalW = heights.size * barW + (heights.size - 1) * gap
                var bx = cx - totalW / 2f
                barPaint.shader = LinearGradient(
                    bx, cy - 10f * d, bx + totalW, cy + 10f * d,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#818CF8"),
                    Shader.TileMode.CLAMP,
                )
                for (hDp in heights) {
                    val h = hDp * d
                    canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, barPaint)
                    bx += barW + gap
                }
                barPaint.shader = null
            }

            PillUiState.LISTENING -> {
                // Left cancel (X)
                iconPaint.color = Color.parseColor("#94A3B8")
                iconPaint.strokeWidth = 2f * d
                val lx = 24f * d
                val s = 5.5f * d
                canvas.drawLine(lx - s, cy - s, lx + s, cy + s, iconPaint)
                canvas.drawLine(lx - s, cy + s, lx + s, cy - s, iconPaint)

                // Center live reactive waveform (9 bars)
                val barCount = 9
                val barW = 3.2f * d
                val gap = 4.2f * d
                val totalW = barCount * barW + (barCount - 1) * gap
                var bx = cx - totalW / 2f
                barPaint.shader = LinearGradient(
                    bx, 0f, bx + totalW, 0f,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#818CF8"),
                    Shader.TileMode.CLAMP,
                )
                val baseAmp = amplitude.coerceAtLeast(0.18f)
                for (i in 0 until barCount) {
                    val wave = (0.45f + 0.55f * abs(sin((phase * 6.283f * 2f) + i * 0.65f))).toFloat()
                    val h = ((6f + 22f * baseAmp * wave) * d).coerceAtMost(height - 14f * d)
                    canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, barPaint)
                    bx += barW + gap
                }
                barPaint.shader = null

                // Right done circle + check/stop
                val rx = width - 24f * d
                barPaint.color = Color.parseColor("#22D3EE")
                canvas.drawCircle(rx, cy, 11.5f * d, barPaint)
                iconPaint.color = Color.parseColor("#0A0D12")
                iconPaint.strokeWidth = 2.2f * d
                canvas.drawLine(rx - 4.5f * d, cy + 0.2f * d, rx - 1.2f * d, cy + 3.6f * d, iconPaint)
                canvas.drawLine(rx - 1.2f * d, cy + 3.6f * d, rx + 4.8f * d, cy - 3.6f * d, iconPaint)
            }

            PillUiState.PROCESSING -> {
                textPaint.textSize = 13f * d
                textPaint.color = Color.parseColor("#E0F2FE")
                val dots = ".".repeat(((phase * 3).toInt() % 3) + 1)
                canvas.drawText("Polishing$dots", cx, cy + 4.5f * d, textPaint)
            }

            PillUiState.SUCCESS -> {
                iconPaint.color = Color.parseColor("#34D399")
                iconPaint.strokeWidth = 2.8f * d
                canvas.drawLine(cx - 8f * d, cy + 0.5f * d, cx - 2f * d, cy + 6.5f * d, iconPaint)
                canvas.drawLine(cx - 2f * d, cy + 6.5f * d, cx + 9f * d, cy - 6f * d, iconPaint)
            }

            PillUiState.ERROR -> {
                iconPaint.color = Color.parseColor("#FB7185")
                iconPaint.strokeWidth = 2.6f * d
                val s = 6.5f * d
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, iconPaint)
                canvas.drawLine(cx - s, cy + s, cx + s, cy - s, iconPaint)
            }
        }
    }
}
