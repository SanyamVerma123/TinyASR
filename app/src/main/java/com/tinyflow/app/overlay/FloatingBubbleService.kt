package com.tinyflow.app.overlay

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.tinyflow.app.R
import com.tinyflow.app.accessibility.TinyFlowAccessibilityService
import com.tinyflow.app.asr.LocalDictationRefiner
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.DockEdge
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class BubblePhase { COLLAPSED, LISTENING, PROCESSING }

/**
 * Foreground WindowManager overlay service powered exclusively by TinyASR INT4 + tinylid auto-detect
 * and HuggingFace model pack downloads (no Android built-in SpeechRecognizer).
 */
class FloatingBubbleService : LifecycleService(), SavedStateRegistryOwner {

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    private lateinit var windowManager: WindowManager
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var overlayView: ComposeView
    private lateinit var prefs: TinyFlowPreferences
    private lateinit var database: TinyFlowDatabase
    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var tinyAsrEngine: TinyAsrEngine

    companion object {
        const val ACTION_STOP = "com.tinyflow.app.action.STOP_OVERLAY"
        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()
    }

    private var partialJob: Job? = null
    private var lidJob: Job? = null
    private var bubblePhase by mutableStateOf(BubblePhase.COLLAPSED)
    private var isStartingMic by mutableStateOf(false)
    private var dockEdge by mutableStateOf(DockEdge.RIGHT)
    private var liveTranscript by mutableStateOf("")
    private var listeningStartMillis = 0L

    private val edgeMarginPx: Int
        get() = (14 * resources.displayMetrics.density).roundToInt()

    private val collapsedSizePx: Int
        get() = (56 * resources.displayMetrics.density).roundToInt()

    private val expandedWidthPx: Int
        get() = (224 * resources.displayMetrics.density).roundToInt()

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        prefs = TinyFlowPreferences(this)
        database = TinyFlowDatabase.getInstance(this)
        modelManager = TinyAsrModelManager(this)
        tinyAsrEngine = TinyAsrEngine(modelManager)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        startForegroundNotification()
        setupOverlayWindow()
        _isServiceRunning.value = true

        lifecycleScope.launch {
            val initial = prefs.prefsFlow.first()
            dockEdge = initial.dockEdge
            reanchorForState(expanded = false)

            combine(
                prefs.prefsFlow,
                TinyFlowAccessibilityService.isCursorOrKeyboardActive,
            ) { prefState, cursorActive ->
                !prefState.onlyShowOnTextCursor || cursorActive || bubblePhase != BubblePhase.COLLAPSED
            }.collect { shouldShow ->
                overlayView.visibility = if (shouldShow) View.VISIBLE else View.GONE
            }
        }
    }

    private fun setupOverlayWindow() {
        val screenWidth = resources.displayMetrics.widthPixels
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - edgeMarginPx - collapsedSizePx
            y = (resources.displayMetrics.heightPixels * 0.60f).roundToInt()
        }

        overlayView = ComposeView(this).apply {
            visibility = View.GONE
            setViewTreeLifecycleOwner(this@FloatingBubbleService)
            setViewTreeSavedStateRegistryOwner(this@FloatingBubbleService)
            setContent {
                val prefState by prefs.prefsFlow.collectAsState(initial = TinyFlowPrefsState())
                FloatingBubblePill(
                    phase = bubblePhase,
                    isStarting = isStartingMic,
                    transparencyPercent = prefState.bubbleTransparency,
                    dockEdge = dockEdge,
                    onTap = ::handleSingleTap,
                    onDrag = ::handleDragDelta,
                    onDragEnd = ::snapToNearestEdge,
                )
            }
        }
        windowManager.addView(overlayView, layoutParams)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun handleSingleTap() {
        if (isStartingMic) return
        when (bubblePhase) {
            BubblePhase.COLLAPSED -> startListening()
            BubblePhase.LISTENING -> stopAndProcess()
            BubblePhase.PROCESSING -> Unit
        }
    }

    private fun startListening() {
        // Stay cleanly collapsed while loading the model and opening AudioRecord
        // so the pill never flashes "TinyASR refining…" or expands twice before speaking.
        isStartingMic = true
        liveTranscript = ""

        lifecycleScope.launch {
            val currentPrefs = prefs.prefsFlow.first()
            if (!modelManager.isPackInstalled(currentPrefs.activeSpeechModelId)) {
                modelManager.installPackWithCoreModules(currentPrefs.activeSpeechModelId)
            }

            if (!TinyAsrEngine.isNativeLoaded) {
                isStartingMic = false
                Toast.makeText(
                    this@FloatingBubbleService,
                    "Add libtinyasr.a native library to enable on-device speech",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }

            val initialized = tinyAsrEngine.ensureInitialized(
                packId = currentPrefs.activeSpeechModelId,
                useVad = currentPrefs.tinyAsrVadEnabled,
                useLid = true,
                usePar = currentPrefs.tinyAsrParEnabled,
                threads = currentPrefs.tinyAsrThreads,
            )
            if (!initialized) {
                isStartingMic = false
                bubblePhase = BubblePhase.COLLAPSED
                reanchorForState(expanded = false)
                Toast.makeText(
                    this@FloatingBubbleService,
                    "Unable to initialize TinyASR model pack",
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }

            partialJob?.cancel()
            partialJob = launch {
                tinyAsrEngine.partialTranscript.collect { text ->
                    if (text.isNotBlank()) liveTranscript = text
                }
            }

            lidJob?.cancel()
            lidJob = launch {
                tinyAsrEngine.detectedLanguage.collect { iso ->
                    if (!iso.isNullOrBlank()) {
                        val wasMissing = !modelManager.isPackInstalled(
                            com.tinyflow.app.asr.TinyAsrCatalog.resolvePackForLanguage(iso).id
                        )
                        val matchedPack = modelManager.ensurePackForAutoDetectedLanguage(
                            isoCode = iso,
                            autoDownload = true,
                        )
                        if (matchedPack != null && matchedPack.id != currentPrefs.activeSpeechModelId) {
                            prefs.setSpeechModel(matchedPack.id)
                            if (wasMissing) {
                                Toast.makeText(
                                    this@FloatingBubbleService,
                                    "Detected $iso — downloaded ${matchedPack.extractedName}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                }
            }

            val started = tinyAsrEngine.startStreaming(lifecycleScope, cacheDir = cacheDir)
            isStartingMic = false
            if (!started) {
                Toast.makeText(
                    this@FloatingBubbleService,
                    "Microphone unavailable — check recording permission",
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }

            listeningStartMillis = System.currentTimeMillis()
            bubblePhase = BubblePhase.LISTENING
            reanchorForState(expanded = true)
        }
    }

    private fun stopAndProcess() {
        bubblePhase = BubblePhase.PROCESSING
        val durationSec = ((System.currentTimeMillis() - listeningStartMillis) / 1000L).toInt().coerceAtLeast(1)

        lifecycleScope.launch {
            partialJob?.cancel()
            partialJob = null
            lidJob?.cancel()
            lidJob = null

            val capturedRaw = tinyAsrEngine.stopAndFinalize().ifBlank { liveTranscript }.trim()
            if (capturedRaw.isEmpty()) {
                Toast.makeText(
                    this@FloatingBubbleService,
                    "No speech captured — speak clearly while pill is open",
                    Toast.LENGTH_SHORT,
                ).show()
                bubblePhase = BubblePhase.COLLAPSED
                reanchorForState(expanded = false)
                val prefsNow = prefs.prefsFlow.first()
                val shouldStayVisible = !prefsNow.onlyShowOnTextCursor ||
                    TinyFlowAccessibilityService.isCursorOrKeyboardActive.value
                overlayView.visibility = if (shouldStayVisible) View.VISIBLE else View.GONE
                return@launch
            }

            val currentPrefs = prefs.prefsFlow.first()
            val vocabTerms = database.libraryDao().observeVocabulary().first()
            val snippets = database.libraryDao().observeSnippets().first()
            var prepared = capturedRaw
            for (entry in vocabTerms) {
                val canonical = entry.term.trim()
                if (canonical.isEmpty()) continue
                val aliases = listOf(canonical) + entry.phoneticHint.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                for (candidate in aliases) {
                    val regex = Regex("\\b${Regex.escape(candidate)}\\b", RegexOption.IGNORE_CASE)
                    prepared = prepared.replace(regex, canonical)
                }
            }
            for (snippet in snippets) {
                if (!snippet.enabled || snippet.triggerPhrase.isBlank()) continue
                val regex = Regex("\\b${Regex.escape(snippet.triggerPhrase.trim())}\\b", RegexOption.IGNORE_CASE)
                prepared = prepared.replace(regex, snippet.expansion.trim())
            }

            val refined = if (currentPrefs.activeRefinementModelId == "local-verbatim-tinyasr") {
                prepared
            } else {
                LocalDictationRefiner.refine(
                    rawText = prepared,
                    styleId = currentPrefs.activeStyleId,
                    autoPunctuation = currentPrefs.autoPunctuation,
                    smartFormatting = currentPrefs.smartFormatting,
                    splitParagraphs = currentPrefs.tinyAsrParEnabled,
                )
            }

            database.dictationDao().insert(
                DictationEntity(
                    createdAtMillis = System.currentTimeMillis(),
                    durationSec = durationSec,
                    rawText = capturedRaw,
                    refinedText = refined,
                    styleName = currentPrefs.activeStyleId,
                    modelName = "TinyASR INT4 (Auto-Detect) + Local Refiner",
                )
            )

            val inserted = TinyFlowAccessibilityService.insertTextAtFocusedCursor(refined)
            if (!inserted) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("TinyFlow Dictation", refined))
                Toast.makeText(
                    this@FloatingBubbleService,
                    "No writing field active — copied to clipboard",
                    Toast.LENGTH_SHORT,
                ).show()
            }

            bubblePhase = BubblePhase.COLLAPSED
            reanchorForState(expanded = false)
            val shouldStayVisible = !currentPrefs.onlyShowOnTextCursor ||
                TinyFlowAccessibilityService.isCursorOrKeyboardActive.value
            overlayView.visibility = if (shouldStayVisible) View.VISIBLE else View.GONE
        }
    }

    private fun handleDragDelta(dx: Float, dy: Float) {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val activeWidth = if (bubblePhase == BubblePhase.COLLAPSED) collapsedSizePx else expandedWidthPx
        layoutParams.x = (layoutParams.x + dx.roundToInt())
            .coerceIn(edgeMarginPx, screenWidth - edgeMarginPx - activeWidth)
        layoutParams.y = (layoutParams.y + dy.roundToInt())
            .coerceIn(edgeMarginPx, screenHeight - edgeMarginPx - collapsedSizePx)
        windowManager.updateViewLayout(overlayView, layoutParams)
    }

    private fun snapToNearestEdge() {
        val screenWidth = resources.displayMetrics.widthPixels
        val activeWidth = if (bubblePhase == BubblePhase.COLLAPSED) collapsedSizePx else expandedWidthPx
        val centerX = layoutParams.x + activeWidth / 2
        val targetEdge = if (centerX < screenWidth / 2) DockEdge.LEFT else DockEdge.RIGHT
        dockEdge = targetEdge

        val targetX = if (targetEdge == DockEdge.LEFT) {
            edgeMarginPx
        } else {
            screenWidth - edgeMarginPx - activeWidth
        }

        ValueAnimator.ofInt(layoutParams.x, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                layoutParams.x = anim.animatedValue as Int
                windowManager.updateViewLayout(overlayView, layoutParams)
            }
            start()
        }

        lifecycleScope.launch { prefs.setDockEdge(targetEdge) }
    }

    private fun reanchorForState(expanded: Boolean) {
        val screenWidth = resources.displayMetrics.widthPixels
        val widthPx = if (expanded) expandedWidthPx else collapsedSizePx
        layoutParams.x = if (dockEdge == DockEdge.LEFT) {
            edgeMarginPx
        } else {
            (screenWidth - edgeMarginPx - widthPx).coerceAtLeast(edgeMarginPx)
        }
        windowManager.runCatchingSafe(overlayView, layoutParams)
    }

    private fun startForegroundNotification() {
        val channelId = "tinyflow_overlay"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(channelId, "TinyFlow Floating Bar", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("TinyFlow Floating Bar")
            .setContentText("TinyASR INT4 auto-detect active")
            .setSmallIcon(R.drawable.ic_lotus)
            .build()
        startForeground(1001, notification)
    }

    private fun WindowManager.runCatchingSafe(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                updateViewLayout(view, params)
            }
        } catch (_: IllegalArgumentException) {
            // View detached during shutdown
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        _isServiceRunning.value = false
        partialJob?.cancel()
        lidJob?.cancel()
        if (::tinyAsrEngine.isInitialized) {
            tinyAsrEngine.release()
        }
        if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
            try {
                windowManager.removeView(overlayView)
            } catch (_: IllegalArgumentException) {
                // Already removed
            }
        }
    }
}

@Composable
fun FloatingBubblePill(
    phase: BubblePhase,
    isStarting: Boolean = false,
    transparencyPercent: Int,
    dockEdge: DockEdge,
    onTap: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val t = transparencyPercent.coerceIn(0, 75) / 100f
    val topAlpha = (0.94f - t * 0.90f + 0.04f).coerceIn(0.24f, 0.97f)
    val bottomAlpha = (0.94f - t * 0.90f - 0.09f).coerceIn(0.20f, 0.92f)
    val rimAlpha = (0.98f - t * 0.52f).coerceIn(0.45f, 0.98f)
    val sheenAlpha = (0.90f - t * 0.65f).coerceIn(0.32f, 0.92f)

    val isExpanded = phase != BubblePhase.COLLAPSED
    val shape = RoundedCornerShape(28.dp)

    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(phase) {
        if (phase == BubblePhase.LISTENING) {
            elapsedSeconds = 0
            while (true) {
                delay(1000L)
                elapsedSeconds += 1
            }
        } else {
            elapsedSeconds = 0
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "voiceInput")
    val squareRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "squareSpin",
    )

    Box(
        modifier = Modifier
            .animateContentSize(animationSpec = tween(durationMillis = 180))
            .width(if (isExpanded) 224.dp else 56.dp)
            .height(56.dp)
            .shadow(
                elevation = 14.dp,
                shape = shape,
                ambientColor = Color(0xFF0F172A).copy(alpha = 0.14f),
                spotColor = Color(0xFF38BDF8).copy(alpha = 0.18f),
            )
            .clip(shape)
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = topAlpha),
                        Color(0xFFF8FBFF).copy(alpha = bottomAlpha),
                    )
                )
            )
            .border(width = 1.dp, color = Color.White.copy(alpha = rimAlpha), shape = shape)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onTap() })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Top specular sheen
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp)
                .height(18.dp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = sheenAlpha), Color.Transparent)
                    )
                )
        )

        if (!isExpanded) {
            val startingPulse by infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 0.52f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 650, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "startingPulse",
            )
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = if (isStarting) "Opening microphone" else "Start TinyASR Voice Input",
                tint = Color(0xFF0369A1),
                modifier = Modifier
                    .size(24.dp)
                    .alpha(if (isStarting) startingPulse else 1f),
            )
        } else {
            val formattedTime = "%02d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (dockEdge == DockEdge.LEFT) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(squareRotation)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF0284C7))
                    )
                }

                if (phase == BubblePhase.PROCESSING) {
                    Text(
                        text = "TinyASR refining…",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF334155),
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(12) { idx ->
                            val barHeight by infiniteTransition.animateFloat(
                                initialValue = 3f,
                                targetValue = 14f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durationMillis = 480 + (idx % 4) * 110),
                                    repeatMode = RepeatMode.Reverse,
                                ),
                                label = "bar_$idx",
                            )
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .height(barHeight.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF0284C7))
                            )
                        }
                    }
                    Text(
                        text = formattedTime,
                        fontSize = 12.sp,
                        color = Color(0xFF64748B),
                    )
                }

                if (dockEdge == DockEdge.RIGHT) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(squareRotation)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF0284C7))
                    )
                }
            }
        }
    }
}
