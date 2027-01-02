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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tinyflow.app.asr.ModelDownloadProgress
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrLanguageRow
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.cursor.CursorBridge
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.SnippetEntity
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import com.tinyflow.app.data.VocabularyEntity
import com.tinyflow.app.overlay.FloatingBarService
import com.tinyflow.app.ui.theme.ObsidianColors
import com.tinyflow.app.ui.theme.TinyFlowTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    LANGUAGES("Languages", Icons.Rounded.Language),
    WORDS("Words", Icons.Rounded.Book),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private val STYLE_OPTIONS = listOf(
    "style-clean" to "Clean",
    "style-email" to "Email",
    "style-bullet" to "Bullets",
    "style-raw" to "Exact",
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
    var hasAccessibility by remember { mutableStateOf(CursorBridge.isServiceEnabled()) }
    var showAccessibilityGuide by remember { mutableStateOf(false) }

    val prefsState by prefs.prefsFlow.collectAsState(initial = TinyFlowPrefsState())
    val dictations by db.dictationDao().observeAll().collectAsState(initial = emptyList())
    val snippets by db.libraryDao().observeSnippets().collectAsState(initial = emptyList())
    val vocabulary by db.libraryDao().observeVocabulary().collectAsState(initial = emptyList())
    val barRunning by FloatingBarService.isRunning.collectAsState()
    val downloadProgress by modelManager.downloadProgress.collectAsState()
    val catalogRefresh by modelManager.refreshVersion.collectAsState()
    val isRecording by asrEngine.isRecording.collectAsState()
    val liveAmp by asrEngine.liveAmplitude.collectAsState()
    val livePartial by asrEngine.livePartial.collectAsState()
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
                hasAccessibility = CursorBridge.isServiceEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permLauncher = rememberLauncherForActivityResult(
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
        permLauncher.launch(perms)
    }

    fun openOverlaySettings() {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        )
    }

    fun openAppInfoSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
    }

    fun openAccessibilitySettings() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun toggleFloatingButton(enable: Boolean) {
        if (enable) {
            if (!hasMicPermission) {
                requestMicAndNotif()
                return
            }
            if (!hasOverlayPermission) {
                openOverlaySettings()
                return
            }
            ContextCompat.startForegroundService(context, Intent(context, FloatingBarService::class.java))
        } else {
            context.stopService(Intent(context, FloatingBarService::class.java))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0E1422), ObsidianColors.Background, Color(0xFF090C12))
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Friendly Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Color(0xFF38BDF8), ObsidianColors.Indigo))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Mic, null, tint = Color(0xFF061018), modifier = Modifier.size(21.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "TinyFlow",
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold),
                        )
                        Text(
                            text = if (downloadedCount > 0) "Offline voice typing ready" else "Download a language to start",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianColors.TextSecondary,
                        )
                    }
                }

                // Voice Button status toggle
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (barRunning) Color(0xFF0E293A) else ObsidianColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (barRunning) Color(0xFF38BDF8).copy(alpha = 0.65f) else ObsidianColors.Border,
                            CircleShape,
                        )
                        .clickable { toggleFloatingButton(!barRunning) }
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (barRunning) ObsidianColors.Emerald else ObsidianColors.TextMuted)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = if (barRunning) "Voice Button On" else "Enable Button",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (barRunning) Color(0xFF38BDF8) else ObsidianColors.TextSecondary,
                    )
                }
            }

            AnimatedVisibility(visible = downloadProgress != null) {
                downloadProgress?.let { dp ->
                    DownloadBanner(
                        progress = dp,
                        onRetry = { scope.launch { modelManager.downloadLanguagePack(dp.langCode) } },
                        onDismiss = { modelManager.clearDownloadError() },
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(modifier = Modifier.widthIn(max = 680.dp).fillMaxSize()) {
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
                        activeLang = activeLang,
                        prefsState = prefsState,
                        onRequestMic = { requestMicAndNotif() },
                        onOpenOverlay = { openOverlaySettings() },
                        onOpenAccessibility = { showAccessibilityGuide = true },
                        onGoToLanguages = { selectedTab = AppTab.LANGUAGES },
                        onToggleRecord = {
                            if (!hasMicPermission) {
                                requestMicAndNotif()
                                return@HomeScreen
                            }
                            if (downloadedCount == 0 || !modelManager.hasRequiredHelpers()) {
                                selectedTab = AppTab.LANGUAGES
                                Toast.makeText(context, "Please download a language first", Toast.LENGTH_SHORT).show()
                                return@HomeScreen
                            }
                            scope.launch {
                                if (isRecording) {
                                    val result = asrEngine.stopAndTranscribe(
                                        preferredLanguage = prefsState.activeLanguageCode,
                                        styleId = prefsState.activeStyleId,
                                        autoPunctuation = prefsState.autoPunctuation,
                                        smartFormatting = prefsState.smartFormatting,
                                        usePara = prefsState.tinyParEnabled,
                                        fullContextPass = prefsState.fullContextPass,
                                        threads = prefsState.tinyAsrThreads,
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
                                                styleName = STYLE_OPTIONS.firstOrNull { it.first == prefsState.activeStyleId }?.second ?: "Clean",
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
                        onCopy = { copyToClipboard(context, it) },
                        onDelete = { entry -> scope.launch { db.dictationDao().delete(entry) } },
                    )

                    AppTab.LANGUAGES -> LanguagesScreen(
                        rows = languageRows,
                        downloadedMb = downloadedMb,
                        activeLanguageCode = prefsState.activeLanguageCode,
                        onRefreshCatalog = {
                            scope.launch {
                                val ok = modelManager.refreshCatalog(force = true)
                                Toast.makeText(context, if (ok) "Languages updated" else "Using saved list", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onSelectLanguage = { code -> scope.launch { prefs.setActiveLanguage(code) } },
                        onDownload = { code ->
                            scope.launch {
                                if (modelManager.downloadLanguagePack(code)) {
                                    prefs.setActiveLanguage(code)
                                    Toast.makeText(context, "${code.uppercase()} ready offline", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onDeletePack = { modelManager.deletePack(it) },
                    )

                    AppTab.WORDS -> WordsScreen(
                        dictionary = vocabulary,
                        snippets = snippets,
                        onAddTerm = { term, misspelling ->
                            scope.launch {
                                db.libraryDao().upsertTerm(
                                    VocabularyEntity(term = term.trim(), phoneticHint = misspelling.trim())
                                )
                            }
                        },
                        onDeleteTerm = { term -> scope.launch { db.libraryDao().deleteTerm(term) } },
                        onAddSnippet = { trigger, expansion ->
                            scope.launch {
                                db.libraryDao().upsertSnippet(
                                    SnippetEntity(triggerPhrase = trigger.trim(), expansion = expansion.trim())
                                )
                            }
                        },
                        onDeleteSnippet = { snip -> scope.launch { db.libraryDao().deleteSnippet(snip) } },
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
                        onSetLiveAnimated = { scope.launch { prefs.setLiveAnimatedInsert(it) } },
                        onSetBarOpacity = { scope.launch { prefs.setBarOpacity(it) } },
                        onSetOnlyOnCursor = { scope.launch { prefs.setOnlyShowOnCursor(it) } },
                        onSetHaptics = { scope.launch { prefs.setHapticsEnabled(it) } },
                        onClearHistory = {
                            scope.launch {
                                db.dictationDao().clearAll()
                                Toast.makeText(context, "History cleared", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onRequestMic = { requestMicAndNotif() },
                        onOpenOverlay = { openOverlaySettings() },
                        onOpenAccessibility = { showAccessibilityGuide = true },
                    )
                    }
                }
            }

            // Android-friendly Material 3 Bottom Navigation Bar (48dp+ thumb targets, clear labels)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(ObsidianColors.SurfaceElevated.copy(alpha = 0.97f))
                        .border(1.dp, ObsidianColors.Border, RoundedCornerShape(26.dp))
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppTab.entries.forEach { tab ->
                        val active = tab == selectedTab
                        val bgColor by animateColorAsState(
                            if (active) Color(0xFF38BDF8).copy(alpha = 0.16f) else Color.Transparent,
                            label = "navBg",
                        )
                        val tint by animateColorAsState(
                            if (active) Color(0xFF38BDF8) else ObsidianColors.TextMuted,
                            label = "navTint",
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .background(bgColor)
                                .clickable { selectedTab = tab }
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(tab.icon, tab.label, tint = tint, modifier = Modifier.size(21.dp))
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = tab.label,
                                color = tint,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAccessibilityGuide) {
        AlertDialog(
            onDismissRequest = { showAccessibilityGuide = false },
            containerColor = ObsidianColors.SurfaceElevated,
            title = { Text("Enable Smart Cursor Paste") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "On Android 13+, sideloaded apps lock Accessibility until you allow restricted settings:",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("1. Tap Open App Info below → tap ⋮ (top right) → Allow restricted settings.", style = MaterialTheme.typography.bodyMedium)
                    Text("2. Tap Open Accessibility → TinyFlow Smart Cursor → turn ON.", style = MaterialTheme.typography.bodyMedium)
                    Text("3. Return to TinyFlow — the mic will now appear only when typing and paste right at your cursor.", style = MaterialTheme.typography.bodySmall, color = ObsidianColors.Cyan)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showAccessibilityGuide = false
                    openAccessibilitySettings()
                }) {
                    Text("Open Accessibility", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { openAppInfoSettings() }) {
                    Text("Open App Info", color = ObsidianColors.Emerald, fontWeight = FontWeight.SemiBold)
                }
            },
        )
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
    activeLang: String,
    prefsState: TinyFlowPrefsState,
    onRequestMic: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onGoToLanguages: () -> Unit,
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
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val needsAccessibility = CursorBridge.supportsAccessibility && !hasAccessibility
        if (!hasMicPermission || !hasOverlayPermission || needsAccessibility || !hasSpeechPack) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(ObsidianColors.Surface)
                        .border(1.dp, ObsidianColors.BorderGlow, RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Finish Quick Setup", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!hasSpeechPack) SetupChip("Get Language", Icons.Rounded.Download, onGoToLanguages)
                        if (!hasMicPermission) SetupChip("Microphone", Icons.Rounded.Mic, onRequestMic)
                        if (!hasOverlayPermission) SetupChip("Floating Button", Icons.Rounded.Layers, onOpenOverlay)
                        if (needsAccessibility) SetupChip("Smart Cursor", Icons.Rounded.AccessibilityNew, onOpenAccessibility)
                    }
                }
            }
        }

        // User-friendly Hero Card with @molecule-lab-rushil/voice-input Pill
        item {
            VoiceHeroCard(
                isRecording = isRecording,
                amplitude = liveAmp,
                livePartial = livePartial,
                langLabel = if (prefsState.activeLanguageCode == "auto") "Auto · ${activeLang.uppercase()}"
                else Locale.forLanguageTag(prefsState.activeLanguageCode).getDisplayLanguage(Locale.getDefault())
                    .replaceFirstChar { it.uppercaseChar() },
                styleLabel = STYLE_OPTIONS.firstOrNull { it.first == prefsState.activeStyleId }?.second ?: "Clean",
                onToggleRecord = onToggleRecord,
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatPill("Words Typed", totalWords.toString(), Color(0xFF38BDF8), Modifier.weight(1f))
                StatPill("Notes", dictations.size.toString(), ObsidianColors.Indigo, Modifier.weight(1f))
            }
        }

        item {
            VoiceCommandsGuideCard()
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Recent Notes", style = MaterialTheme.typography.titleMedium)
                Text("${filtered.size} saved", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search your notes…", color = ObsidianColors.TextMuted) },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = ObsidianColors.TextMuted, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF38BDF8),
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
                        .clip(RoundedCornerShape(22.dp))
                        .background(ObsidianColors.Surface)
                        .border(1.dp, ObsidianColors.Border, RoundedCornerShape(22.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = ObsidianColors.Indigo, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("Your voice notes appear here", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("Tap the mic button above or type in any app with Voice Button On.", style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            items(filtered, key = { it.id }) { entry ->
                TranscriptCard(entry = entry, onCopy = { onCopy(it) }, onDelete = { onDelete(entry) })
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun VoiceHeroCard(
    isRecording: Boolean,
    amplitude: Float,
    livePartial: String,
    langLabel: String,
    styleLabel: String,
    onToggleRecord: () -> Unit,
) {
    var elapsedSec by remember { mutableIntStateOf(0) }
    LaunchedEffect(isRecording) {
        if (isRecording) {
            elapsedSec = 0
            while (isActive) {
                delay(1000L)
                elapsedSec++
            }
        } else {
            elapsedSec = 0
        }
    }

    val inf = rememberInfiniteTransition(label = "voiceInput")
    val spinRaw by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2000, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )
    // Exact [0, 180, 360] per-half-turn easeInOut matching @molecule-lab-rushil/voice-input
    val spin = if (spinRaw < 0.5f) {
        val t = spinRaw * 2f
        180f * (if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f)
    } else {
        val t = (spinRaw - 0.5f) * 2f
        180f + 180f * (if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f)
    }
    val wavePhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart),
        label = "wave",
    )
    val barH1 = remember { FloatArray(12) { 3f + kotlin.random.Random.nextFloat() * 10f } }
    val barH2 = remember { FloatArray(12) { 3f + kotlin.random.Random.nextFloat() * 5f } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.BorderGlow, RoundedCornerShape(24.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BadgeChip(langLabel, Color(0xFF38BDF8))
                BadgeChip(styleLabel, ObsidianColors.Indigo)
            }
            Text(
                text = if (isRecording) "Tap pill to finish" else "Ready to speak",
                style = MaterialTheme.typography.bodySmall,
                color = if (isRecording) Color(0xFF38BDF8) else ObsidianColors.TextSecondary,
            )
        }

        Spacer(Modifier.height(18.dp))

        // Exact @molecule-lab-rushil/voice-input Pill UI
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(ObsidianColors.SurfaceElevated)
                .border(
                    1.2.dp,
                    if (isRecording) Color(0xFF38BDF8) else ObsidianColors.BorderGlow,
                    CircleShape,
                )
                .clickable(onClick = onToggleRecord)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier.size(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isRecording) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .rotate(spin)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFF38BDF8))
                    )
                } else {
                    Icon(Icons.Rounded.Mic, "Speak", tint = ObsidianColors.TextPrimary, modifier = Modifier.size(22.dp))
                }
            }

            AnimatedVisibility(visible = isRecording) {
                Row(
                    modifier = Modifier.padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 12 independent [2, 3+r1*10, 3+r2*5, 2] keyframe bars (delay = i*0.05s, dur = 1s)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val boost = 0.55f + 0.85f * amplitude.coerceIn(0f, 1f)
                        for (i in 0 until 12) {
                            val cyc = ((wavePhase - i * 0.05f) % 1f + 1f) % 1f
                            val h1 = barH1[i] * boost
                            val h2 = barH2[i] * boost
                            val hVal = when {
                                cyc < 1f / 3f -> {
                                    val t = cyc * 3f
                                    val e = if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f
                                    2f + (h1 - 2f) * e
                                }
                                cyc < 2f / 3f -> {
                                    val t = (cyc - 1f / 3f) * 3f
                                    val e = if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f
                                    h1 + (h2 - h1) * e
                                }
                                else -> {
                                    val t = (cyc - 2f / 3f) * 3f
                                    val e = if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f
                                    h2 + (2f - h2) * e
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .height(hVal.coerceIn(2f, 18f).dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF38BDF8))
                            )
                        }
                    }

                    // MM:SS timer
                    Text(
                        text = String.format("%02d:%02d", elapsedSec / 60, elapsedSec % 60),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = ObsidianColors.TextSecondary,
                    )
                }
            }
        }

        if (livePartial.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            Text(
                text = livePartial,
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (isRecording) "Say \"full stop\", \"in bracket note\", or \"name at gmail dot com\""
                else "Tap the pill to try spoken punctuation, brackets & emails",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianColors.TextMuted,
            )
        }
    }
}

@Composable
private fun VoiceCommandsGuideCard() {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(20.dp))
            .clickable { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Spoken Symbols & Email Guide", style = MaterialTheme.typography.titleMedium, fontSize = 14.5.sp, color = Color(0xFF38BDF8))
                Text(
                    if (expanded) "Say these naturally while dictating" else "Tap to see commands for . ! ? ( ) [ ] { } & emails",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Icon(
                if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = ObsidianColors.TextSecondary,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GuideRow("Punctuation", "\"full stop\" → .  ·  \"comma\" → ,  ·  \"question mark\" → ?  ·  \"exclamation mark\" → !  ·  \"colon / semicolon\" → : ;")
                GuideRow("Brackets & Quotes", "\"in bracket urgent\" → (urgent)  ·  \"open … close square bracket\" → […]  ·  \"curly bracket\" → {…}  ·  \"in quotes hi\" → \"hi\"")
                GuideRow("Email & URLs", "\"john dot doe at gmail dot com\" → john.doe@gmail.com  ·  \"www dot github dot com slash you\" → www.github.com/you")
                GuideRow("Numbers & Layout", "\"50 percent\" → 50%  ·  \"500 rupees\" → ₹500  ·  \"hashtag news\" → #news  ·  \"new line\" / \"new paragraph\"")
            }
        }
    }
}

@Composable
private fun GuideRow(title: String, examples: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianColors.SurfaceElevated)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextPrimary)
        Spacer(Modifier.height(2.dp))
        Text(examples, fontSize = 11.5.sp, lineHeight = 16.sp, color = ObsidianColors.TextSecondary)
    }
}

@Composable
private fun TranscriptCard(
    entry: DictationEntity,
    onCopy: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var showRaw by remember { mutableStateOf(false) }
    val hasDiff = entry.rawText.isNotBlank() && entry.rawText.trim() != entry.refinedText.trim()
    val dateText = remember(entry.createdAtMillis) {
        SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(Date(entry.createdAtMillis))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                BadgeChip(entry.styleName, ObsidianColors.Indigo)
                Text(dateText, style = MaterialTheme.typography.bodySmall)
                if (hasDiff) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(ObsidianColors.SurfaceHighest)
                            .clickable { showRaw = !showRaw }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(if (showRaw) "Refined" else "Raw", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF38BDF8))
                    }
                }
            }
            Row {
                IconButton(onClick = { onCopy(entry.refinedText) }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.ContentCopy, "Copy", tint = ObsidianColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, "Delete", tint = ObsidianColors.TextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (showRaw) entry.rawText else entry.refinedText,
            style = MaterialTheme.typography.bodyMedium,
            color = if (showRaw) ObsidianColors.TextSecondary else ObsidianColors.TextPrimary,
        )
    }
}

/* ==================== LANGUAGES SCREEN ==================== */

@Composable
private fun LanguagesScreen(
    rows: List<TinyAsrLanguageRow>,
    downloadedMb: Long,
    activeLanguageCode: String,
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
                it.code.contains(search, ignoreCase = true)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Languages", style = MaterialTheme.typography.headlineSmall)
                    Text("${rows.size} available · $downloadedMb MB stored offline", style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = onRefreshCatalog) {
                    Icon(Icons.Rounded.Refresh, "Refresh", tint = Color(0xFF38BDF8))
                }
            }
        }

        item {
            val isAuto = activeLanguageCode.equals("auto", ignoreCase = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (isAuto) Color(0xFF0E293A) else ObsidianColors.Surface)
                    .border(1.dp, if (isAuto) Color(0xFF38BDF8) else ObsidianColors.Border, RoundedCornerShape(18.dp))
                    .clickable { onSelectLanguage("auto") }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Detect", style = MaterialTheme.typography.titleMedium, color = if (isAuto) Color(0xFF38BDF8) else ObsidianColors.TextPrimary)
                    Text("Automatically switches between your downloaded languages", style = MaterialTheme.typography.bodySmall)
                }
                if (isAuto) Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF38BDF8))
            }
        }

        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search languages…", color = ObsidianColors.TextMuted) },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = ObsidianColors.TextMuted, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF38BDF8),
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
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (selected) Color(0xFF0E293A) else ObsidianColors.Surface)
                    .border(1.dp, if (selected) Color(0xFF38BDF8) else ObsidianColors.Border, RoundedCornerShape(18.dp))
                    .clickable { if (row.isDownloaded) onSelectLanguage(row.code) else onDownload(row.code) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(row.displayName, style = MaterialTheme.typography.titleMedium)
                        row.variantLabel?.let {
                            Spacer(Modifier.width(8.dp))
                            BadgeChip(it, ObsidianColors.Indigo)
                        }
                    }
                    Text(
                        if (row.isDownloaded) "Ready offline" else "~32 MB download",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (row.isDownloaded) ObsidianColors.Emerald else ObsidianColors.TextMuted,
                    )
                }
                if (row.isDownloaded) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BadgeChip(if (selected) "Selected" else "Saved", if (selected) Color(0xFF38BDF8) else ObsidianColors.Emerald)
                        IconButton(onClick = { onDeletePack(row.packFileName) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, "Remove", tint = ObsidianColors.TextMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                } else {
                    IconButton(onClick = { onDownload(row.code) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Download, "Download", tint = Color(0xFF38BDF8), modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

/* ==================== WORDS & SHORTCUTS SCREEN ==================== */

@Composable
private fun WordsScreen(
    dictionary: List<VocabularyEntity>,
    snippets: List<SnippetEntity>,
    onAddTerm: (String, String) -> Unit,
    onDeleteTerm: (VocabularyEntity) -> Unit,
    onAddSnippet: (String, String) -> Unit,
    onDeleteSnippet: (SnippetEntity) -> Unit,
) {
    var mode by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Words & Shortcuts", style = MaterialTheme.typography.headlineSmall)
            Button(
                onClick = { showAddDialog = true },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8), contentColor = Color(0xFF061018)),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (mode == 0) "Add Word" else "Add Shortcut", fontWeight = FontWeight.SemiBold)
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
            listOf("Custom Words (${dictionary.size})", "Shortcuts (${snippets.size})").forEachIndexed { i, title ->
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
                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (active) Color(0xFF38BDF8) else ObsidianColors.TextSecondary)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (mode == 0) {
                if (dictionary.isEmpty()) {
                    item {
                        Text("Add names or special terms so TinyFlow always spells them right.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                    }
                }
                items(dictionary, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(ObsidianColors.Surface)
                            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(18.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.term, style = MaterialTheme.typography.titleMedium)
                            if (item.phoneticHint.isNotBlank()) {
                                Text("Fixes \"${item.phoneticHint}\" → \"${item.term}\"", style = MaterialTheme.typography.bodySmall, color = Color(0xFF38BDF8))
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
                        Text("Say a short trigger like \"my email\" to paste a longer message.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                    }
                }
                items(snippets, key = { it.id }) { snip ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(ObsidianColors.Surface)
                            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(18.dp))
                            .padding(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BadgeChip("\"${snip.triggerPhrase}\"", ObsidianColors.Indigo)
                            IconButton(onClick = { onDeleteSnippet(snip) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, "Delete", tint = ObsidianColors.TextMuted, modifier = Modifier.size(16.dp))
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
            title = { Text(if (mode == 0) "Add Custom Word" else "Add Voice Shortcut") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = fieldA,
                        onValueChange = { fieldA = it },
                        label = { Text(if (mode == 0) "Correct word or name" else "Spoken phrase") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = fieldB,
                        onValueChange = { fieldB = it },
                        label = { Text(if (mode == 0) "Common misspelling (optional)" else "Text to insert") },
                        maxLines = if (mode == 0) 1 else 4,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (fieldA.isNotBlank() && (mode == 0 || fieldB.isNotBlank())) {
                        if (mode == 0) onAddTerm(fieldA, fieldB) else onAddSnippet(fieldA, fieldB)
                        showAddDialog = false
                    }
                }) { Text("Save", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Cancel", color = ObsidianColors.TextSecondary) }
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
    onSetLiveAnimated: (Boolean) -> Unit,
    onSetBarOpacity: (Int) -> Unit,
    onSetOnlyOnCursor: (Boolean) -> Unit,
    onSetHaptics: (Boolean) -> Unit,
    onClearHistory: () -> Unit,
    onRequestMic: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Settings", style = MaterialTheme.typography.headlineSmall) }

        item {
            SettingsCard("Writing Style") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    STYLE_OPTIONS.forEach { (id, label) ->
                        val active = prefsState.activeStyleId == id
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) Color(0xFF38BDF8) else ObsidianColors.SurfaceHighest)
                                .clickable { onSetStyle(id) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (active) Color(0xFF061018) else ObsidianColors.TextPrimary)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                ToggleRow("Auto-punctuation", "Adds capitals & ending punctuation automatically", prefsState.autoPunctuation, onSetAutoPunctuation)
                ToggleRow("Spoken symbols, brackets & emails", "Turns 'full stop', 'in bracket', and emails into real symbols", prefsState.smartFormatting, onSetSmartFormatting)
                ToggleRow("Auto-split paragraphs", "Breaks long notes into readable paragraphs", prefsState.tinyParEnabled, onSetTinyPar)
                ToggleRow("Live text as you speak", "Streams words straight to your cursor with grain animation while talking", prefsState.liveAnimatedInsert, onSetLiveAnimated)
                ToggleRow("Vibration feedback", "Gentle tap when starting and stopping", prefsState.hapticsEnabled, onSetHaptics)
            }
        }

        item {
            SettingsCard("Floating Voice Button") {
                Text(
                    if (CursorBridge.supportsAccessibility)
                        "Drag anywhere along the left or right edge. Moves up automatically when your keyboard opens."
                    else "Drag anywhere along the left or right edge.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (CursorBridge.supportsAccessibility) {
                    ToggleRow("Only show when cursor is active", "Hides the button when you aren't typing in a text box", prefsState.onlyShowOnCursor, onSetOnlyOnCursor)
                }
                Text("Button opacity: ${prefsState.barOpacity}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = prefsState.barOpacity.toFloat(),
                    onValueChange = { onSetBarOpacity(it.toInt()) },
                    valueRange = 45f..100f,
                    colors = SliderDefaults.colors(thumbColor = Color(0xFF38BDF8), activeTrackColor = Color(0xFF38BDF8)),
                )
            }
        }

        item {
            SettingsCard("Permissions") {
                PermRow("Microphone", hasMic, if (hasMic) "Allowed" else "Allow", onRequestMic)
                PermRow("Floating Button Overlay", hasOverlay, if (hasOverlay) "Allowed" else "Allow", onOpenOverlay)
                if (CursorBridge.supportsAccessibility) {
                    PermRow(
                        "Smart Cursor Paste",
                        hasAccessibility,
                        if (hasAccessibility) "Active" else "Enable",
                        onOpenAccessibility,
                    )
                }
            }
        }

        item {
            Button(
                onClick = onClearHistory,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ObsidianColors.SurfaceElevated, contentColor = ObsidianColors.Rose),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Clear Saved Notes", fontWeight = FontWeight.SemiBold)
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
            .clip(RoundedCornerShape(22.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(22.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color(0xFF38BDF8))
        content()
    }
}

@Composable
private fun ToggleRow(label: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextMuted)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF061018), checkedTrackColor = Color(0xFF38BDF8)),
        )
    }
}

@Composable
private fun PermRow(label: String, ok: Boolean, actionLabel: String, onClick: () -> Unit) {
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
        BadgeChip(actionLabel, if (ok) ObsidianColors.Emerald else ObsidianColors.Amber)
    }
}

@Composable
private fun StatPill(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(ObsidianColors.Surface)
            .border(1.dp, ObsidianColors.Border, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextMuted)
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = accent)
    }
}

@Composable
private fun BadgeChip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun SetupChip(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(ObsidianColors.SurfaceHighest)
            .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.45f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextPrimary)
    }
}

@Composable
private fun DownloadBanner(
    progress: ModelDownloadProgress,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (progress.isError) Color(0xFF2B141B) else Color(0xFF0E2535))
            .border(
                1.dp,
                if (progress.isError) ObsidianColors.Rose.copy(alpha = 0.55f) else Color(0xFF38BDF8).copy(alpha = 0.4f),
                RoundedCornerShape(14.dp),
            )
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                progress.statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (progress.isError) ObsidianColors.Rose else Color(0xFF38BDF8),
                modifier = Modifier.weight(1f),
            )
            if (progress.isError) {
                TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Retry", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                    Icon(Icons.Rounded.Close, null, tint = ObsidianColors.TextSecondary, modifier = Modifier.size(14.dp))
                }
            }
        }
        if (!progress.isError && progress.progress > 0f) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress.progress },
                color = Color(0xFF38BDF8),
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
