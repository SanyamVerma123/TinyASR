const { app, BrowserWindow, ipcMain, screen, Tray, Menu, nativeImage, dialog, shell } = require("electron");
const path = require("path");
const fs = require("fs");
const https = require("https");
const http = require("http");
const zlib = require("zlib");
const { spawn } = require("child_process");

const MODELS_DIR = path.join(app.getPath("userData"), "models");
const CONFIG_PATH = path.join(app.getPath("userData"), "config.json");
const HISTORY_PATH = path.join(app.getPath("userData"), "history.json");
const LIBRARY_PATH = path.join(app.getPath("userData"), "library.json");
const HOOK_EXE = path.join(__dirname, "native", "TinyFlowHook2.exe");
const WASM_DIR = path.join(__dirname, "wasm");

// Enforce a single running instance so launching the shortcut never spawns duplicate floating icons or hooks
const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
  app.quit();
  process.exit(0);
}
app.on("second-instance", () => {
  if (app.isReady()) {
    createHubWindow();
    updatePillVisibility();
  }
});

fs.mkdirSync(MODELS_DIR, { recursive: true });

const MODEL_URLS = {
  "silero_vad.onnx": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz",
  "tinypar.tpar": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinypar.tpar.gz",
  "en-ru-uk.tzf": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-ru-uk.tzf.gz",
  "hi-mr-ur.tzf": "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/hi-mr-ur.tzf.gz",
};

const DEFAULT_CONFIG = {
  lang: "en",
  style: "clean",
  autoGrammar: true,
  dockSide: "right",
  yFraction: 0.55,
  onlyShowOnCursor: true,
  liveAnimatedInsert: false,
};

function readJson(p, fallback) {
  try {
    if (fs.existsSync(p)) return { ...fallback, ...JSON.parse(fs.readFileSync(p, "utf8")) };
  } catch {}
  return fallback;
}
function writeJson(p, data) {
  try {
    fs.writeFileSync(p, JSON.stringify(data, null, 2), "utf8");
  } catch {}
}

let config = readJson(CONFIG_PATH, DEFAULT_CONFIG);
let history = [];
try {
  if (fs.existsSync(HISTORY_PATH)) history = JSON.parse(fs.readFileSync(HISTORY_PATH, "utf8"));
} catch {}

let library = { words: [], snippets: [] };
try {
  if (fs.existsSync(LIBRARY_PATH)) {
    const parsed = JSON.parse(fs.readFileSync(LIBRARY_PATH, "utf8"));
    library = {
      words: Array.isArray(parsed.words) ? parsed.words : [],
      snippets: Array.isArray(parsed.snippets) ? parsed.snippets : [],
    };
  }
} catch {}
let isQuitting = false;

let pillWin = null;
let orbsWin = null;
let hubWin = null;
let tray = null;
let hookProc = null;

let cursorState = { active: false, caretX: -1, caretY: -1 };
let pillState = "idle"; // idle | listening | refining | done
let downloading = false;

const PILL_IDLE_W = 56;
const PILL_LISTEN_W = 196;
const PILL_REFINE_W = 204;
const PILL_H = 58;

function sendHook(obj) {
  if (hookProc && hookProc.stdin && !hookProc.stdin.destroyed) {
    hookProc.stdin.write(JSON.stringify(obj) + "\n");
  }
}

function getPillTargetBounds(state) {
  const disp = screen.getPrimaryDisplay();
  const { width: sw, height: sh } = disp.workArea;
  const w = state === "listening" ? PILL_LISTEN_W : state === "refining" ? PILL_REFINE_W : PILL_IDLE_W;
  const h = PILL_H;
  const pad = 16;
  const x = config.dockSide === "right" ? sw - w - pad : pad;
  const y = Math.round(Math.max(40, Math.min(sh - h - 40, sh * config.yFraction)));
  return { x, y, width: w, height: h };
}

function updatePillVisibility() {
  if (!pillWin || pillWin.isDestroyed()) return;
  const show = pillState !== "idle" || !config.onlyShowOnCursor || cursorState.active;
  if (show) {
    if (!pillWin.isVisible()) pillWin.showInactive();
  } else {
    if (pillWin.isVisible()) pillWin.hide();
  }
}

function resizePill(state) {
  pillState = state;
  hubWin?.webContents.send("pill-state-changed", state);
  if (!pillWin || pillWin.isDestroyed()) return;
  const b = getPillTargetBounds(state);
  pillWin.setBounds(b, false);
  updatePillVisibility();
}

function createAppIcon(size = 32) {
  const buf = Buffer.alloc(size * size * 4);
  const cx = size / 2 - 0.5;
  const cy = size / 2 - 0.5;
  const rOuter = size * 0.46;
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const dist = Math.hypot(x - cx, y - cy);
      const i = (y * size + x) * 4;
      if (dist <= rOuter) {
        const t = (x + y) / (size * 2);
        // Gradient from #38BDF8 (BGR: 248,189,56) to #818CF8 (BGR: 248,140,129)
        buf[i] = 248;
        buf[i + 1] = Math.round(189 + (140 - 189) * t);
        buf[i + 2] = Math.round(56 + (129 - 56) * t);
        buf[i + 3] = 255;
        // Draw crisp dark mic capsule in center
        const nx = (x - cx) / (size * 0.16);
        const ny = (y - (cy - size * 0.05)) / (size * 0.24);
        const cap = Math.abs(nx) <= 0.72 && Math.abs(ny) <= 0.88 && (Math.abs(ny) < 0.4 || Math.hypot(nx / 0.72, (Math.abs(ny) - 0.4) / 0.48) <= 1);
        const stem = Math.abs(x - cx) <= Math.max(1, size * 0.045) && y >= cy + size * 0.14 && y <= cy + size * 0.30;
        const base = Math.abs(x - cx) <= size * 0.14 && Math.abs(y - (cy + size * 0.30)) <= Math.max(1, size * 0.038);
        if (cap || stem || base) {
          buf[i] = 24; buf[i + 1] = 16; buf[i + 2] = 6; buf[i + 3] = 255;
        }
      }
    }
  }
  return nativeImage.createFromBitmap(buf, { width: size, height: size });
}

function createTrayIcon() {
  return createAppIcon(16);
}

function createPillWindow() {
  const b = getPillTargetBounds("idle");
  pillWin = new BrowserWindow({
    ...b,
    frame: false,
    transparent: true,
    alwaysOnTop: true,
    skipTaskbar: true,
    resizable: false,
    focusable: false,
    hasShadow: false,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
      backgroundThrottling: false,
    },
  });
  pillWin.setAlwaysOnTop(true, "screen-saver");
  pillWin.loadFile(path.join(__dirname, "renderer", "pill.html"));
  pillWin.once("ready-to-show", () => updatePillVisibility());
}

function createOrbsWindow() {
  const disp = screen.getPrimaryDisplay();
  const { x, y, width, height } = disp.bounds;
  orbsWin = new BrowserWindow({
    x,
    y,
    width,
    height,
    frame: false,
    transparent: true,
    alwaysOnTop: true,
    skipTaskbar: true,
    resizable: false,
    focusable: false,
    hasShadow: false,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
      backgroundThrottling: false,
    },
  });
  orbsWin.setAlwaysOnTop(true, "screen-saver");
  orbsWin.setIgnoreMouseEvents(true, { forward: true });
  orbsWin.loadFile(path.join(__dirname, "renderer", "orbs.html"));
}

function createHubWindow() {
  if (hubWin && !hubWin.isDestroyed()) {
    if (hubWin.isMinimized()) hubWin.restore();
    hubWin.show();
    hubWin.focus();
    return;
  }
  hubWin = new BrowserWindow({
    width: 1020,
    height: 700,
    minWidth: 780,
    minHeight: 540,
    center: true,
    icon: createAppIcon(64),
    backgroundColor: "#090C12",
    title: "TinyFlow Desktop",
    titleBarStyle: "hidden",
    titleBarOverlay: {
      color: "#0C1018",
      symbolColor: "#CBD5E1",
      height: 40,
    },
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      contextIsolation: true,
      nodeIntegration: false,
    },
  });
  hubWin.loadFile(path.join(__dirname, "renderer", "hub.html"));
  hubWin.on("close", (e) => {
    if (!isQuitting) {
      e.preventDefault();
      hubWin.hide(); // Keep running in tray with Alt-key dictation ready
    }
  });
  hubWin.on("closed", () => { hubWin = null; });
}

function startHookHelper() {
  if (!fs.existsSync(HOOK_EXE)) {
    console.error("TinyFlowHook.exe missing:", HOOK_EXE);
    return;
  }
  hookProc = spawn(HOOK_EXE, [], { stdio: ["pipe", "pipe", "pipe"], windowsHide: true });
  hookProc.stderr.setEncoding("utf8");
  hookProc.stderr.on("data", (d) => console.error("Hook stderr:", d));
  let buffer = "";
  hookProc.stdout.setEncoding("utf8");
  hookProc.stdout.on("data", (chunk) => {
    buffer += chunk;
    let idx;
    while ((idx = buffer.indexOf("\n")) >= 0) {
      const line = buffer.slice(0, idx).trim();
      buffer = buffer.slice(idx + 1);
      if (!line) continue;
      try {
        const msg = JSON.parse(line);
        if (msg.event === "cursor") {
          cursorState = { active: !!msg.active, caretX: msg.caretX, caretY: msg.caretY };
          updatePillVisibility();
          pillWin?.webContents.send("cursor-state", cursorState);
        } else if (msg.event === "alt_tap") {
          // Activate ONLY when cursor is currently active (or stop if already listening!)
          if (pillState === "listening") {
            pillWin?.webContents.send("hotkey-toggle");
          } else if (msg.hasCursor || cursorState.active) {
            cursorState = { active: true, caretX: msg.caretX, caretY: msg.caretY };
            updatePillVisibility();
            pillWin?.webContents.send("hotkey-toggle");
          }
        }
      } catch {}
    }
  });
  hookProc.on("exit", () => { hookProc = null; });
}

function downloadGzWithRedirect(url, destFile, onProgress, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (redirects > 6) return reject(new Error("Too many redirects"));
    const mod = url.startsWith("https") ? https : http;
    const req = mod.get(url, { headers: { "User-Agent": "TinyFlow-Desktop/2.6", "Accept-Encoding": "identity" } }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        const nextUrl = res.headers.location.startsWith("http") ? res.headers.location : new URL(res.headers.location, url).toString();
        res.resume();
        return resolve(downloadGzWithRedirect(nextUrl, destFile, onProgress, redirects + 1));
      }
      if (res.statusCode !== 200) {
        res.resume();
        return reject(new Error("HTTP " + res.statusCode));
      }
      const total = parseInt(res.headers["content-length"] || "0", 10);
      const partPath = destFile + ".gz.part";
      const out = fs.createWriteStream(partPath);
      let done = 0;
      res.on("data", (chunk) => {
        done += chunk.length;
        if (total > 0) onProgress(done / total, done, total);
      });
      res.pipe(out);
      out.on("finish", () => {
        out.close(() => {
          // Gunzip atomically
          const tmpOut = destFile + ".tmp";
          const inp = fs.createReadStream(partPath);
          const gz = zlib.createGunzip();
          const w = fs.createWriteStream(tmpOut);
          inp.pipe(gz).pipe(w);
          w.on("finish", () => {
            try { fs.unlinkSync(partPath); } catch {}
            try { if (fs.existsSync(destFile)) fs.unlinkSync(destFile); } catch {}
            fs.renameSync(tmpOut, destFile);
            resolve(true);
          });
          gz.on("error", (e) => {
            try { fs.unlinkSync(partPath); fs.unlinkSync(tmpOut); } catch {}
            reject(e);
          });
        });
      });
      res.on("error", reject);
    });
    req.on("error", reject);
  });
}

async function ensureModelPack(packKey) {
  if (downloading) return false;
  downloading = true;
  try {
    const needed = ["silero_vad.onnx", "tinypar.tpar", packKey];
    for (const file of needed) {
      const dest = path.join(MODELS_DIR, file);
      if (fs.existsSync(dest) && fs.statSync(dest).size > 1024) continue;
      const emit = (p, done, total) => {
        const payload = { file, progress: p, done, total };
        hubWin?.webContents.send("download-progress", payload);
        pillWin?.webContents.send("download-progress", payload);
      };
      emit(0.01, 0, 1);
      await downloadGzWithRedirect(MODEL_URLS[file], dest, emit);
    }
    hubWin?.webContents.send("download-done", { packKey });
    pillWin?.webContents.send("models-updated");
    return true;
  } catch (err) {
    hubWin?.webContents.send("download-error", { message: err.message || "Download failed" });
    return false;
  } finally {
    downloading = false;
  }
}

function getPackStatus() {
  const out = {};
  for (const f of Object.keys(MODEL_URLS)) {
    const p = path.join(MODELS_DIR, f);
    out[f] = fs.existsSync(p) && fs.statSync(p).size > 1024;
  }
  return out;
}

// IPC handlers
ipcMain.handle("get-config", () => config);
ipcMain.handle("set-config", (_, patch) => {
  config = { ...config, ...patch };
  writeJson(CONFIG_PATH, config);
  resizePill(pillState);
  hubWin?.webContents.send("config-changed", config);
  pillWin?.webContents.send("config-changed", config);
  return config;
});

ipcMain.handle("get-history", () => history);
ipcMain.handle("clear-history", () => {
  history = [];
  writeJson(HISTORY_PATH, history);
  return [];
});

ipcMain.handle("delete-note", (_, id) => {
  history = history.filter((h) => h.id !== id);
  writeJson(HISTORY_PATH, history);
  return history;
});

ipcMain.handle("export-history", async (_, fmt = "md") => {
  const { canceled, filePath } = await dialog.showSaveDialog(hubWin || undefined, {
    title: "Export TinyFlow Notes",
    defaultPath: `TinyFlow-Notes.${fmt === "txt" ? "txt" : "md"}`,
    filters: fmt === "txt"
      ? [{ name: "Text File", extensions: ["txt"] }]
      : [{ name: "Markdown", extensions: ["md"] }],
  });
  if (canceled || !filePath) return { ok: false };
  const body = history.map((h) => {
    const dt = new Date(h.at).toLocaleString();
    return fmt === "txt"
      ? `[${dt}] (${h.lang.toUpperCase()} · ${h.style})\n${h.text}\n`
      : `### ${dt} · \`${h.lang.toUpperCase()}\` · ${h.style}\n\n${h.text}\n`;
  }).join(fmt === "txt" ? "\n---\n\n" : "\n---\n\n");
  fs.writeFileSync(filePath, body, "utf8");
  return { ok: true, filePath };
});

ipcMain.handle("get-library", () => library);
ipcMain.handle("save-library", (_, next) => {
  library = {
    words: Array.isArray(next?.words) ? next.words : [],
    snippets: Array.isArray(next?.snippets) ? next.snippets : [],
  };
  writeJson(LIBRARY_PATH, library);
  pillWin?.webContents.send("library-updated", library);
  return library;
});

ipcMain.handle("get-autostart", () => {
  try { return !!app.getLoginItemSettings().openAtLogin; } catch { return false; }
});
ipcMain.handle("set-autostart", (_, enabled) => {
  try {
    app.setLoginItemSettings({
      openAtLogin: !!enabled,
      path: "wscript.exe",
      args: [path.join(__dirname, "LaunchTinyFlow.vbs")],
    });
    return true;
  } catch { return false; }
});

ipcMain.handle("delete-model", (_, fileName) => {
  const allowed = Object.keys(MODEL_URLS);
  if (!allowed.includes(fileName)) return false;
  const p = path.join(MODELS_DIR, fileName);
  try { if (fs.existsSync(p)) fs.unlinkSync(p); } catch {}
  pillWin?.webContents.send("models-updated");
  return true;
});

ipcMain.handle("open-models-folder", () => shell.openPath(MODELS_DIR));
ipcMain.on("trigger-dictation", () => pillWin?.webContents.send("hotkey-toggle"));

ipcMain.handle("get-model-status", () => getPackStatus());
ipcMain.handle("download-pack", (_, packKey) => ensureModelPack(packKey));

ipcMain.handle("read-wasm", (_, name) => {
  const p = path.join(WASM_DIR, name);
  return fs.existsSync(p) ? fs.readFileSync(p) : null;
});

ipcMain.handle("read-model", (_, fileName) => {
  const p = path.join(MODELS_DIR, fileName);
  return fs.existsSync(p) ? fs.readFileSync(p) : null;
});

ipcMain.on("pill-state", (_, state) => resizePill(state));

ipcMain.on("pill-drag-end", (_, { x, y }) => {
  const disp = screen.getPrimaryDisplay();
  const { width: sw, height: sh } = disp.workArea;
  const side = x + PILL_IDLE_W / 2 >= sw / 2 ? "right" : "left";
  const yFrac = Math.max(0.08, Math.min(0.88, y / sh));
  config.dockSide = side;
  config.yFraction = yFrac;
  writeJson(CONFIG_PATH, config);
  resizePill(pillState);
});

ipcMain.on("open-hub", () => createHubWindow());

let orbsHideTimer = null;
ipcMain.on("live-chunk", (_, { text }) => {
  const clean = (text || "").trim();
  if (!clean) return;
  const durationMs = 460;
  if (pillWin && orbsWin && !orbsWin.isDestroyed()) {
    const pb = pillWin.getBounds();
    const startX = pb.x + pb.width / 2;
    const startY = pb.y + pb.height / 2;
    const disp = screen.getPrimaryDisplay();
    const endX = cursorState.caretX > 0 ? cursorState.caretX : disp.bounds.width * 0.25;
    const endY = cursorState.caretY > 0 ? cursorState.caretY : disp.bounds.height * 0.62;
    orbsWin.setBounds(disp.bounds);
    if (!orbsWin.isVisible()) orbsWin.showInactive();
    orbsWin.webContents.send("fly-orbs", { startX, startY, endX, endY, text: clean, durationMs, compact: true });
    clearTimeout(orbsHideTimer);
    orbsHideTimer = setTimeout(() => {
      if (orbsWin && !orbsWin.isDestroyed()) orbsWin.hide();
    }, durationMs + 520);
  }
  setTimeout(() => {
    sendHook({ cmd: "type", text: clean + " " });
  }, 190);
});

ipcMain.handle("deliver-text", async (_, { text, rawText, lang, style }) => {
  const clean = (text || "").trim();
  const wordCount = clean ? clean.split(/\s+/).filter(Boolean).length : 0;
  // Adaptive duration scaled to text length so grain flight feels fluid for short & long dictation
  const durationMs = Math.max(720, Math.min(1550, 680 + wordCount * 38));
  dlog("deliver-text len=" + clean.length + " words=" + wordCount + " dur=" + durationMs + "ms caret=" + cursorState.caretX + "," + cursorState.caretY);
  if (!clean) return { ok: false };

  // Trigger full-screen Dictation Dune scramble-grain flight pill -> exact caret!
  if (pillWin && orbsWin && !orbsWin.isDestroyed()) {
    const pb = pillWin.getBounds();
    const startX = pb.x + pb.width / 2;
    const startY = pb.y + pb.height / 2;
    const disp = screen.getPrimaryDisplay();
    const endX = cursorState.caretX > 0 ? cursorState.caretX : disp.bounds.width / 2;
    const endY = cursorState.caretY > 0 ? cursorState.caretY : disp.bounds.height * 0.62;
    orbsWin.setBounds(disp.bounds);
    orbsWin.showInactive();
    setTimeout(() => {
      if (orbsWin && !orbsWin.isDestroyed()) {
        orbsWin.webContents.send("fly-orbs", { startX, startY, endX, endY, text: clean, durationMs });
      }
    }, 18);
    clearTimeout(orbsHideTimer);
    orbsHideTimer = setTimeout(() => {
      if (orbsWin && !orbsWin.isDestroyed()) orbsWin.hide();
    }, durationMs + 520);
  }

  // Type directly into active cursor as grains land & sharpen (zero clipboard!)
  const typeDelay = Math.round(Math.min(720, durationMs * 0.62));
  setTimeout(() => {
    sendHook({ cmd: "type", text: clean });
  }, typeDelay);

  // Save to history
  history.unshift({
    id: Date.now(),
    at: new Date().toISOString(),
    text: clean,
    rawText: rawText || clean,
    lang: lang || config.lang,
    style: style || config.style,
  });
  history = history.slice(0, 100);
  writeJson(HISTORY_PATH, history);
  hubWin?.webContents.send("history-updated", history);

  return { ok: true, durationMs };
});

const LOG_PATH = path.join(app.getPath("userData"), "debug.log");
function dlog(...args) {
  try { fs.appendFileSync(LOG_PATH, `[${new Date().toISOString()}] ${args.join(" ")}\n`); } catch {}
}

ipcMain.on("debug-log", (_, msg) => dlog(msg));

app.whenReady().then(() => {
  createPillWindow();
  createOrbsWindow();
  startHookHelper();

  tray = new Tray(createTrayIcon());
  tray.setToolTip("TinyFlow Desktop — Click to open or press Alt on any text box");
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: "Open TinyFlow Desktop", click: () => createHubWindow() },
    { label: "Start / Stop Dictation (Alt)", click: () => pillWin?.webContents.send("hotkey-toggle") },
    {
      label: "Only show button on cursor",
      type: "checkbox",
      checked: config.onlyShowOnCursor,
      click: (item) => {
        config.onlyShowOnCursor = item.checked;
        writeJson(CONFIG_PATH, config);
        updatePillVisibility();
        hubWin?.webContents.send("config-changed", config);
      },
    },
    { type: "separator" },
    { label: "Quit TinyFlow", click: () => { isQuitting = true; app.quit(); } },
  ]));
  tray.on("click", () => createHubWindow());
  tray.on("double-click", () => createHubWindow());

  // Always open the full TinyFlow Desktop app window on launch!
  createHubWindow();
  const status = getPackStatus();
  if (!status["en-ru-uk.tzf"] || !status["silero_vad.onnx"]) {
    ensureModelPack("en-ru-uk.tzf");
  }
});

app.on("before-quit", () => {
  isQuitting = true;
  try {
    sendHook({ cmd: "quit" });
    hookProc?.kill();
  } catch {}
});

app.on("window-all-closed", (e) => {
  e.preventDefault(); // Stay alive in tray!
});
