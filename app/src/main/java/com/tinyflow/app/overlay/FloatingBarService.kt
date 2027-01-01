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
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.data.BarDockPosition
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import com.tinyflow.app.ime.TinyFlowVoiceImeService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

private enum class BarUiState {
    IDLE,
    LISTENING,
    PROCESSING,
    INSERTED,
    COPIED,
    ERROR,
}

/**
 * Wispr Flow-style horizontal floating dictation bar (Dark Obsidian + Electric Cyan / Soft Indigo).
 *
 * - Default docked at bottom-center; drag to snap to bottom, left, or right edge.
 * - Uses ZERO Accessibility Service permission (avoids Play Protect Enhanced Fraud Protection block).
 * - Inserts straight at cursor when TinyFlow Voice Keyboard is active, otherwise auto-copies to clipboard.
 * - Runs REAL Telegram TinyASR v10 live streaming + full-context beam=4 second pass.
 */
class FloatingBarService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: TinyFlowPreferences
    private lateinit var db: TinyFlowDatabase
    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var asrEngine: TinyAsrEngine

    private var barView: WisprFlowBarView? = null
    private var params: WindowManager.LayoutParams? = null

    private var latestPrefs = TinyFlowPrefsState()
    private var uiState = BarUiState.IDLE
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
        createOverlayBar()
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
        removeOverlayBar()
        super.onDestroy()
    }

    private fun startAsForeground() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "TinyFlow Floating Bar",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Keeps the TinyFlow floating dictation bar ready" }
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
            .setContentTitle("TinyFlow bar active")
            .setContentText("Tap the bottom floating bar to dictate with TinyASR v10")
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
            prefs.prefsFlow.collect { p ->
                val dockChanged = latestPrefs.barDock != p.barDock
                latestPrefs = p
                barView?.opacityFactor = p.barOpacity / 100f
                if (dockChanged && uiState == BarUiState.IDLE) {
                    layoutForState(BarUiState.IDLE)
                }
            }
        }
        lifecycleScope.launch {
            asrEngine.liveAmplitude.collect { amp ->
                barView?.amplitude = amp
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayBar() {
        if (!Settings.canDrawOverlays(this)) return
        val d = resources.displayMetrics.density
        val w = (IDLE_BOTTOM_W_DP * d).toInt()
        val h = (IDLE_BOTTOM_H_DP * d).toInt()

        val lp = WindowManager.LayoutParams(
            w,
            h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - w) / 2
            y = screenH - h - (74 * d).toInt()
        }

        val view = WisprFlowBarView(this).apply {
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
                        if (abs(dx) > 12 || abs(dy) > 12) moved = true
                        if (moved && uiState == BarUiState.IDLE) {
                            lp.x = (startX + dx.toInt()).coerceIn(0, screenW - lp.width)
                            lp.y = (startY + dy.toInt()).coerceIn(
                                (56 * d).toInt(),
                                screenH - lp.height - (36 * d).toInt(),
                            )
                            runCatching { windowManager.updateViewLayout(this, lp) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            handleBarTap(ev.x / width.coerceAtLeast(1))
                        } else if (uiState == BarUiState.IDLE) {
                            val cx = lp.x + lp.width / 2
                            val cy = lp.y + lp.height / 2
                            val nextDock = when {
                                cy > screenH * 0.72f -> BarDockPosition.BOTTOM
                                cx < screenW / 2 -> BarDockPosition.LEFT
                                else -> BarDockPosition.RIGHT
                            }
                            lifecycleScope.launch { prefs.setBarDock(nextDock) }
                            latestPrefs = latestPrefs.copy(barDock = nextDock)
                            layoutForState(BarUiState.IDLE)
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        params = lp
        barView = view
        runCatching {
            windowManager.addView(view, lp)
            isAdded = true
        }
    }

    private fun removeOverlayBar() {
        val v = barView ?: return
        if (isAdded) {
            runCatching { windowManager.removeView(v) }
            isAdded = false
        }
        barView = null
    }

    private fun layoutForState(state: BarUiState) {
        val lp = params ?: return
        val v = barView ?: return
        val d = resources.displayMetrics.density

        val (wDp, hDp) = when (state) {
            BarUiState.IDLE -> if (latestPrefs.barDock == BarDockPosition.BOTTOM) {
                IDLE_BOTTOM_W_DP to IDLE_BOTTOM_H_DP
            } else {
                IDLE_SIDE_DP to IDLE_SIDE_DP
            }
            BarUiState.LISTENING -> LISTENING_W_DP to ACTIVE_H_DP
            BarUiState.PROCESSING -> PROCESSING_W_DP to ACTIVE_H_DP
            BarUiState.INSERTED, BarUiState.COPIED, BarUiState.ERROR -> FEEDBACK_W_DP to ACTIVE_H_DP
        }

        val w = (wDp * d).toInt()
        val h = (hDp * d).toInt()
        lp.width = w
        lp.height = h

        val edgePad = (14 * d).toInt()
        when (latestPrefs.barDock) {
            BarDockPosition.BOTTOM -> {
                lp.x = (screenW - w) / 2
                lp.y = screenH - h - (74 * d).toInt()
            }
            BarDockPosition.LEFT -> {
                lp.x = edgePad
                lp.y = (screenH * 0.56f).toInt() - h / 2
            }
            BarDockPosition.RIGHT -> {
                lp.x = screenW - w - edgePad
                lp.y = (screenH * 0.56f).toInt() - h / 2
            }
        }

        v.state = state
        v.isCompactBottom = (state == BarUiState.IDLE && latestPrefs.barDock == BarDockPosition.BOTTOM)
        runCatching { windowManager.updateViewLayout(v, lp) }
    }

    private fun handleBarTap(normX: Float) {
        when (uiState) {
            BarUiState.IDLE -> startDictation()
            BarUiState.LISTENING -> {
                if (normX < 0.24f) cancelDictation() else finishDictation()
            }
            else -> Unit
        }
    }

    private fun startDictation() {
        if (!modelManager.hasAnySpeechPack() || !modelManager.hasRequiredHelpers()) {
            hapticTick()
            Toast.makeText(this, "Download a TinyASR model pack first", Toast.LENGTH_SHORT).show()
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
                uiState = BarUiState.LISTENING
                layoutForState(BarUiState.LISTENING)
            } else {
                uiState = BarUiState.ERROR
                layoutForState(BarUiState.ERROR)
                delay(900)
                uiState = BarUiState.IDLE
                layoutForState(BarUiState.IDLE)
            }
        }
    }

    private fun cancelDictation() {
        hapticTick()
        lifecycleScope.launch {
            asrEngine.cancel()
            uiState = BarUiState.IDLE
            layoutForState(BarUiState.IDLE)
        }
    }

    private fun finishDictation() {
        hapticTick()
        uiState = BarUiState.PROCESSING
        layoutForState(BarUiState.PROCESSING)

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
                val insertedDirectly = TinyFlowVoiceImeService.tryInsertAtCursor(result.refinedText)
                if (!insertedDirectly) {
                    val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", result.refinedText))
                    uiState = BarUiState.COPIED
                    layoutForState(BarUiState.COPIED)
                } else {
                    uiState = BarUiState.INSERTED
                    layoutForState(BarUiState.INSERTED)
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
                delay(1100)
            } else {
                uiState = BarUiState.ERROR
                layoutForState(BarUiState.ERROR)
                delay(750)
            }
            uiState = BarUiState.IDLE
            layoutForState(BarUiState.IDLE)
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
            vib.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    companion object {
        private const val CHANNEL_ID = "tinyflow_bar_channel"
        private const val NOTIF_ID = 4301
        const val ACTION_STOP = "com.tinyflow.app.ACTION_STOP_BAR"

        private const val IDLE_BOTTOM_W_DP = 92f
        private const val IDLE_BOTTOM_H_DP = 28f
        private const val IDLE_SIDE_DP = 50f
        private const val ACTIVE_H_DP = 48f
        private const val LISTENING_W_DP = 204f
        private const val PROCESSING_W_DP = 160f
        private const val FEEDBACK_W_DP = 148f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}

/**
 * Custom hardware-accelerated Wispr Flow-style floating horizontal bar.
 * Dark Obsidian glassmorphic fill + Electric Cyan / Soft Indigo reactive waveforms
 * + rotating SweepGradient border during AI formatting / full-context second pass.
 */
private class WisprFlowBarView(context: Context) : View(context) {

    var state: BarUiState = BarUiState.IDLE
        set(value) {
            field = value
            invalidate()
        }

    var isCompactBottom: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var amplitude: Float = 0f
        set(value) {
            field = field * 0.5f + value * 0.5f
            if (state == BarUiState.LISTENING) invalidate()
        }

    var opacityFactor: Float = 0.94f
        set(value) {
            field = value.coerceIn(0.45f, 1f)
            invalidate()
        }

    private var phase = 0f
    private val rect = RectF()
    private val shaderMatrix = Matrix()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val sweepColors = intArrayOf(
        Color.parseColor("#22D3EE"),
        Color.parseColor("#818CF8"),
        Color.parseColor("#A78BFA"),
        Color.parseColor("#06B6D4"),
        Color.parseColor("#22D3EE"),
    )

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1500L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            if (state == BarUiState.LISTENING || state == BarUiState.PROCESSING) {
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

        val alpha = (opacityFactor * 244).toInt().coerceIn(120, 246)
        bgPaint.color = Color.argb(alpha, 10, 14, 22)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        borderPaint.strokeWidth = if (state == BarUiState.PROCESSING) 2.8f * d else 1.5f * d
        when (state) {
            BarUiState.PROCESSING -> {
                val sg = SweepGradient(width / 2f, height / 2f, sweepColors, null)
                shaderMatrix.setRotate(phase * 360f, width / 2f, height / 2f)
                sg.setLocalMatrix(shaderMatrix)
                borderPaint.shader = sg
            }
            BarUiState.LISTENING -> {
                borderPaint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#818CF8"),
                    Shader.TileMode.CLAMP,
                )
            }
            BarUiState.INSERTED, BarUiState.COPIED -> {
                borderPaint.shader = null
                borderPaint.color = Color.parseColor("#34D399")
            }
            BarUiState.ERROR -> {
                borderPaint.shader = null
                borderPaint.color = Color.parseColor("#FB7185")
            }
            BarUiState.IDLE -> {
                borderPaint.shader = null
                borderPaint.color = Color.argb(135, 34, 211, 238)
            }
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cx = width / 2f
        val cy = height / 2f

        when (state) {
            BarUiState.IDLE -> {
                val heights = if (isCompactBottom) {
                    floatArrayOf(5f, 9f, 13f, 9f, 5f)
                } else {
                    floatArrayOf(8f, 14f, 20f, 14f, 8f)
                }
                val barW = (if (isCompactBottom) 2.6f else 3.2f) * d
                val gap = (if (isCompactBottom) 4.2f else 3.2f) * d
                val totalW = heights.size * barW + (heights.size - 1) * gap
                var bx = cx - totalW / 2f
                barPaint.shader = LinearGradient(
                    bx, 0f, bx + totalW, 0f,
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

            BarUiState.LISTENING -> {
                // Left cancel X
                iconPaint.color = Color.parseColor("#94A3B8")
                iconPaint.strokeWidth = 2f * d
                val lx = 24f * d
                val s = 5.5f * d
                canvas.drawLine(lx - s, cy - s, lx + s, cy + s, iconPaint)
                canvas.drawLine(lx - s, cy + s, lx + s, cy - s, iconPaint)

                // Center live 11-bar waveform
                val count = 11
                val barW = 3.2f * d
                val gap = 4.2f * d
                val totalW = count * barW + (count - 1) * gap
                var bx = cx - totalW / 2f
                barPaint.shader = LinearGradient(
                    bx, 0f, bx + totalW, 0f,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#A78BFA"),
                    Shader.TileMode.CLAMP,
                )
                val baseAmp = amplitude.coerceAtLeast(0.18f)
                for (i in 0 until count) {
                    val env = sin((i.toFloat() / (count - 1)) * 3.14159f)
                    val w = (0.4f + 0.6f * abs(sin(phase * 6.283f * 2f + i * 0.58f))).toFloat()
                    val h = ((6f + 25f * baseAmp * env * w) * d).coerceAtMost(height - 14f * d)
                    canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, barPaint)
                    bx += barW + gap
                }
                barPaint.shader = null

                // Right cyan checkmark button
                val rx = width - 24f * d
                barPaint.color = Color.parseColor("#22D3EE")
                canvas.drawCircle(rx, cy, 12f * d, barPaint)
                iconPaint.color = Color.parseColor("#061018")
                iconPaint.strokeWidth = 2.3f * d
                canvas.drawLine(rx - 4.5f * d, cy + 0.2f * d, rx - 1.2f * d, cy + 3.6f * d, iconPaint)
                canvas.drawLine(rx - 1.2f * d, cy + 3.6f * d, rx + 4.8f * d, cy - 3.6f * d, iconPaint)
            }

            BarUiState.PROCESSING -> {
                textPaint.textSize = 13f * d
                textPaint.color = Color.parseColor("#E0F2FE")
                val dots = ".".repeat(((phase * 3).toInt() % 3) + 1)
                canvas.drawText("Polishing$dots", cx, cy + 4.5f * d, textPaint)
            }

            BarUiState.INSERTED -> {
                textPaint.textSize = 12.5f * d
                textPaint.color = Color.parseColor("#34D399")
                canvas.drawText("Inserted ✓", cx, cy + 4.5f * d, textPaint)
            }

            BarUiState.COPIED -> {
                textPaint.textSize = 12.5f * d
                textPaint.color = Color.parseColor("#34D399")
                canvas.drawText("Copied ✓", cx, cy + 4.5f * d, textPaint)
            }

            BarUiState.ERROR -> {
                textPaint.textSize = 12.5f * d
                textPaint.color = Color.parseColor("#FB7185")
                canvas.drawText("No speech", cx, cy + 4.5f * d, textPaint)
            }
        }
    }
}
