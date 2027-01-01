package com.tinyflow.app.ime

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.tinyflow.app.MainActivity
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.sin

private enum class ImeMicState {
    IDLE,
    LISTENING,
    PROCESSING,
    SUCCESS,
    ERROR,
}

/**
 * Built-in TinyFlow Voice Keyboard (InputMethodService).
 *
 * - Zero Accessibility permission, zero Overlay permission, never reads screen content.
 * - Passes Google Play Protect Enhanced Fraud Protection cleanly.
 * - Inserts formatted TinyASR v10 transcripts directly at the cursor in any app
 *   via InputConnection.commitText().
 */
class TinyFlowVoiceImeService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var asrEngine: TinyAsrEngine
    private lateinit var db: TinyFlowDatabase
    private lateinit var prefs: TinyFlowPreferences

    private var currentPrefs = TinyFlowPrefsState()
    private var micState = ImeMicState.IDLE

    private var rootView: LinearLayout? = null
    private var statusView: TextView? = null
    private var langChip: TextView? = null
    private var styleChip: TextView? = null
    private var cancelOrAppBtn: TextView? = null
    private var micOrb: ImeMicPillView? = null

    private val styles = listOf("style-clean", "style-email", "style-bullet", "style-raw")

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        modelManager = TinyAsrModelManager(this)
        asrEngine = TinyAsrEngine(this, modelManager)
        db = TinyFlowDatabase.getInstance(this)
        prefs = TinyFlowPreferences(this)

        scope.launch {
            prefs.prefsFlow.collect { p ->
                currentPrefs = p
                updateChips()
            }
        }
        scope.launch {
            asrEngine.liveAmplitude.collect { amp ->
                micOrb?.amplitude = amp
            }
        }
        scope.launch {
            asrEngine.livePartial.collect { partial ->
                if (micState == ImeMicState.LISTENING && partial.isNotBlank()) {
                    statusView?.text = partial
                    statusView?.setTextColor(Color.parseColor("#E0F2FE"))
                }
            }
        }
    }

    override fun onDestroy() {
        if (activeInstance?.get() === this) activeInstance = null
        asrEngine.releaseAll()
        scope.cancel()
        super.onDestroy()
    }

    private fun insertTextAtCursor(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        val pad = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
        return ic.commitText("$pad$text", 1)
    }

    companion object {
        private var activeInstance: WeakReference<TinyFlowVoiceImeService>? = null

        fun tryInsertAtCursor(text: String): Boolean {
            return activeInstance?.get()?.insertTextAtCursor(text) ?: false
        }
    }

    override fun onCreateInputView(): View {
        val d = resources.displayMetrics.density
        val padH = (14 * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0D12"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (230 * d).toInt(),
            )
            setPadding(padH, (10 * d).toInt(), padH, (12 * d).toInt())
        }

        // Subtle cyan accent top divider
        root.addView(
            View(this).apply {
                setBackgroundColor(Color.parseColor("#1D3347"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (1 * d).toInt().coerceAtLeast(1),
                ).apply { bottomMargin = (10 * d).toInt() }
            }
        )

        // Top control strip: [LANG]  status / live transcript  [STYLE]
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val lChip = makePillChip("AUTO", "#22D3EE", "#0D2834") { cycleLanguage() }
        val sText = TextView(this).apply {
            text = "Tap to speak · TinyASR"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12.5f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (10 * d).toInt()
                marginEnd = (10 * d).toInt()
            }
        }
        val stChip = makePillChip("Clean", "#818CF8", "#181E38") { cycleStyle() }

        topRow.addView(lChip)
        topRow.addView(sText)
        topRow.addView(stChip)
        root.addView(topRow)

        // Center Hero Flow Pill Mic Orb
        val orbContainer = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val orb = ImeMicPillView(this).apply {
            layoutParams = LinearLayout.LayoutParams((220 * d).toInt(), (72 * d).toInt())
            setOnClickListener { onMicPressed() }
        }
        orbContainer.addView(orb)
        root.addView(orbContainer)

        // Bottom Utility Row: [🌐 Switch] [✕ / Hub] [Space] [⌫] [↵]
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (44 * d).toInt(),
            )
        }

        val switchBtn = makeKeyButton("🌐", "#161D28", "#E2E8F0", 48f) {
            hapticTick()
            switchBackToKeyboard()
        }
        val cancelBtn = makeKeyButton("App", "#161D28", "#94A3B8", 54f) {
            hapticTick()
            if (micState == ImeMicState.LISTENING) {
                cancelDictation()
            } else {
                startActivity(
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        val spaceBtn = makeKeyButton("Space", "#111722", "#94A3B8", 0f, weight = 1f) {
            hapticTick()
            currentInputConnection?.commitText(" ", 1)
        }
        val backBtn = makeKeyButton("⌫", "#161D28", "#E2E8F0", 52f) {
            hapticTick()
            currentInputConnection?.deleteSurroundingText(1, 0)
        }.apply {
            setOnLongClickListener {
                hapticTick()
                deleteLastWord()
                true
            }
        }
        val enterBtn = makeKeyButton("↵", "#0E7490", "#FFFFFF", 52f) {
            hapticTick()
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }

        bottomRow.addView(switchBtn)
        bottomRow.addView(spacer(6))
        bottomRow.addView(cancelBtn)
        bottomRow.addView(spacer(6))
        bottomRow.addView(spaceBtn)
        bottomRow.addView(spacer(6))
        bottomRow.addView(backBtn)
        bottomRow.addView(spacer(6))
        bottomRow.addView(enterBtn)
        root.addView(bottomRow)

        rootView = root
        statusView = sText
        langChip = lChip
        styleChip = stChip
        cancelOrAppBtn = cancelBtn
        micOrb = orb

        updateChips()
        return root
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (micState == ImeMicState.LISTENING) {
            cancelDictation()
        }
        super.onFinishInputView(finishingInput)
    }

    private fun onMicPressed() {
        when (micState) {
            ImeMicState.IDLE -> startDictation()
            ImeMicState.LISTENING -> finishDictation()
            else -> Unit
        }
    }

    private fun startDictation() {
        val hasMic = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            Toast.makeText(this, "Grant Microphone permission in TinyFlow", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (!modelManager.hasAnySpeechPack() || !modelManager.hasRequiredHelpers()) {
            Toast.makeText(this, "Download a TinyASR model in TinyFlow first", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }

        hapticTick()
        setMicState(ImeMicState.LISTENING, "Listening…")
        scope.launch {
            val vocab = db.libraryDao().observeVocabulary().first()
            val ok = asrEngine.startListening(
                preferredLanguage = currentPrefs.activeLanguageCode,
                fallbackLanguage = currentPrefs.lastConfidentLanguage,
                threads = currentPrefs.tinyAsrThreads,
                usePara = currentPrefs.tinyParEnabled,
                dictionaryTerms = vocab,
            )
            if (!ok) {
                setMicState(ImeMicState.ERROR, "Couldn't start mic / model")
                delay(1000)
                setMicState(ImeMicState.IDLE, "Tap to speak · TinyASR")
            }
        }
    }

    private fun cancelDictation() {
        hapticTick()
        scope.launch {
            asrEngine.cancel()
            setMicState(ImeMicState.IDLE, "Cancelled")
            delay(500)
            if (micState == ImeMicState.IDLE) {
                statusView?.text = "Tap to speak · TinyASR"
            }
        }
    }

    private fun finishDictation() {
        hapticTick()
        setMicState(ImeMicState.PROCESSING, "Polishing…")
        scope.launch {
            val snippets = db.libraryDao().observeSnippets().first()
            val vocab = db.libraryDao().observeVocabulary().first()
            val result = asrEngine.stopAndTranscribe(
                preferredLanguage = currentPrefs.activeLanguageCode,
                styleId = currentPrefs.activeStyleId,
                autoPunctuation = currentPrefs.autoPunctuation,
                smartFormatting = currentPrefs.smartFormatting,
                usePara = currentPrefs.tinyParEnabled,
                fullContextPass = currentPrefs.fullContextPass,
                threads = currentPrefs.tinyAsrThreads,
                snippets = snippets,
                dictionaryTerms = vocab,
            )

            if (result.refinedText.isNotBlank()) {
                withContext(Dispatchers.Main) {
                    val ic = currentInputConnection
                    val before = ic?.getTextBeforeCursor(1, 0)?.toString().orEmpty()
                    val pad = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
                    ic?.commitText("$pad${result.refinedText}", 1)
                }
                db.dictationDao().insert(
                    DictationEntity(
                        createdAtMillis = System.currentTimeMillis(),
                        durationSec = result.durationSec,
                        rawText = result.rawText,
                        refinedText = result.refinedText,
                        styleName = formatStyleLabel(currentPrefs.activeStyleId),
                        modelName = result.engineLabel,
                        languageCode = result.detectedLanguage,
                        wordCount = result.wordCount,
                    )
                )
                prefs.setLastConfidentLanguage(result.detectedLanguage)
                setMicState(ImeMicState.SUCCESS, "Inserted ✓")
                delay(700)
            } else {
                setMicState(ImeMicState.ERROR, "No speech detected")
                delay(700)
            }
            setMicState(ImeMicState.IDLE, "Tap to speak · TinyASR")
        }
    }

    private fun setMicState(state: ImeMicState, message: String) {
        micState = state
        micOrb?.state = state
        statusView?.text = message
        statusView?.setTextColor(
            when (state) {
                ImeMicState.LISTENING -> Color.parseColor("#22D3EE")
                ImeMicState.PROCESSING -> Color.parseColor("#A78BFA")
                ImeMicState.SUCCESS -> Color.parseColor("#34D399")
                ImeMicState.ERROR -> Color.parseColor("#FB7185")
                ImeMicState.IDLE -> Color.parseColor("#94A3B8")
            }
        )
        cancelOrAppBtn?.text = if (state == ImeMicState.LISTENING) "✕" else "App"
    }

    private fun updateChips() {
        langChip?.text = currentPrefs.activeLanguageCode.uppercase().take(4)
        styleChip?.text = formatStyleLabel(currentPrefs.activeStyleId)
    }

    private fun cycleLanguage() {
        hapticTick()
        val downloaded = modelManager.getDownloadedLanguageCodes()
        val options = (listOf("auto") + downloaded).distinct()
        if (options.size <= 1) {
            Toast.makeText(this, "Download more languages in TinyFlow", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = options.indexOfFirst { it.equals(currentPrefs.activeLanguageCode, ignoreCase = true) }
        val next = options[(idx + 1) % options.size]
        scope.launch { prefs.setActiveLanguage(next) }
    }

    private fun cycleStyle() {
        hapticTick()
        val idx = styles.indexOf(currentPrefs.activeStyleId)
        val next = styles[(idx + 1) % styles.size]
        scope.launch { prefs.setActiveStyle(next) }
    }

    private fun switchBackToKeyboard() {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToPreviousInputMethod()
        } else {
            false
        }
        if (!switched) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
    }

    private fun deleteLastWord() {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(40, 0)?.toString().orEmpty()
        if (before.isEmpty()) return
        val trimmed = before.trimEnd()
        val lastSpace = trimmed.lastIndexOf(' ')
        val deleteCount = if (lastSpace >= 0) before.length - lastSpace - 1 else before.length
        ic.deleteSurroundingText(deleteCount.coerceAtLeast(1), 0)
    }

    private fun formatStyleLabel(styleId: String): String =
        styleId.removePrefix("style-").replaceFirstChar { it.uppercaseChar() }

    private fun hapticTick() {
        if (!currentPrefs.hapticsEnabled) return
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

    private fun makePillChip(text: String, fgHex: String, bgHex: String, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor(fgHex))
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 999f
                setStroke((1 * d).toInt().coerceAtLeast(1), Color.parseColor(fgHex))
            }
            setPadding((11 * d).toInt(), (5 * d).toInt(), (11 * d).toInt(), (5 * d).toInt())
            setOnClickListener { onClick() }
        }
    }

    private fun makeKeyButton(
        text: String,
        bgHex: String,
        fgHex: String,
        widthDp: Float,
        weight: Float = 0f,
        onClick: () -> Unit,
    ): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor(fgHex))
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 14 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), Color.parseColor("#232E40"))
            }
            layoutParams = if (weight > 0f) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
            } else {
                LinearLayout.LayoutParams((widthDp * d).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)
            }
            setOnClickListener { onClick() }
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) v.alpha = 0.72f
                else if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) v.alpha = 1f
                false
            }
        }
    }

    private fun spacer(dp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams((dp * resources.displayMetrics.density).toInt(), 1)
    }
}

/**
 * 60fps Obsidian + Electric Cyan / Soft Indigo glowing voice pill inside the keyboard.
 */
private class ImeMicPillView(context: Context) : View(context) {

    var state: ImeMicState = ImeMicState.IDLE
        set(value) {
            field = value
            invalidate()
        }

    var amplitude: Float = 0f
        set(value) {
            field = field * 0.5f + value * 0.5f
            if (state == ImeMicState.LISTENING) invalidate()
        }

    private var phase = 0f
    private val rect = RectF()
    private val matrix = Matrix()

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
            if (state == ImeMicState.LISTENING || state == ImeMicState.PROCESSING) {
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
        val pad = 3f * d
        rect.set(pad, pad, width - pad, height - pad)
        val radius = rect.height() / 2f

        bgPaint.color = when (state) {
            ImeMicState.LISTENING -> Color.parseColor("#0D2433")
            ImeMicState.PROCESSING -> Color.parseColor("#14182B")
            ImeMicState.SUCCESS -> Color.parseColor("#0B2620")
            ImeMicState.ERROR -> Color.parseColor("#2A1219")
            ImeMicState.IDLE -> Color.parseColor("#121927")
        }
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        borderPaint.strokeWidth = if (state == ImeMicState.PROCESSING || state == ImeMicState.LISTENING) 2.8f * d else 1.8f * d
        when (state) {
            ImeMicState.PROCESSING -> {
                val sg = SweepGradient(width / 2f, height / 2f, sweepColors, null)
                matrix.setRotate(phase * 360f, width / 2f, height / 2f)
                sg.setLocalMatrix(matrix)
                borderPaint.shader = sg
            }
            ImeMicState.LISTENING, ImeMicState.IDLE -> {
                borderPaint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#818CF8"),
                    Shader.TileMode.CLAMP,
                )
            }
            ImeMicState.SUCCESS -> {
                borderPaint.shader = null
                borderPaint.color = Color.parseColor("#34D399")
            }
            ImeMicState.ERROR -> {
                borderPaint.shader = null
                borderPaint.color = Color.parseColor("#FB7185")
            }
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cx = width / 2f
        val cy = height / 2f

        when (state) {
            ImeMicState.IDLE -> {
                val heights = floatArrayOf(12f, 22f, 34f, 22f, 12f)
                val barW = 5f * d
                val gap = 6f * d
                val totalW = heights.size * barW + (heights.size - 1) * gap
                var bx = cx - totalW / 2f
                barPaint.shader = LinearGradient(
                    bx, cy - 18f * d, bx + totalW, cy + 18f * d,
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

            ImeMicState.LISTENING -> {
                val count = 13
                val barW = 4.5f * d
                val gap = 6.5f * d
                val totalW = count * barW + (count - 1) * gap
                var bx = cx - totalW / 2f
                barPaint.shader = LinearGradient(
                    bx, 0f, bx + totalW, 0f,
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#A78BFA"),
                    Shader.TileMode.CLAMP,
                )
                val amp = amplitude.coerceAtLeast(0.2f)
                for (i in 0 until count) {
                    val env = sin((i.toFloat() / (count - 1)) * 3.14159f)
                    val w = (0.4f + 0.6f * abs(sin(phase * 6.283f * 2f + i * 0.55f))).toFloat()
                    val h = ((8f + 40f * amp * env * w) * d).coerceAtMost(height - 16f * d)
                    canvas.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW, barW, barPaint)
                    bx += barW + gap
                }
                barPaint.shader = null
            }

            ImeMicState.PROCESSING -> {
                textPaint.textSize = 15f * d
                textPaint.color = Color.parseColor("#E0F2FE")
                val dots = ".".repeat(((phase * 3).toInt() % 3) + 1)
                canvas.drawText("Polishing$dots", cx, cy + 5.5f * d, textPaint)
            }

            ImeMicState.SUCCESS -> {
                iconPaint.color = Color.parseColor("#34D399")
                iconPaint.strokeWidth = 3.6f * d
                canvas.drawLine(cx - 12f * d, cy + 1f * d, cx - 3f * d, cy + 10f * d, iconPaint)
                canvas.drawLine(cx - 3f * d, cy + 10f * d, cx + 13f * d, cy - 9f * d, iconPaint)
            }

            ImeMicState.ERROR -> {
                iconPaint.color = Color.parseColor("#FB7185")
                iconPaint.strokeWidth = 3.2f * d
                val s = 9f * d
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, iconPaint)
                canvas.drawLine(cx - s, cy + s, cx + s, cy - s, iconPaint)
            }
        }
    }
}
