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
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.tinyflow.app.asr.TinyAsrCatalog
import com.tinyflow.app.asr.TinyAsrEngine
import com.tinyflow.app.asr.TinyAsrModelManager
import com.tinyflow.app.data.DictationEntity
import com.tinyflow.app.data.DockEdge
import com.tinyflow.app.data.SnippetEntity
import com.tinyflow.app.data.TinyFlowDatabase
import com.tinyflow.app.data.TinyFlowPreferences
import com.tinyflow.app.data.TinyFlowPrefsState
import com.tinyflow.app.data.VocabularyEntity
import com.tinyflow.app.overlay.BubblePhase
import com.tinyflow.app.overlay.FloatingBubblePill
import com.tinyflow.app.overlay.FloatingBubbleService
import com.tinyflow.app.ui.theme.FrostedGlassCard
import com.tinyflow.app.ui.theme.PastelMeshBackdrop
import com.tinyflow.app.ui.theme.TinyFlowTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class TinyFlowTab(val label: String) {
    FLOATING_BAR("Floating Bar"),
    MODELS("Models"),
    HISTORY("History"),
    LIBRARY("Library"),
}

private data class StyleOption(val id: String, val name: String, val description: String)

private val BUILT_IN_STYLES = listOf(
    StyleOption("style-clean-notes", "Clean Notes", "Remove fillers, fix punctuation, and format points cleanly."),
    StyleOption("style-bullet-items", "Bullet Action Items", "Organize spoken tasks into crisp single-line bullets."),
    StyleOption("style-email-draft", "Email Draft", "Structure dictation with greeting, body, and sign-off."),
    StyleOption("style-raw-transcript", "Raw Transcript", "Keep verbatim words with snippets & vocabulary only."),
)

class MainActivity : ComponentActivity() {

    private var pendingOverlayStart = false

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission()
        if (micGranted && pendingOverlayStart) {
            pendingOverlayStart = false
            ensureOverlayPermissionAndStart()
        } else {
            pendingOverlayStart = false
            if (!micGranted) {
                Toast.makeText(this, "Microphone permission is required to dictate", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsAndStartOverlay() {
        val missing = mutableListOf<String>()
        if (!hasMicPermission()) {
            missing += Manifest.permission.RECORD_AUDIO
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        if (missing.isNotEmpty()) {
            pendingOverlayStart = true
            permissionsLauncher.launch(missing.toTypedArray())
        } else {
            ensureOverlayPermissionAndStart()
        }
    }

    private fun ensureOverlayPermissionAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow 'Display over other apps' for the floating ball", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            startActivity(intent)
            return
        }
        val serviceIntent = Intent(this, FloatingBubbleService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun stopOverlayService() {
        val stopIntent = Intent(this, FloatingBubbleService::class.java).apply {
            action = FloatingBubbleService.ACTION_STOP
        }
        startService(stopIntent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = TinyFlowPreferences(this)
        val db = TinyFlowDatabase.getInstance(this)
        val modelManager = TinyAsrModelManager(this)

        setContent {
            TinyFlowTheme {
                val prefState by prefs.prefsFlow.collectAsState(initial = TinyFlowPrefsState())
                val history by db.dictationDao().observeAll().collectAsState(initial = emptyList())
                val snippets by db.libraryDao().observeSnippets().collectAsState(initial = emptyList())
                val vocabulary by db.libraryDao().observeVocabulary().collectAsState(initial = emptyList())
                val isOverlayRunning by FloatingBubbleService.isServiceRunning.collectAsState()
                var activeTab by remember { mutableStateOf(TinyFlowTab.FLOATING_BAR) }
                val scope = rememberCoroutineScope()

                PastelMeshBackdrop {
                    Scaffold(
                        containerColor = Color.Transparent,
                        bottomBar = {
                            NavigationBar(containerColor = Color.White.copy(alpha = 0.84f)) {
                                TinyFlowTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = activeTab == tab,
                                        onClick = { activeTab = tab },
                                        label = { Text(tab.label, fontSize = 11.sp) },
                                        icon = {
                                            when (tab) {
                                                TinyFlowTab.FLOATING_BAR -> Icon(
                                                    painter = painterResource(id = R.drawable.ic_lotus),
                                                    contentDescription = tab.label,
                                                    modifier = Modifier.size(22.dp),
                                                )
                                                TinyFlowTab.MODELS -> Icon(Icons.Outlined.Memory, tab.label)
                                                TinyFlowTab.HISTORY -> Icon(Icons.Outlined.History, tab.label)
                                                TinyFlowTab.LIBRARY -> Icon(Icons.Outlined.Book, tab.label)
                                            }
                                        },
                                    )
                                }
                            }
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(horizontal = 20.dp, vertical = 16.dp)
                        ) {
                            when (activeTab) {
                                TinyFlowTab.FLOATING_BAR -> FloatingBarScreenContent(
                                    prefs = prefState,
                                    isOverlayRunning = isOverlayRunning,
                                    latestEntry = history.firstOrNull(),
                                    onTransparencyChanged = { value ->
                                        scope.launch { prefs.setBubbleTransparency(value) }
                                    },
                                    onDockEdgeChanged = { edge ->
                                        scope.launch { prefs.setDockEdge(edge) }
                                    },
                                    onCursorOnlyChanged = { enabled ->
                                        scope.launch { prefs.setOnlyShowOnTextCursor(enabled) }
                                    },
                                    onStyleChanged = { styleId ->
                                        scope.launch { prefs.setActiveStyle(styleId) }
                                    },
                                    onOpenAccessibilitySettings = {
                                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    },
                                    onToggleOverlay = {
                                        if (isOverlayRunning) {
                                            stopOverlayService()
                                        } else {
                                            requestPermissionsAndStartOverlay()
                                        }
                                    },
                                    onOpenHistory = { activeTab = TinyFlowTab.HISTORY },
                                )

                                TinyFlowTab.MODELS -> ModelsScreenContent(
                                    prefs = prefState,
                                    manager = modelManager,
                                    onSelectPack = { packId ->
                                        scope.launch { prefs.setSpeechModel(packId) }
                                    },
                                    onSelectRefiner = { refinerId ->
                                        scope.launch { prefs.setRefinementModel(refinerId) }
                                    },
                                )

                                TinyFlowTab.HISTORY -> HistoryScreenContent(
                                    entries = history,
                                    onDelete = { entry ->
                                        scope.launch { db.dictationDao().delete(entry) }
                                    },
                                    onUpdateText = { entry, nextText ->
                                        scope.launch {
                                            db.dictationDao().insert(entry.copy(refinedText = nextText))
                                        }
                                    },
                                    onClearAll = {
                                        scope.launch { db.dictationDao().clearAll() }
                                    },
                                )

                                TinyFlowTab.LIBRARY -> LibraryScreenContent(
                                    snippets = snippets,
                                    vocabulary = vocabulary,
                                    onUpsertSnippet = { snippet ->
                                        scope.launch { db.libraryDao().upsertSnippet(snippet) }
                                    },
                                    onDeleteSnippet = { snippet ->
                                        scope.launch { db.libraryDao().deleteSnippet(snippet) }
                                    },
                                    onUpsertTerm = { term ->
                                        scope.launch { db.libraryDao().upsertTerm(term) }
                                    },
                                    onDeleteTerm = { term ->
                                        scope.launch { db.libraryDao().deleteTerm(term) }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cb.setPrimaryClip(ClipData.newPlainText("TinyFlow Dictation", text))
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

@Composable
private fun FloatingBarScreenContent(
    prefs: TinyFlowPrefsState,
    isOverlayRunning: Boolean,
    latestEntry: DictationEntity?,
    onTransparencyChanged: (Int) -> Unit,
    onDockEdgeChanged: (DockEdge) -> Unit,
    onCursorOnlyChanged: (Boolean) -> Unit,
    onStyleChanged: (String) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var previewPhase by remember { mutableStateOf(BubblePhase.COLLAPSED) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("TinyFlow", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F172A))
                Text(
                    if (TinyAsrEngine.isNativeLoaded) "Offline TinyASR INT4 + Local Refiner" else "Native libtinyasr.a pending",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B),
                )
            }
            OutlinedButton(onClick = onOpenAccessibilitySettings) {
                Text("Cursor Access", fontSize = 12.sp)
            }
        }

        FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Dock Edge", fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (prefs.dockEdge == DockEdge.LEFT) {
                            Button(onClick = { onDockEdgeChanged(DockEdge.LEFT) }) { Text("Left") }
                            OutlinedButton(onClick = { onDockEdgeChanged(DockEdge.RIGHT) }) { Text("Right") }
                        } else {
                            OutlinedButton(onClick = { onDockEdgeChanged(DockEdge.LEFT) }) { Text("Left") }
                            Button(onClick = { onDockEdgeChanged(DockEdge.RIGHT) }) { Text("Right") }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    contentAlignment = if (prefs.dockEdge == DockEdge.LEFT) Alignment.CenterStart else Alignment.CenterEnd,
                ) {
                    FloatingBubblePill(
                        phase = previewPhase,
                        transparencyPercent = prefs.bubbleTransparency,
                        dockEdge = prefs.dockEdge,
                        onTap = {
                            when (previewPhase) {
                                BubblePhase.COLLAPSED -> previewPhase = BubblePhase.LISTENING
                                BubblePhase.LISTENING -> {
                                    previewPhase = BubblePhase.PROCESSING
                                    scope.launch {
                                        delay(900L)
                                        previewPhase = BubblePhase.COLLAPSED
                                    }
                                }
                                BubblePhase.PROCESSING -> Unit
                            }
                        },
                        onDrag = { _, _ -> },
                        onDragEnd = {},
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Bubble Transparency", fontWeight = FontWeight.Medium)
                        Text("${prefs.bubbleTransparency}%", fontWeight = FontWeight.SemiBold, color = Color(0xFF0369A1))
                    }
                    Slider(
                        value = prefs.bubbleTransparency.toFloat(),
                        onValueChange = { onTransparencyChanged(it.roundToInt()) },
                        valueRange = 0f..75f,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Show Only When Typing", fontWeight = FontWeight.Medium)
                        Text(
                            "Shows floating ball only when keyboard cursor is active",
                            fontSize = 12.sp,
                            color = Color(0xFF64748B),
                        )
                    }
                    Switch(
                        checked = prefs.onlyShowOnTextCursor,
                        onCheckedChange = onCursorOnlyChanged,
                    )
                }

                Button(
                    onClick = onToggleOverlay,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isOverlayRunning) "Stop Floating Bar Overlay" else "Enable Floating Bar Overlay")
                }
            }
        }

        FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Active Dictation Style", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                BUILT_IN_STYLES.forEach { style ->
                    val selected = prefs.activeStyleId == style.id
                    if (selected) {
                        Button(
                            onClick = { onStyleChanged(style.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(style.name, fontWeight = FontWeight.SemiBold)
                                Text(style.description, fontSize = 11.sp, color = Color.White.copy(alpha = 0.9f))
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onStyleChanged(style.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(style.name, fontWeight = FontWeight.Medium)
                                Text(style.description, fontSize = 11.sp, color = Color(0xFF64748B))
                            }
                        }
                    }
                }
            }
        }

        FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Latest Capture", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    TextButton(onClick = onOpenHistory) { Text("View all") }
                }
                if (latestEntry == null) {
                    Text("No dictations yet. Enable the floating ball and tap it to dictate.", fontSize = 13.sp, color = Color(0xFF64748B))
                } else {
                    Text(latestEntry.refinedText, fontSize = 14.sp, color = Color(0xFF0F172A))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${latestEntry.durationSec}s · ${latestEntry.styleName}", fontSize = 12.sp, color = Color(0xFF64748B))
                        TextButton(onClick = { copyToClipboard(context, latestEntry.refinedText) }) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Copy")
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ModelsScreenContent(
    prefs: TinyFlowPrefsState,
    manager: TinyAsrModelManager,
    onSelectPack: (String) -> Unit,
    onSelectRefiner: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val progressMap = remember { mutableStateMapOf<String, Float>() }
    var installedIds by remember { mutableStateOf(manager.listInstalledPackIds()) }
    var statusError by remember { mutableStateOf<String?>(null) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Always-On Language Auto-Detect", fontWeight = FontWeight.SemiBold)
                    Text(
                        "tinylid Spoken Language Auto-Detect and Auto-Download Detected Languages are always active so switching languages (including Hindi–English mix) downloads the matching HuggingFace pack automatically.",
                        fontSize = 12.sp,
                        color = Color(0xFF475569),
                    )
                }
            }
        }

        item {
            FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Offline Local Refiner", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val smart = prefs.activeRefinementModelId != "local-verbatim-tinyasr"
                        if (smart) {
                            Button(onClick = { onSelectRefiner("local-rules-formatter") }, modifier = Modifier.weight(1f)) {
                                Text("Smart Formatter", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = { onSelectRefiner("local-verbatim-tinyasr") }, modifier = Modifier.weight(1f)) {
                                Text("Raw Output", fontSize = 12.sp)
                            }
                        } else {
                            OutlinedButton(onClick = { onSelectRefiner("local-rules-formatter") }, modifier = Modifier.weight(1f)) {
                                Text("Smart Formatter", fontSize = 12.sp)
                            }
                            Button(onClick = { onSelectRefiner("local-verbatim-tinyasr") }, modifier = Modifier.weight(1f)) {
                                Text("Raw Output", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        statusError?.let { msg ->
            item {
                FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(msg, modifier = Modifier.padding(14.dp), fontSize = 12.sp, color = Color(0xFFB45309))
                }
            }
        }

        items(TinyAsrCatalog.packs, key = { it.id }) { pack ->
            val installed = pack.id in installedIds
            val activeProgress = progressMap[pack.id]
            val isDownloading = activeProgress != null
            FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pack.title, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${pack.archiveName} · ${pack.sizeMiB} MiB · INT4 · ${pack.languages}",
                        fontSize = 12.sp,
                        color = Color(0xFF64748B),
                    )
                    if (isDownloading) {
                        LinearProgressIndicator(
                            progress = { activeProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isDownloading,
                            onClick = {
                                statusError = null
                                if (installed) {
                                    onSelectPack(pack.id)
                                } else {
                                    scope.launch {
                                        progressMap[pack.id] = 0.05f
                                        val res = manager.installPackWithCoreModules(pack.id) { p ->
                                            progressMap[pack.id] = p
                                        }
                                        progressMap.remove(pack.id)
                                        if (res.isSuccess) {
                                            installedIds = manager.listInstalledPackIds()
                                            onSelectPack(pack.id)
                                        } else {
                                            statusError = res.exceptionOrNull()?.message ?: "Download failed"
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(
                                when {
                                    isDownloading -> "Downloading…"
                                    prefs.activeSpeechModelId == pack.id && installed -> "Active Pack"
                                    installed -> "Use Pack"
                                    else -> "Download INT4"
                                }
                            )
                        }
                        if (installed && !isDownloading) {
                            OutlinedButton(
                                onClick = {
                                    manager.deletePack(pack.id)
                                    installedIds = manager.listInstalledPackIds()
                                },
                            ) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryScreenContent(
    entries: List<DictationEntity>,
    onDelete: (DictationEntity) -> Unit,
    onUpdateText: (DictationEntity, String) -> Unit,
    onClearAll: () -> Unit,
) {
    val context = LocalContext.current
    var editingEntry by remember { mutableStateOf<DictationEntity?>(null) }
    var editedText by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("History (${entries.size})", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (entries.isNotEmpty()) {
                TextButton(onClick = onClearAll) { Text("Clear all") }
            }
        }
        if (entries.isEmpty()) {
            FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Your captured dictations will appear here.",
                    modifier = Modifier.padding(20.dp),
                    color = Color(0xFF64748B),
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(entries, key = { it.id }) { entry ->
                    FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(entry.refinedText, fontSize = 15.sp, color = Color(0xFF0F172A))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("${entry.durationSec}s · ${entry.modelName}", fontSize = 11.sp, color = Color(0xFF64748B), modifier = Modifier.weight(1f))
                                Row {
                                    IconButton(onClick = { copyToClipboard(context, entry.refinedText) }) {
                                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy")
                                    }
                                    IconButton(onClick = {
                                        editedText = entry.refinedText
                                        editingEntry = entry
                                    }) {
                                        Icon(Icons.Outlined.Edit, contentDescription = "Edit")
                                    }
                                    IconButton(onClick = { onDelete(entry) }) {
                                        Icon(Icons.Outlined.Delete, contentDescription = "Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingEntry?.let { target ->
        AlertDialog(
            onDismissRequest = { editingEntry = null },
            title = { Text("Edit Dictation") },
            text = {
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    label = { Text("Refined Text") },
                    minLines = 3,
                )
            },
            confirmButton = {
                Button(onClick = {
                    val trimmed = editedText.trim()
                    if (trimmed.isNotEmpty()) {
                        onUpdateText(target, trimmed)
                    }
                    editingEntry = null
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingEntry = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun LibraryScreenContent(
    snippets: List<SnippetEntity>,
    vocabulary: List<VocabularyEntity>,
    onUpsertSnippet: (SnippetEntity) -> Unit,
    onDeleteSnippet: (SnippetEntity) -> Unit,
    onUpsertTerm: (VocabularyEntity) -> Unit,
    onDeleteTerm: (VocabularyEntity) -> Unit,
) {
    var showVocabulary by remember { mutableStateOf(false) }
    var editingSnippet by remember { mutableStateOf<SnippetEntity?>(null) }
    var editingTerm by remember { mutableStateOf<VocabularyEntity?>(null) }
    var triggerInput by remember { mutableStateOf("") }
    var expansionInput by remember { mutableStateOf("") }
    var termInput by remember { mutableStateOf("") }
    var hintInput by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!showVocabulary) {
                Button(onClick = { showVocabulary = false }, modifier = Modifier.weight(1f)) {
                    Text("Snippets (${snippets.size})")
                }
                OutlinedButton(onClick = { showVocabulary = true }, modifier = Modifier.weight(1f)) {
                    Text("Vocabulary (${vocabulary.size})")
                }
            } else {
                OutlinedButton(onClick = { showVocabulary = false }, modifier = Modifier.weight(1f)) {
                    Text("Snippets (${snippets.size})")
                }
                Button(onClick = { showVocabulary = true }, modifier = Modifier.weight(1f)) {
                    Text("Vocabulary (${vocabulary.size})")
                }
            }
        }

        if (!showVocabulary) {
            Button(onClick = {
                triggerInput = ""
                expansionInput = ""
                editingSnippet = SnippetEntity(triggerPhrase = "", expansion = "")
            }) {
                Text("Add Snippet")
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(snippets, key = { it.id }) { snippet ->
                    FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(snippet.triggerPhrase, fontWeight = FontWeight.SemiBold)
                                Text(snippet.expansion, fontSize = 13.sp, color = Color(0xFF475569))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = snippet.enabled,
                                    onCheckedChange = { onUpsertSnippet(snippet.copy(enabled = it)) },
                                )
                                IconButton(onClick = {
                                    triggerInput = snippet.triggerPhrase
                                    expansionInput = snippet.expansion
                                    editingSnippet = snippet
                                }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Edit snippet")
                                }
                                IconButton(onClick = { onDeleteSnippet(snippet) }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Delete snippet")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Button(onClick = {
                termInput = ""
                hintInput = ""
                editingTerm = VocabularyEntity(term = "", phoneticHint = "")
            }) {
                Text("Add Vocabulary Term")
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(vocabulary, key = { it.id }) { term ->
                    FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(term.term, fontWeight = FontWeight.SemiBold)
                                if (term.phoneticHint.isNotBlank()) {
                                    Text("Matches: ${term.phoneticHint}", fontSize = 12.sp, color = Color(0xFF475569))
                                }
                            }
                            Row {
                                IconButton(onClick = {
                                    termInput = term.term
                                    hintInput = term.phoneticHint
                                    editingTerm = term
                                }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Edit term")
                                }
                                IconButton(onClick = { onDeleteTerm(term) }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Delete term")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingSnippet?.let { target ->
        AlertDialog(
            onDismissRequest = { editingSnippet = null },
            title = { Text(if (target.id == 0L) "Add Snippet" else "Edit Snippet") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = triggerInput,
                        onValueChange = { triggerInput = it },
                        label = { Text("Spoken Trigger") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = expansionInput,
                        onValueChange = { expansionInput = it },
                        label = { Text("Expands To") },
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val t = triggerInput.trim()
                    val e = expansionInput.trim()
                    if (t.isNotEmpty() && e.isNotEmpty()) {
                        onUpsertSnippet(target.copy(triggerPhrase = t, expansion = e))
                        editingSnippet = null
                    }
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingSnippet = null }) { Text("Cancel") }
            },
        )
    }

    editingTerm?.let { target ->
        AlertDialog(
            onDismissRequest = { editingTerm = null },
            title = { Text(if (target.id == 0L) "Add Vocabulary Term" else "Edit Vocabulary Term") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = termInput,
                        onValueChange = { termInput = it },
                        label = { Text("Preferred Spelling") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = hintInput,
                        onValueChange = { hintInput = it },
                        label = { Text("Spoken Variants (optional)") },
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val t = termInput.trim()
                    if (t.isNotEmpty()) {
                        onUpsertTerm(target.copy(term = t, phoneticHint = hintInput.trim()))
                        editingTerm = null
                    }
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingTerm = null }) { Text("Cancel") }
            },
        )
    }
}
