package com.tinyflow.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tinyflow.app.accessibility.TinyFlowAccessibilityService
import com.tinyflow.app.asr.ModelDownloadProgress
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrLanguageRow
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.asr.TinyAsrNative
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.DockEdge
import com.tinyflow.app.data.SnippetEntity
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import com.tinyflow.app.data.VocabularyEntity
import com.tinyflow.app.overlay.FloatingBubbleService
import com.tinyflow.app.ui.theme.ObsidianColors
import com.tinyflow.app.ui.theme.TinyFlowTheme
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    MODELS("Models", Icons.Rounded.Language),
    LIBRARY("Library", Icons.Rounded.Book),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private val STYLE_OPTIONS = listOf(
    "style-clean" to "Clean",
    "style-email" to "Email",
    "style-bullet" to "Bullet",
    "style-raw" to "Raw",
)

class MainActivity : ComponentActivity() {
    private lateinit var modelManager: TinyAsrModelManager
    private lateinit var asrEngine: TinyAsrEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        modelManager = TinyAsrModelManager(this)
        asrEngine = TinyAsrEngine(this, modelManager)
        val db = TinyFlowDatabase.getInstance(this)
        val prefs = TinyFlowPreferences(this)

        setContent {
            TinyFlowTheme {
                TinyFlowApp(
                    modelManager = modelManager,
                    asrEngine = asrEngine,
                    db = db,
                    prefs = prefs,
                )
            }
        }
    }

    override fun onDestroy() {
        asrEngine.releaseAll()
        super.onDestroy()
    }
}

@Composable
private fun TinyFlowApp(
    modelManager: TinyAsrModelManager,
    asrEngine: TinyAsrEngine,
    db: TinyFlowDatabase,
    prefs: TinyFlowPreferences,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var selectedTab by remember { mutableStateOf(AppTab.HOME) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasAccessibility by remember { mutableStateOf(TinyFlowAccessibilityService.isServiceEnabled()) }

    val prefsState by prefs.prefsFlow.collectAsState(initial = TinyFlowPrefsState())
    val dictations by db.dictationDao().observeAll().collectAsState(initial = emptyList())
    val snippets by db.libraryDao().observeSnippets().collectAsState(initial = emptyList())
    val vocabulary by db.libraryDao().observeVocabulary().collectAsState(initial = emptyList())
    val bubbleRunning by FloatingBubbleService.isRunning.collectAsState()
    val downloadProgress by modelManager.downloadProgress.collectAsState()
    val catalogRefresh by modelManager.refreshVersion.collectAsState()
    val isRecording by asrEngine.isRecording.collectAsState()
    val liveAmp by asrEngine.liveAmplitude.collectAsState()
    val livePartial by asrEngine.livePartial.collectAsState()
    val engineStatus by asrEngine.engineStatus.collectAsState()
    val activeLang by asrEngine.activeLanguage.collectAsState()

    val languageRows = remember(catalogRefresh) { modelManager.getLanguageRows() }
    val downloadedCount = remember(catalogRefresh) { modelManager.getDownloadedLanguageCodes().size }
    val downloadedMb = remember(catalogRefresh) { modelManager.totalDownloadedBytes() / (1024 * 1024) }

    LaunchedEffect(Unit) {
        modelManager.refreshCatalog(force = false)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                hasOverlayPermission = Settings.canDrawOverlays(context)
                hasAccessibility = TinyFlowAccessibilityService.isServiceEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasMicPermission = result[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun requestMicAndNotif() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionLauncher.launch(perms)
    }

    fun toggleBubble(enable: Boolean) {
        if (enable) {
            if (!hasMicPermission) {
                requestMicAndNotif()
                return
            }
            if (!hasOverlayPermission) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    )
                )
                return
            }
            val intent = Intent(context, FloatingBubbleService::class.java)
            ContextCompat.startForegroundService(context, intent)
        } else {
            context.stopService(Intent(context, FloatingBubbleService::class.java))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF0C1220),
                        ObsidianColors.Background,
                        Color(0xFF080A0F),
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(ObsidianColors.Cyan, ObsidianColors.Indigo)
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = Color(0xFF061018),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "TinyFlow",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        Text(
                            text = if (TinyAsrNative.isAvailable)
                                "TinyASR v${modelManager.libVersion} · On-device"
                            else "Telegram TinyASR · Ready",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = ObsidianColors.Cyan,
                        )
                    }
                }

                // Floating Pill toggle chip
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (bubbleRunning) Color(0xFF0D2834) else ObsidianColors.SurfaceElevated
                        )
                        .border(
                            1.dp,
                            if (bubbleRunning) ObsidianColors.Cyan.copy(alpha = 0.6f)
                            else ObsidianColors.Border,
                            CircleShape,
                        )
                        .clickable { toggleBubble(!bubbleRunning) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (bubbleRunning) ObsidianColors.Emerald else ObsidianColors.TextMuted
                            )
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (bubbleRunning) "Pill On" else "Pill Off",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (bubbleRunning) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                    )
                }
            }

            // Global download banner
            AnimatedVisibility(visible = downloadProgress != null) {
                downloadProgress?.let { dp ->
                    DownloadBanner(
                        progress = dp,
                        onDismiss = { modelManager.clearDownloadError() },
                    )
                }
            }

            // Screen content
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (selectedTab) {
                    AppTab.HOME -> HomeScreen(
                        dictations = dictations,
                        hasMicPermission = hasMicPermission,
                        hasOverlayPermission = hasOverlayPermission,
                        hasAccessibility = hasAccessibility,
                        hasSpeechPack = downloadedCount > 0 && modelManager.hasRequiredHelpers(),
                        isRecording = isRecording,
                        liveAmp = liveAmp,
                        livePartial = livePartial,
                        engineStatus = engineStatus,
                        activeLang = activeLang,
                        prefsState = prefsState,
                        onRequestMic = { requestMicAndNotif() },
                        onOpenOverlaySettings = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                )
                            )
                        },
                        onOpenAccessibilitySettings = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onGoToModels = { selectedTab = AppTab.MODELS },
                        onToggleRecord = {
                            if (!hasMicPermission) {
                                requestMicAndNotif()
                                return@HomeScreen
                            }
                            if (downloadedCount == 0 || !modelManager.hasRequiredHelpers()) {
                                selectedTab = AppTab.MODELS
                                Toast.makeText(
                                    context,
                                    "Download a TinyASR pack first",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@HomeScreen
                            }
                            scope.launch {
                                if (isRecording) {
                                    val result = asrEngine.stopAndTranscribe(
                                        styleId = prefsState.activeStyleId,
                                        autoPunctuation = prefsState.autoPunctuation,
                                        smartFormatting = prefsState.smartFormatting,
                                        usePara = prefsState.tinyParEnabled,
                                        snippets = snippets,
                                        dictionaryTerms = vocabulary,
                                    )
                                    if (result.refinedText.isNotBlank()) {
                                        db.dictationDao().insert(
                                            DictationEntity(
                                                createdAtMillis = System.currentTimeMillis(),
                                                durationSec = result.durationSec,
                                                rawText = result.rawText,
                                                refinedText = result.refinedText,
                                                styleName = prefsState.activeStyleId
                                                    .removePrefix("style-")
                                                    .replaceFirstChar { it.uppercaseChar() },
                                                modelName = result.engineLabel,
                                                languageCode = result.detectedLanguage,
                                                wordCount = result.wordCount,
                                            )
                                        )
                                        prefs.setLastConfidentLanguage(result.detectedLanguage)
                                    }
                                } else {
                                    asrEngine.startListening(
                                        preferredLanguage = prefsState.activeLanguageCode,
                                        fallbackLanguage = prefsState.lastConfidentLanguage,
                                        threads = prefsState.tinyAsrThreads,
                                        usePara = prefsState.tinyParEnabled,
                                        dictionaryTerms = vocabulary,
                                    )
                                }
                            }
                        },
                        onCopy = { text -> copyToClipboard(context, text) },
                        onDelete = { entry -> scope.launch { db.dictationDao().delete(entry) } },
                    )

                    AppTab.MODELS -> ModelsScreen(
                        rows = languageRows,
                        downloadedMb = downloadedMb,
                        activeLanguageCode = prefsState.activeLanguageCode,
                        helpersReady = modelManager.hasRequiredHelpers(),
                        onRefreshCatalog = {
                            scope.launch {
                                val ok = modelManager.refreshCatalog(force = true)
                                Toast.makeText(
                                    context,
                                    if (ok) "Catalog synced from Hugging Face" else "Using cached catalog",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onSelectLanguage = { code ->
                            scope.launch { prefs.setActiveLanguage(code) }
                        },
                        onDownload = { code ->
                            scope.launch {
                                val ok = modelManager.downloadLanguagePack(code)
                                if (ok) {
                                    Toast.makeText(
                                        context,
                                        "${code.uppercase()} ready offline",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                        onDeletePack = { fileName ->
                            modelManager.deletePack(fileName)
                        },
                    )

                    AppTab.LIBRARY -> LibraryScreen(
                        dictionary = vocabulary,
                        snippets = snippets,
                        onAddTerm = { term, misspelling ->
                            scope.launch {
                                db.libraryDao().upsertTerm(
                                    VocabularyEntity(term = term.trim(), phoneticHint = misspelling.trim())
                                )
                            }
                        },
                        onDeleteTerm = { term ->
                            scope.launch { db.libraryDao().deleteTerm(term) }
                        },
                        onAddSnippet = { trigger, expansion ->
                            scope.launch {
                                db.libraryDao().upsertSnippet(
                                    SnippetEntity(triggerPhrase = trigger.trim(), expansion = expansion.trim())
                                )
                            }
                        },
                        onDeleteSnippet = { snippet ->
                            scope.launch { db.libraryDao().deleteSnippet(snippet) }
                        },
                    )

                    AppTab.SETTINGS -> SettingsScreen(
                        prefsState = prefsState,
                        hasMic = hasMicPermission,
                        hasOverlay = hasOverlayPermission,
                        hasAccessibility = hasAccessibility,
                        onSetStyle = { scope.launch { prefs.setActiveStyle(it) } },
                        onSetAutoPunctuation = { scope.launch { prefs.setAutoPunctuation(it) } },
                        onSetSmartFormatting = { scope.launch { prefs.setSmartFormatting(it) } },
                        onSetTinyPar = { scope.launch { prefs.setTinyParEnabled(it) } },
                        onSetOpacity = { scope.launch { prefs.setBubbleOpacity(it) } },
                        onSetDockEdge = { scope.launch { prefs.setDockEdge(it) } },
                        onSetOnlyOnCursor = { scope.launch { prefs.setOnlyShowOnTextCursor(it) } },
                        onSetHaptics = { scope.launch { prefs.setHapticsEnabled(it) } },
                        onSetThreads = { scope.launch { prefs.setTinyAsrThreads(it) } },
                        onClearHistory = {
                            scope.launch {
                                db.dictationDao().clearAll()
                                Toast.makeText(context, "History cleared", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onOpenOverlay = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                )
                            )
                        },
                        onOpenAccessibility = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestMic = { requestMicAndNotif() },
                    )
                }
            }

            // Floating Glassmorphic Bottom Pill Nav
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(ObsidianColors.SurfaceElevated.copy(alpha = 0.96f))
                        .border(1.dp, ObsidianColors.BorderGlow, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppTab.entries.forEach { tab ->
                        val active = tab == selectedTab
                        val bgColor by animateColorAsState(
                            if (active) ObsidianColors.Cyan.copy(alpha = 0.16f) else Color.Transparent,
                            label = "navBg",
                        )
                        val tint by animateColorAsState(
                            if (active) ObsidianColors.Cyan else ObsidianColors.TextMuted,
                            label = "navTint",
                        )
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(bgColor)
                                .clickable { selectedTab = tab }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier.size(19.dp),
                            )
                            if (active) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = tab.label,
                                    color = ObsidianColors.Cyan,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ==================== HOME SCREEN ==================== */

@Composable
private fun HomeScreen(
    dictations: List<DictationEntity>,
    hasMicPermission: Boolean,
    hasOverlayPermission: Boolean,
    hasAccessibility: Boolean,
    hasSpeechPack: Boolean,
    isRecording: Boolean,
    liveAmp: Float,
    livePartial: String,
    engineStatus: String,
    activeLang: String,
    prefsState: TinyFlowPrefsState,
    onRequestMic: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGoToModels: () -> Unit,
    onToggleRecord: () -> Unit,
    onCopy: (String) -> Unit,
    onDelete: (DictationEntity) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val totalWords = remember(dictations) {
        dictations.sumOf {
            if (it.wordCount > 0) it.wordCount
            else it.refinedText.split(Regex("\\s+")).count { w -> w.isNotBlank() }
        }
    }
    val filtered = remember(dictations, search) {
        if (search.isBlank()) dictations
        else dictations.filter {
            it.refinedText.contains(search, ignoreCase = true) ||
                it.rawText.contains(search, ignoreCase = true)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Quick setup checklist (only while incomplete)
        if (!hasMicPermission || !hasOverlayPermission || !hasAccessibility || !hasSpeechPack) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(ObsidianColors.Surface)
                        .border(1.dp, ObsidianColors.BorderGlow, RoundedCornerShape(20.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Quick Setup",
                        style = MaterialTheme.typography.titleMedium,
                        color = ObsidianColors.Cyan,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!hasSpeechPack) {
                            SetupChip("Download Model", Icons.Rounded.Download, onGoToModels)
                        }
                        if (!hasMicPermission) {
                            SetupChip("Allow Mic", Icons.Rounded.Mic, onRequestMic)
                        }
                        if (!hasOverlayPermission) {
                            SetupChip("Overlay", Icons.Rounded.Layers, onOpenOverlaySettings)
                        }
                        if (!hasAccessibility) {
                            SetupChip("Auto-Insert", Icons.Rounded.AccessibilityNew, onOpenAccessibilitySettings)
                        }
                    }
                }
            }
        }

        // Hero quick-dictate card
        item {
            DictationHeroCard(
                isRecording = isRecording,
                amplitude = liveAmp,
                livePartial = livePartial,
                status = engineStatus,
                activeLang = if (prefsState.activeLanguageCode == "auto") "AUTO · ${activeLang.uppercase()}"
                else prefsState.activeLanguageCode.uppercase(),
                styleName = prefsState.activeStyleId.removePrefix("style-").replaceFirstChar { it.uppercaseChar() },
                onToggleRecord = onToggleRecord,
            )
        }

        // Compact insights strip
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatPill("Words", totalWords.toString(), ObsidianColors.Cyan, Modifier.weight(1f))
                StatPill("Sessions", dictations.size.toString(), ObsidianColors.Indigo, Modifier.weight(1f))
                StatPill(
                    "Mode",
                    if (prefsState.activeLanguageCode == "auto") "Auto" else prefsState.activeLanguageCode.uppercase(),
                    ObsidianColors.Violet,
                    Modifier.weight(1f),
                )
            }
        }

        // History header & search
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Recent Transcripts", style = MaterialTheme.typography.titleMedium)
                Text("${filtered.size}", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search history…", color = ObsidianColors.TextMuted) },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, null, tint = ObsidianColors.TextMuted, modifier = Modifier.size(18.dp))
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ObsidianColors.Cyan,
                    unfocusedBorderColor = ObsidianColors.Border,
                    focusedContainerColor = ObsidianColors.Surface,
                    unfocusedContainerColor = ObsidianColors.Surface,
                    focusedTextColor = ObsidianColors.TextPrimary,
                    unfocusedTextColor = ObsidianColors.TextPrimary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (filtered.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(ObsidianColors.Surface)
                        .border(1.dp, ObsidianColors.Border, RoundedCornerShape(20.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = ObsidianColors.Indigo,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("No transcripts yet", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Tap the mic above or turn on the floating pill to dictate into any app.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { entry ->
                TranscriptCard(
                    entry = entry,
                    onCopy = { onCopy(entry.refinedText) },
                    onDelete = { onDelete(entry) },
                )
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun DictationHeroCard(
    isRecording: Boolean,
    amplitude: Float,
    livePartial: String,
    status: String,
    activeLang: String,
    styleName: String,
    onToggleRecord: () -> Unit,
) {
    val inf = rememberInfiniteTransition(label = "wave")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 6.283f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        Color(0xFF101B2D),
                        Color(0xFF121826),
                        Color(0xFF17162E),
                    )
                )
            )
            .border(
                width = if (isRecording) 1.5.dp else 1.dp,
                brush = Brush.linearGradient(
                    if (isRecording) listOf(ObsidianColors.Cyan, ObsidianColors.Indigo, ObsidianColors.Violet)
                    else listOf(ObsidianColors.BorderGlow, ObsidianColors.Border)
                ),
                shape = RoundedCornerShape(24.dp),
            )
            .padding(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BadgeChip(activeLang, ObsidianColors.Cyan)
                BadgeChip(styleName, ObsidianColors.Indigo)
            }
            Text(
                text = if (isRecording) "Listening…" else status,
                style = MaterialTheme.typography.bodySmall,
                color = if (isRecording) ObsidianColors.Cyan else ObsidianColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(14.dp))

        // Live waveform visualizer
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
        ) {
            val count = 28
            val gap = 6.dp.toPx()
            val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(3f)
            val baseAmp = if (isRecording) amplitude.coerceAtLeast(0.18f) else 0.08f
            val brush = Brush.horizontalGradient(
                listOf(ObsidianColors.Cyan, ObsidianColors.Indigo, ObsidianColors.Violet)
            )
            for (i in 0 until count) {
                val env = sin((i.toFloat() / (count - 1)) * 3.14159f)
                val motion = 0.45f + 0.55f * abs(sin(phase * 1.4f + i * 0.42f))
                val h = (4.dp.toPx() + size.height * 0.85f * baseAmp * env * motion)
                val x = i * (barW + gap)
                val y = (size.height - h) / 2f
                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(x, y),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }
        }

        if (livePartial.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = livePartial,
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(14.dp))

        Button(
            onClick = onToggleRecord,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isRecording) ObsidianColors.Rose else ObsidianColors.Cyan,
                contentColor = Color(0xFF061018),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Icon(
                imageVector = if (isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (isRecording) "Stop & Format" else "Tap to Dictate",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
        }
    }
}

@Composable
private fun TranscriptCard(
    entry: DictationEntity,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val dateText = remember(entry.createdAtMillis) {
        SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(Date(entry.createdAtMillis))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BadgeChip(entry.languageCode.uppercase(), ObsidianColors.Cyan)
                BadgeChip(entry.styleName, ObsidianColors.Indigo)
                Text(dateText, style = MaterialTheme.typography.bodySmall)
            }
            Row {
                IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Rounded.ContentCopy,
                        "Copy",
                        tint = ObsidianColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        "Delete",
                        tint = ObsidianColors.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = entry.refinedText,
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianColors.TextPrimary,
        )
        if (entry.rawText.isNotBlank() && entry.rawText != entry.refinedText) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${entry.durationSec}s · ${entry.wordCount} words",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianColors.TextMuted,
            )
        }
    }
}

/* ==================== MODELS SCREEN ==================== */

@Composable
private fun ModelsScreen(
    rows: List<TinyAsrLanguageRow>,
    downloadedMb: Long,
    activeLanguageCode: String,
    helpersReady: Boolean,
    onRefreshCatalog: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onDownload: (String) -> Unit,
    onDeletePack: (String) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(rows, search) {
        if (search.isBlank()) rows
        else rows.filter {
            it.displayName.contains(search, ignoreCase = true) ||
                it.code.contains(search, ignoreCase = true) ||
                it.packFileName.contains(search, ignoreCase = true)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Telegram TinyASR", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${rows.size} languages · ${downloadedMb} MB offline",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                IconButton(onClick = onRefreshCatalog) {
                    Icon(Icons.Rounded.Refresh, "Refresh", tint = ObsidianColors.Cyan)
                }
            }
        }

        // Auto-detect card
        item {
            val isAuto = activeLanguageCode.equals("auto", ignoreCase = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (isAuto) Color(0xFF0D2834) else ObsidianColors.Surface)
                    .border(
                        1.dp,
                        if (isAuto) ObsidianColors.Cyan else ObsidianColors.Border,
                        RoundedCornerShape(18.dp),
                    )
                    .clickable { onSelectLanguage("auto") }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Auto-Detect (tinylid)",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isAuto) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                    )
                    Text(
                        if (helpersReady) "Silero VAD + tinylid + tinypar ready"
                        else "Helpers download automatically with your first pack",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (isAuto) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = ObsidianColors.Cyan)
                }
            }
        }

        // Quick preset chips
        item {
            val presets = remember(rows) { rows.filter { it.baseCode in setOf("en", "hi", "mr", "ur", "es", "fr") } }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { preset ->
                    val label = if (preset.isDownloaded) "${preset.displayName} ✓" else preset.displayName
                    SetupChip(
                        label = label,
                        icon = if (preset.isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                        onClick = {
                            if (preset.isDownloaded) onSelectLanguage(preset.code)
                            else onDownload(preset.code)
                        },
                    )
                }
            }
        }

        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search 75 languages…", color = ObsidianColors.TextMuted) },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, null, tint = ObsidianColors.TextMuted, modifier = Modifier.size(18.dp))
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ObsidianColors.Cyan,
                    unfocusedBorderColor = ObsidianColors.Border,
                    focusedContainerColor = ObsidianColors.Surface,
                    unfocusedContainerColor = ObsidianColors.Surface,
                    focusedTextColor = ObsidianColors.TextPrimary,
                    unfocusedTextColor = ObsidianColors.TextPrimary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        items(filtered, key = { it.code }) { row ->
            val selected = activeLanguageCode.equals(row.code, ignoreCase = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) Color(0xFF0D2834) else ObsidianColors.Surface)
                    .border(
                        1.dp,
                        if (selected) ObsidianColors.Cyan else ObsidianColors.Border,
                        RoundedCornerShape(16.dp),
                    )
                    .clickable {
                        if (row.isDownloaded) onSelectLanguage(row.code) else onDownload(row.code)
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(row.displayName, style = MaterialTheme.typography.titleMedium)
                        row.variantLabel?.let {
                            Spacer(Modifier.width(6.dp))
                            BadgeChip(it, ObsidianColors.Indigo)
                        }
                    }
                    Text(
                        "${row.packFileName} · v${row.version} · ~32 MB",
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianColors.TextMuted,
                    )
                }
                if (row.isDownloaded) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BadgeChip(
                            if (selected) "Active" else "Ready",
                            if (selected) ObsidianColors.Cyan else ObsidianColors.Emerald,
                        )
                        IconButton(
                            onClick = { onDeletePack(row.packFileName) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                "Delete",
                                tint = ObsidianColors.TextMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    IconButton(
                        onClick = { onDownload(row.code) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Download,
                            "Download",
                            tint = ObsidianColors.Cyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

/* ==================== LIBRARY SCREEN ==================== */

@Composable
private fun LibraryScreen(
    dictionary: List<VocabularyEntity>,
    snippets: List<SnippetEntity>,
    onAddTerm: (String, String) -> Unit,
    onDeleteTerm: (VocabularyEntity) -> Unit,
    onAddSnippet: (String, String) -> Unit,
    onDeleteSnippet: (SnippetEntity) -> Unit,
) {
    var mode by remember { mutableIntStateOf(0) } // 0 = Dictionary, 1 = Snippets
    var showAddDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Library", style = MaterialTheme.typography.headlineSmall)
            Button(
                onClick = { showAddDialog = true },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ObsidianColors.Cyan,
                    contentColor = Color(0xFF061018),
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (mode == 0) "Add Word" else "Add Snippet", fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .background(ObsidianColors.Surface)
                .border(1.dp, ObsidianColors.Border, CircleShape)
                .padding(4.dp),
        ) {
            listOf("Dictionary (${dictionary.size})", "Snippets (${snippets.size})").forEachIndexed { i, title ->
                val active = mode == i
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (active) ObsidianColors.SurfaceHighest else Color.Transparent)
                        .clickable { mode = i }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (mode == 0) {
                if (dictionary.isEmpty()) {
                    item {
                        Text(
                            "Add names, technical terms, or misspellings. TinyASR uses them directly for context biasing and auto-correction.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                items(dictionary, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(ObsidianColors.Surface)
                            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.term, style = MaterialTheme.typography.titleMedium)
                            if (item.phoneticHint.isNotBlank()) {
                                Text(
                                    "Replaces: \"${item.phoneticHint}\" → \"${item.term}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianColors.Cyan,
                                )
                            }
                        }
                        IconButton(onClick = { onDeleteTerm(item) }) {
                            Icon(Icons.Rounded.DeleteOutline, "Delete", tint = ObsidianColors.TextMuted)
                        }
                    }
                }
            } else {
                if (snippets.isEmpty()) {
                    item {
                        Text(
                            "Create voice shortcuts like \"my email\" → full signature block that expand instantly when spoken.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                items(snippets, key = { it.id }) { snip ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(ObsidianColors.Surface)
                            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BadgeChip("\"${snip.triggerPhrase}\"", ObsidianColors.Indigo)
                            IconButton(onClick = { onDeleteSnippet(snip) }, modifier = Modifier.size(30.dp)) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    "Delete",
                                    tint = ObsidianColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(snip.expansion, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }

    if (showAddDialog) {
        var fieldA by remember { mutableStateOf("") }
        var fieldB by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = ObsidianColors.SurfaceElevated,
            title = {
                Text(if (mode == 0) "Add Dictionary Term" else "Add Voice Snippet")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = fieldA,
                        onValueChange = { fieldA = it },
                        label = { Text(if (mode == 0) "Correct word / name" else "Spoken trigger") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = fieldB,
                        onValueChange = { fieldB = it },
                        label = {
                            Text(if (mode == 0) "Misspelling to replace (optional)" else "Expanded text")
                        },
                        maxLines = if (mode == 0) 1 else 4,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (fieldA.isNotBlank() && (mode == 0 || fieldB.isNotBlank())) {
                            if (mode == 0) onAddTerm(fieldA, fieldB) else onAddSnippet(fieldA, fieldB)
                            showAddDialog = false
                        }
                    }
                ) {
                    Text("Save", color = ObsidianColors.Cyan, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel", color = ObsidianColors.TextSecondary)
                }
            },
        )
    }
}

/* ==================== SETTINGS SCREEN ==================== */

@Composable
private fun SettingsScreen(
    prefsState: TinyFlowPrefsState,
    hasMic: Boolean,
    hasOverlay: Boolean,
    hasAccessibility: Boolean,
    onSetStyle: (String) -> Unit,
    onSetAutoPunctuation: (Boolean) -> Unit,
    onSetSmartFormatting: (Boolean) -> Unit,
    onSetTinyPar: (Boolean) -> Unit,
    onSetOpacity: (Int) -> Unit,
    onSetDockEdge: (DockEdge) -> Unit,
    onSetOnlyOnCursor: (Boolean) -> Unit,
    onSetHaptics: (Boolean) -> Unit,
    onSetThreads: (Int) -> Unit,
    onClearHistory: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onRequestMic: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Settings", style = MaterialTheme.typography.headlineSmall) }

        // Formatting style
        item {
            SettingsCard("Writing Style & Formatting") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    STYLE_OPTIONS.forEach { (id, label) ->
                        val active = prefsState.activeStyleId == id
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) ObsidianColors.Cyan else ObsidianColors.SurfaceHighest)
                                .clickable { onSetStyle(id) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color(0xFF061018) else ObsidianColors.TextPrimary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                ToggleRow("Auto-punctuation", prefsState.autoPunctuation, onSetAutoPunctuation)
                ToggleRow("Smart self-corrections & lists", prefsState.smartFormatting, onSetSmartFormatting)
                ToggleRow("Paragraph splitting (tinypar)", prefsState.tinyParEnabled, onSetTinyPar)
            }
        }

        // Floating pill
        item {
            SettingsCard("Floating Pill") {
                Text(
                    "Opacity: ${prefsState.bubbleOpacity}%",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = prefsState.bubbleOpacity.toFloat(),
                    onValueChange = { onSetOpacity(it.toInt()) },
                    valueRange = 40f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = ObsidianColors.Cyan,
                        activeTrackColor = ObsidianColors.Cyan,
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DockEdge.entries.forEach { edge ->
                        val active = prefsState.dockEdge == edge
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Color(0xFF0D2834) else ObsidianColors.SurfaceHighest)
                                .border(
                                    1.dp,
                                    if (active) ObsidianColors.Cyan else ObsidianColors.Border,
                                    RoundedCornerShape(12.dp),
                                )
                                .clickable { onSetDockEdge(edge) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Dock ${edge.name.lowercase().replaceFirstChar { it.uppercaseChar() }}",
                                color = if (active) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                ToggleRow("Only show when typing", prefsState.onlyShowOnTextCursor, onSetOnlyOnCursor)
                ToggleRow("Haptic feedback", prefsState.hapticsEnabled, onSetHaptics)
            }
        }

        // TinyASR Performance
        item {
            SettingsCard("TinyASR Engine Threads") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 4, 6).forEach { t ->
                        val active = prefsState.tinyAsrThreads == t
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Color(0xFF0D2834) else ObsidianColors.SurfaceHighest)
                                .border(
                                    1.dp,
                                    if (active) ObsidianColors.Indigo else ObsidianColors.Border,
                                    RoundedCornerShape(12.dp),
                                )
                                .clickable { onSetThreads(t) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "$t×",
                                fontWeight = FontWeight.Bold,
                                color = if (active) ObsidianColors.Indigo else ObsidianColors.TextPrimary,
                            )
                        }
                    }
                }
            }
        }

        // Permissions
        item {
            SettingsCard("Permissions") {
                PermRow("Microphone", hasMic, onRequestMic)
                PermRow("Display Over Other Apps", hasOverlay, onOpenOverlay)
                PermRow("Accessibility Auto-Insert", hasAccessibility, onOpenAccessibility)
            }
        }

        item {
            Button(
                onClick = onClearHistory,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ObsidianColors.SurfaceElevated,
                    contentColor = ObsidianColors.Rose,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Clear Transcript History", fontWeight = FontWeight.SemiBold)
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

/* ==================== SHARED UI COMPONENTS ==================== */

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = ObsidianColors.Cyan)
        content()
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF061018),
                checkedTrackColor = ObsidianColors.Cyan,
            ),
        )
    }
}

@Composable
private fun PermRow(label: String, granted: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        BadgeChip(
            if (granted) "Granted" else "Enable",
            if (granted) ObsidianColors.Emerald else ObsidianColors.Amber,
        )
    }
}

@Composable
private fun StatPill(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextMuted)
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = accent)
    }
}

@Composable
private fun BadgeChip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun SetupChip(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(ObsidianColors.SurfaceHighest)
            .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.45f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = ObsidianColors.Cyan, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextPrimary)
    }
}

@Composable
private fun DownloadBanner(progress: ModelDownloadProgress, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0D2230))
            .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(progress.statusText, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.Cyan)
            if (progress.progress == 0f) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                    Icon(Icons.Rounded.Close, null, tint = ObsidianColors.TextSecondary, modifier = Modifier.size(14.dp))
                }
            }
        }
        if (progress.progress > 0f) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress.progress },
                color = ObsidianColors.Cyan,
                trackColor = ObsidianColors.SurfaceHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape),
            )
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clip.setPrimaryClip(ClipData.newPlainText("TinyFlow", text))
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}
