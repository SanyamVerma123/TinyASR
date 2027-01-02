const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("tinyflow", {
  getConfig: () => ipcRenderer.invoke("get-config"),
  setConfig: (patch) => ipcRenderer.invoke("set-config", patch),
  getHistory: () => ipcRenderer.invoke("get-history"),
  clearHistory: () => ipcRenderer.invoke("clear-history"),
  getModelStatus: () => ipcRenderer.invoke("get-model-status"),
  downloadPack: (packKey) => ipcRenderer.invoke("download-pack", packKey),
  readWasm: (name) => ipcRenderer.invoke("read-wasm", name),
  readModel: (fileName) => ipcRenderer.invoke("read-model", fileName),
  setPillState: (state) => ipcRenderer.send("pill-state", state),
  pillDragEnd: (x, y) => ipcRenderer.send("pill-drag-end", { x, y }),
  deliverText: (payload) => ipcRenderer.invoke("deliver-text", payload),
  liveChunk: (text) => ipcRenderer.send("live-chunk", { text }),
  openHub: () => ipcRenderer.send("open-hub"),
  log: (msg) => ipcRenderer.send("debug-log", String(msg)),

  onHotkeyToggle: (cb) => ipcRenderer.on("hotkey-toggle", () => cb()),
  onCursorState: (cb) => ipcRenderer.on("cursor-state", (_, s) => cb(s)),
  onConfigChanged: (cb) => ipcRenderer.on("config-changed", (_, c) => cb(c)),
  onModelsUpdated: (cb) => ipcRenderer.on("models-updated", () => cb()),
  onDownloadProgress: (cb) => ipcRenderer.on("download-progress", (_, d) => cb(d)),
  onDownloadDone: (cb) => ipcRenderer.on("download-done", (_, d) => cb(d)),
  onDownloadError: (cb) => ipcRenderer.on("download-error", (_, d) => cb(d)),
  onHistoryUpdated: (cb) => ipcRenderer.on("history-updated", (_, h) => cb(h)),
  onFlyOrbs: (cb) => ipcRenderer.on("fly-orbs", (_, d) => cb(d)),
});
