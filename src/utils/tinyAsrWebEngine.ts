import {
  assembleTinyAsrTranscript,
  encodePcm16kWav,
  extractSpeechSamples,
  getLanguageDisplayName,
  normalizeQuietPcm16k,
  resolveAutoDetectedPackDecision,
  resolveTinyAsrModelUrl,
  type TinyAsrWord,
} from './dictationEngine';
import {
  SPEECH_MODELS,
  TINYASR_CORE_MODULES,
} from './storage';
import {
  applyLightweightDenoise,
  estimateChunkSnr,
  measureTrailingSilenceSec,
  prepareChunkForTinyAsr,
  segmentAudioForPool,
  shouldRetryBlankSpeechChunk,
  shouldRunStickyLid,
} from './audioPipeline';

const MODEL_CACHE_NAME = 'tinyflow-tinyasr-models-v1';
const CACHE_ORIGIN = 'https://tinyflow.local/cache/';

const THREADS_WORKER_SNIPPET = `
let MEM, H = 0, ctl, runTask;
const mem = () => new Uint8Array(MEM.buffer);
function str(p) { if (!p) return null; const m = mem(); let e = p; while (m[e]) e++; return new TextDecoder().decode(m.slice(p, e)); }
const SPIN = 2000;
function parallel_for(n, task, ctx) {
  ctl[1] = n; ctl[4] = task; ctl[5] = ctx; Atomics.store(ctl, 2, 0); Atomics.store(ctl, 3, 0);
  Atomics.add(ctl, 0, 1); Atomics.notify(ctl, 0);
  for (;;) { const i = Atomics.add(ctl, 2, 1); if (i >= n) break; runTask(task, ctx, i); }
  for (let k = 0, done; (done = Atomics.load(ctl, 3)) < H; k++) if (k > SPIN) Atomics.wait(ctl, 3, done, 1);
}
async function instantiate(m, name) {
  const now = () => performance.now() / 1000;
  if (m.mt && m.threads > 1 && self.crossOriginIsolated && typeof SharedArrayBuffer === "function") {
    const helpers = [];
    let src, timeout;
    try {
      MEM = new WebAssembly.Memory({ initial: 1024, maximum: 16384, shared: true });
      ctl = new Int32Array(new SharedArrayBuffer(64));
      const mod = new WebAssembly.Module(m.mt);
      const ex = new WebAssembly.Instance(mod, { env: { memory: MEM, now, parallel_for } }).exports;
      runTask = ex[name + "_web_task"];
      if (!runTask) throw new Error("not a threaded build");
      const STACK = 1 << 20, alloc = ex[name + "_alloc"];
      src = URL.createObjectURL(new Blob([m.helper], { type: "text/javascript" }));
      await new Promise((resolve, reject) => {
        let up = 0;
        timeout = setTimeout(() => reject(new Error("helper startup timed out")), 10000);
        for (let k = 1; k < m.threads; k++) {
          const w = new Worker(src);
          helpers.push(w);
          w.onerror = w.onmessageerror = e => { e.preventDefault(); reject(e); };
          w.onmessage = () => { if (++up === m.threads - 1) resolve(); };
          w.postMessage({ mod, name, memory: MEM, ctl, top: alloc(STACK) + STACK, tls: alloc(ex.__tls_size.value), spin: SPIN });
        }
      });
      H = helpers.length;
      for (const w of helpers) w.onerror = w.onmessageerror = w.onmessage = null;
      return ex;
    } catch (err) {
      helpers.forEach(w => w.terminate());
      runTask = null;
      console.warn(name + ": using single-threaded WASM", err);
    } finally {
      clearTimeout(timeout);
      if (src) URL.revokeObjectURL(src);
    }
  }
  const ex = new WebAssembly.Instance(new WebAssembly.Module(m.wasm), { env: { now } }).exports;
  MEM = ex.memory;
  return ex;
}
`;

const HELPER_WORKER_SNIPPET = `
onmessage = ev => {
  const w = ev.data;
  const e = new WebAssembly.Instance(w.mod, {
    env: { memory: w.memory, now: () => performance.now() / 1000, parallel_for: () => { throw new Error("nested parallel step"); } }
  }).exports;
  e.__stack_pointer.value = w.top;
  e.__wasm_init_tls(w.tls);
  postMessage("up");
  const ctl = w.ctl, runTask = e[w.name + "_web_task"];
  let seen = 0;
  for (;;) {
    for (let k = 0; Atomics.load(ctl, 0) === seen; k++) if (k > w.spin) Atomics.wait(ctl, 0, seen);
    seen = Atomics.load(ctl, 0);
    const n = ctl[1], task = ctl[4], ctx = ctl[5];
    for (;;) { const i = Atomics.add(ctl, 2, 1); if (i >= n) break; runTask(task, ctx, i); }
    Atomics.add(ctl, 3, 1);
    Atomics.notify(ctl, 3);
  }
};
`;

const ASR_WORKER_SNIPPET = `
let x = null;
const models = {};
const BEAM_LIVE = 1;
const BEAM_FILE = 4;
let S = 0, M = 0;
function put(b) { const p = x.tinyasr_alloc(b.length); mem().set(b, p); return [p, b.length]; }
function cstr(s) { return put(new TextEncoder().encode(s + "\\0")); }
function free([p, n]) { x.tinyasr_dealloc(p, n); }
function withPcm(a, f) {
  const p = x.tinyasr_alloc(a.length * 4);
  new Float32Array(MEM.buffer, p, a.length).set(a);
  try { return f(p); } finally { x.tinyasr_dealloc(p, a.length * 4); }
}
let vad = null, para = null;

function load(file, buf) {
  if (models[file]) return;
  const a = put(new Uint8Array(buf)), v = put(vad), err = x.tinyasr_alloc(256);
  const m = x.tinyasr_load(a[0], a[1], v[0], v[1], err, 256);
  free(a); free(v);
  const e = str(err); x.tinyasr_dealloc(err, 256);
  if (!m) throw new Error(e || "could not load " + file);
  if (para) {
    const pb = put(para), pe = x.tinyasr_alloc(256);
    x.tinyasr_set_para(m, pb[0], pb[1], pe, 256);
    free(pb); x.tinyasr_dealloc(pe, 256);
  }
  if (H) x.tinyasr_set_parallel_for(m, x.tinyasr_web_parallel_for(), 0, H + 1);
  models[file] = m;
}
function create(make, lang) {
  const l = cstr(lang || ""), err = x.tinyasr_alloc(512);
  mem()[err] = 0;
  const p = make(l[0], err, 512), e = str(err);
  free(l); x.tinyasr_dealloc(err, 512);
  if (!p) throw new Error(e || "could not start recognition");
  return p;
}
const newSession = lang => create((l, err, n) => x.tinyasr_session_new(M, l, x.tinyasr_clock(), BEAM_LIVE, 0, err, n), lang);
function stop() {
  if (!S) return;
  postMessage({ type: "events", ev: JSON.parse(str(x.tinyasr_session_finish(S))) });
  x.tinyasr_session_free(S); S = 0;
}

onmessage = async ev => {
  const m = ev.data;
  try {
    if (m.type === "init") {
      vad = new Uint8Array(m.vad);
      para = m.para ? new Uint8Array(m.para) : null;
      x = await instantiate(m, "tinyasr");
      postMessage({ type: "ready", threads: H + 1 });
    } else if (m.type === "model") {
      const t = performance.now();
      load(m.file, m.buf);
      postMessage({ type: "loaded", file: m.file, ms: performance.now() - t });
    } else if (m.type === "start") {
      stop();
      M = models[m.file];
      S = newSession(m.lang);
      postMessage({ type: "started", file: m.file, lang: m.lang });
    } else if (m.type === "replay") {
      if (S) { x.tinyasr_session_free(S); S = 0; }
      M = models[m.file];
      S = newSession(m.lang);
      const evs = [];
      for (const c of m.chunks) evs.push(...JSON.parse(str(withPcm(c, p => x.tinyasr_session_push(S, p, c.length)))));
      postMessage({ type: "events", reset: true, ev: evs });
      if (m.finish) { stop(); postMessage({ type: "stopped" }); }
    } else if (m.type === "audio") {
      if (S) postMessage({ type: "events", ev: JSON.parse(str(withPcm(m.x, p => x.tinyasr_session_push(S, p, m.x.length)))) });
    } else if (m.type === "stop") {
      stop();
      postMessage({ type: "stopped" });
    } else if (m.type === "file") {
      stop();
      const t = performance.now();
      const totalSec = m.x.length / 16000;
      const f = create((l, err, n) => x.tinyasr_file_new(models[m.file], l, BEAM_FILE, err, n), m.lang);
      const drain = () => {
        for (let r; (r = x.tinyasr_file_next(f));) {
          postMessage({ type: "events", ev: [{ type: "commit", words: JSON.parse(str(r)) }] });
          postMessage({ type: "progress", done: totalSec > 0 ? Math.min(1, x.tinyasr_file_position(f) / totalSec) : 1, lang: str(x.tinyasr_file_lang(f)) });
        }
      };
      for (let off = 0; off < m.x.length; off += 80000) {
        const ch = m.x.subarray(off, Math.min(off + 80000, m.x.length));
        withPcm(ch, p => x.tinyasr_file_push(f, p, ch.length));
        drain();
      }
      x.tinyasr_file_finish(f);
      drain();
      const lang = str(x.tinyasr_file_lang(f));
      x.tinyasr_file_free(f);
      postMessage({ type: "filedone", rtf: totalSec > 0 ? (performance.now() - t) / 1000 / totalSec : 0, lang });
    }
  } catch (err) {
    postMessage({ type: "error", text: String(err && err.stack || err) });
  }
};
`;

const LID_WORKER_SNIPPET = `
let ex, h, n;
onmessage = async ev => {
  const m = ev.data;
  try {
    if (m.type === "init") {
      ex = await instantiate(m, "tinyasr");
      const b = new Uint8Array(m.model), p = ex.tinylid_alloc(b.length);
      mem().set(b, p);
      h = ex.tinylid_load(p, b.length);
      ex.tinylid_dealloc(p, b.length);
      if (H) ex.tinylid_set_parallel_for(h, ex.tinyasr_web_parallel_for(), 0, H + 1);
      n = ex.tinylid_num_languages(h);
      const langs = [];
      for (let i = 0; i < n; i++) langs.push(str(ex.tinylid_language(h, i)));
      postMessage({ type: "ready", langs, threads: H + 1 });
    } else if (m.type === "predict") {
      const a = ex.tinylid_alloc(m.x.length * 4), o = ex.tinylid_alloc(n * 4);
      new Float32Array(MEM.buffer, a, m.x.length).set(m.x);
      const predict = H ? ex.tinylid_predict_parallel : ex.tinylid_predict;
      const rc = predict(h, a, m.x.length, 16000, 0, o);
      const probs = new Float32Array(MEM.buffer, o, n).slice();
      ex.tinylid_dealloc(a, m.x.length * 4);
      ex.tinylid_dealloc(o, n * 4);
      postMessage({ type: "probs", id: m.id, probs: rc === 0 ? probs : null });
    }
  } catch (err) {
    postMessage({ type: "error", text: String(err && err.stack || err) });
  }
};
`;

const LID_THRESHOLDS: ReadonlyArray<[number, number]> = [
  [1, 0.85],
  [2, 0.75],
  [4, 0.6],
];

const EXTRA_LANG_TO_META: Record<string, { file: string; code: string }> = {
  en: { file: 'en-ru-uk.tzf', code: 'en' },
  ru: { file: 'en-ru-uk.tzf', code: 'ru' },
  uk: { file: 'en-ru-uk.tzf', code: 'uk' },
  es: { file: 'en-es-it-pt.tzf', code: 'es' },
  it: { file: 'en-es-it-pt.tzf', code: 'it' },
  pt: { file: 'en-es-it-pt.tzf', code: 'pt' },
  fr: { file: 'fr-de.tzf', code: 'fr' },
  de: { file: 'fr-de.tzf', code: 'de' },
  hi: { file: 'hi-mr-ur.tzf', code: 'hi' },
  mr: { file: 'hi-mr-ur.tzf', code: 'mr' },
  ur: { file: 'hi-mr-ur.tzf', code: 'ur' },
  ar: { file: 'ar.tzf', code: 'ar' },
  gu: { file: 'gu-bn-pa-si-or-as.tzf', code: 'gu' },
  bn: { file: 'gu-bn-pa-si-or-as.tzf', code: 'bn' },
  pa: { file: 'gu-bn-pa-si-or-as.tzf', code: 'pa' },
  si: { file: 'gu-bn-pa-si-or-as.tzf', code: 'si' },
  or: { file: 'gu-bn-pa-si-or-as.tzf', code: 'or' },
  as: { file: 'gu-bn-pa-si-or-as.tzf', code: 'as' },
  ta: { file: 'ta-te-kn-ml.tzf', code: 'ta' },
  te: { file: 'ta-te-kn-ml.tzf', code: 'te' },
  kn: { file: 'ta-te-kn-ml.tzf', code: 'kn' },
  ml: { file: 'ta-te-kn-ml.tzf', code: 'ml' },
  ja: { file: 'ja.tzf', code: 'ja' },
  zh: { file: 'zh.tzf', code: 'zh-Hans' },
  ko: { file: 'ko.tzf', code: 'ko' },
  pl: { file: 'pl-cs-sk.tzf', code: 'pl' },
  cs: { file: 'pl-cs-sk.tzf', code: 'cs' },
  sk: { file: 'pl-cs-sk.tzf', code: 'sk' },
  id: { file: 'id-ms.tzf', code: 'id' },
  ms: { file: 'id-ms.tzf', code: 'ms' },
  tr: { file: 'tr-az.tzf', code: 'tr' },
  az: { file: 'tr-az.tzf', code: 'az' },
  vi: { file: 'vi.tzf', code: 'vi' },
  fa: { file: 'fa.tzf', code: 'fa' },
  he: { file: 'he.tzf', code: 'he' },
  nl: { file: 'nl-sv-no-da-is-af.tzf', code: 'nl' },
  sv: { file: 'nl-sv-no-da-is-af.tzf', code: 'sv' },
  no: { file: 'nl-sv-no-da-is-af.tzf', code: 'no-Bokmål' },
  nn: { file: 'nl-sv-no-da-is-af.tzf', code: 'no-Nynorsk' },
  da: { file: 'nl-sv-no-da-is-af.tzf', code: 'da' },
  is: { file: 'nl-sv-no-da-is-af.tzf', code: 'is' },
  af: { file: 'nl-sv-no-da-is-af.tzf', code: 'af' },
  hu: { file: 'hu-fi-et.tzf', code: 'hu' },
  fi: { file: 'hu-fi-et.tzf', code: 'fi' },
  et: { file: 'hu-fi-et.tzf', code: 'et' },
  ro: { file: 'ro-sq.tzf', code: 'ro' },
  sq: { file: 'ro-sq.tzf', code: 'sq' },
  el: { file: 'el.tzf', code: 'el' },
  ka: { file: 'ka-hy.tzf', code: 'ka' },
  hy: { file: 'ka-hy.tzf', code: 'hy' },
  bg: { file: 'bg-sr-hr-bs-sl-mk.tzf', code: 'bg' },
  sr: { file: 'bg-sr-hr-bs-sl-mk.tzf', code: 'sr' },
  hr: { file: 'bg-sr-hr-bs-sl-mk.tzf', code: 'hr' },
  bs: { file: 'bg-sr-hr-bs-sl-mk.tzf', code: 'bs' },
  sl: { file: 'bg-sr-hr-bs-sl-mk.tzf', code: 'sl' },
  mk: { file: 'bg-sr-hr-bs-sl-mk.tzf', code: 'mk' },
  lt: { file: 'lt-lv.tzf', code: 'lt' },
  lv: { file: 'lt-lv.tzf', code: 'lv' },
  kk: { file: 'kk-ky.tzf', code: 'kk' },
  ky: { file: 'kk-ky.tzf', code: 'ky' },
  uz: { file: 'uz.tzf', code: 'uz-Latn' },
  km: { file: 'en-km.tzf', code: 'km' },
  mn: { file: 'mn.tzf', code: 'mn' },
  tg: { file: 'tg.tzf', code: 'tg' },
  tk: { file: 'tk.tzf', code: 'tk' },
  ku: { file: 'ku.tzf', code: 'ku-Kurmanji' },
  kmr: { file: 'ku.tzf', code: 'ku-Kurmanji' },
  ckb: { file: 'ku.tzf', code: 'ku-Sorani' },
  tt: { file: 'tt-ba.tzf', code: 'tt' },
  ba: { file: 'tt-ba.tzf', code: 'ba' },
};

const SUPPORTED_LANG_TO_FILE: Record<string, string> = Object.fromEntries(
  Object.entries(EXTRA_LANG_TO_META).map(([lang, meta]) => [lang, meta.file])
);

export interface TinyAsrProgressEvent {
  phase: 'wasm' | 'detecting' | 'downloading' | 'loading' | 'ready' | 'transcribing';
  filename?: string;
  detectedLang?: string;
  label: string;
  loadedBytes?: number;
  totalBytes?: number;
  percent?: number;
}

export interface TinyAsrTranscriptUpdate {
  rawText: string;
  detectedLang: string;
  packFilename: string;
}

export interface TinyAsrResult {
  rawText: string;
  detectedLang: string;
  detectedLangName: string;
  packFilename: string;
  packId?: string;
  autoDownloaded: boolean;
  durationSec: number;
  rtf?: number;
  recordingWavUrl?: string;
}

interface WorkerEvent {
  type: 'commit' | 'replace' | 'partial';
  words?: TinyAsrWord[];
  open?: TinyAsrWord[];
  tail?: TinyAsrWord[];
}

function normalizeExtractedName(filename: string): string {
  return filename.trim().replace(/^\/+/, '').replace(/\.gz$/i, '');
}

async function gunzipBuffer(buf: ArrayBuffer): Promise<ArrayBuffer> {
  const header = new Uint8Array(buf, 0, Math.min(2, buf.byteLength));
  if (header[0] !== 0x1f || header[1] !== 0x8b) {
    return buf;
  }
  const stream = new Blob([buf]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Response(stream).arrayBuffer();
}

function createInlineWorker(scriptBody: string): Worker {
  const src = URL.createObjectURL(
    new Blob([THREADS_WORKER_SNIPPET, scriptBody], { type: 'text/javascript' })
  );
  const w = new Worker(src);
  const revoke = () => URL.revokeObjectURL(src);
  w.addEventListener('message', revoke, { once: true });
  w.addEventListener('error', revoke, { once: true });
  return w;
}

export async function isTinyAsrAssetCached(filename: string): Promise<boolean> {
  if (typeof caches === 'undefined') return false;
  try {
    const cache = await caches.open(MODEL_CACHE_NAME);
    const key = CACHE_ORIGIN + normalizeExtractedName(filename);
    const hit = await cache.match(key);
    return Boolean(hit);
  } catch {
    return false;
  }
}

export async function listCachedTinyAsrAssets(): Promise<string[]> {
  if (typeof caches === 'undefined') return [];
  try {
    const cache = await caches.open(MODEL_CACHE_NAME);
    const keys = await cache.keys();
    return keys
      .map((req) => req.url.replace(CACHE_ORIGIN, ''))
      .filter(Boolean);
  } catch {
    return [];
  }
}

export async function listCachedTinyAsrPacks(): Promise<string[]> {
  const all = await listCachedTinyAsrAssets();
  return all.filter((name) => name.endsWith('.tzf'));
}

export async function deleteCachedTinyAsrAsset(filename: string): Promise<void> {
  if (typeof caches === 'undefined') return;
  try {
    const cache = await caches.open(MODEL_CACHE_NAME);
    await cache.delete(CACHE_ORIGIN + normalizeExtractedName(filename));
  } catch {
    // ignore storage errors
  }
}

async function readOrFetchCachedBinary(params: {
  cacheKeyName: string;
  fetchUrl: string;
  expectedMb?: number;
  label: string;
  onProgress?: (ev: TinyAsrProgressEvent) => void;
}): Promise<ArrayBuffer> {
  const normalizedKey = normalizeExtractedName(params.cacheKeyName);
  const cacheUrl = CACHE_ORIGIN + normalizedKey;

  if (typeof caches !== 'undefined') {
    try {
      const cache = await caches.open(MODEL_CACHE_NAME);
      const cached = await cache.match(cacheUrl);
      if (cached) {
        return cached.arrayBuffer();
      }
    } catch {
      // CacheStorage disabled in private tabs; continue to network
    }
  }

  const res = await fetch(params.fetchUrl);
  if (!res.ok) {
    throw new Error(`Unable to fetch ${params.label} (${res.status})`);
  }

  const totalBytes = Number(res.headers.get('content-length')) || (params.expectedMb ?? 1) * 1e6;
  let downloaded: ArrayBuffer;

  if (res.body && params.onProgress) {
    const reader = res.body.getReader();
    const chunks: Uint8Array[] = [];
    let got = 0;
    params.onProgress({
      phase: 'downloading',
      filename: normalizedKey,
      label: `Downloading ${params.label}…`,
      loadedBytes: 0,
      totalBytes,
      percent: 0,
    });

    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        chunks.push(value);
        got += value.byteLength;
        params.onProgress({
          phase: 'downloading',
          filename: normalizedKey,
          label: `Downloading ${params.label}…`,
          loadedBytes: got,
          totalBytes,
          percent: Math.min(100, Math.round((got / Math.max(1, totalBytes)) * 100)),
        });
      }
    }
    downloaded = await new Blob(chunks as BlobPart[]).arrayBuffer();
  } else {
    downloaded = await res.arrayBuffer();
  }

  const unpacked = await gunzipBuffer(downloaded);

  if (typeof caches !== 'undefined') {
    try {
      const cache = await caches.open(MODEL_CACHE_NAME);
      await cache.put(
        cacheUrl,
        new Response(unpacked.slice(0), {
          headers: { 'Content-Type': 'application/octet-stream' },
        })
      );
    } catch {
      // Ignore quota exceeded gracefully
    }
  }

  return unpacked;
}

class TinyAsrBrowserRuntime {
  private worker: Worker | null = null;
  private lidWorker: Worker | null = null;
  private lidLangs: string[] | null = null;
  private lidBootPromise: Promise<void> | null = null;
  private lidSeq = 0;
  private lidWaiters = new Map<number, (probs: Float32Array | null) => void>();

  private initPromise: Promise<void> | null = null;
  private ready = false;
  private wasmCache: { wasm: ArrayBuffer; mt: ArrayBuffer | null; threads: number } | null = null;
  private vadBytes: ArrayBuffer | null = null;
  private paraBytes: ArrayBuffer | null = null;
  private modelBytesCache = new Map<string, ArrayBuffer>();
  private poolWorkers: Array<{
    worker: Worker;
    loadedModels: Set<string>;
    busy: boolean;
  }> = [];
  private threadsCount = 1;
  private loadedModels = new Set<string>();
  private loadingModels = new Map<string, Promise<void>>();
  private warmupStarted = false;

  // Active recording / transcription state
  private paras: TinyAsrWord[][] = [[]];
  private openWords: TinyAsrWord[] = [];
  private tailWords: TinyAsrWord[] = [];
  private stopWaiters: Array<{
    resolve: () => void;
    reject: (err: Error) => void;
  }> = [];
  private fileWaiters: Array<{
    resolve: (res: { rtf: number; lang: string }) => void;
    reject: (err: Error) => void;
  }> = [];

  private stream: MediaStream | null = null;
  private audioCtx: AudioContext | null = null;
  private micFlushFn: (() => Promise<void>) | null = null;
  private isFlushingMic = false;
  private lastRecordingWavUrl: string | null = null;
  private recAudio: Float32Array[] = [];
  private currentPackFile: string | null = null;
  private currentLang = 'en';
  private hasActiveSessionModel = false;
  private autoDownloadedThisSession = false;
  private autoDetectEnabled = true;
  private autoDownloadEnabled = true;
  private lidStep = 0;
  private lidBusy = false;
  private lidConfirmed = false;
  private lastLidConfidence = 0;
  private lastLidCheckSamples = 0;
  private recStopped = false;
  private isListening = false;
  private listeningStartedAt = 0;
  private pendingSwitchPromise: Promise<void> | null = null;

  private onTranscriptCb: ((update: TinyAsrTranscriptUpdate) => void) | null = null;
  private onProgressCb: ((ev: TinyAsrProgressEvent) => void) | null = null;

  private emitProgress(ev: TinyAsrProgressEvent) {
    this.onProgressCb?.(ev);
  }

  private resolvePackMeta(langOrPackId: string): { file: string; lang: string; packId?: string } {
    const byId = SPEECH_MODELS.find((m) => m.id === langOrPackId);
    if (byId) {
      return {
        file: normalizeExtractedName(byId.packFilename),
        lang: byId.isoCodes[0] ?? 'en',
        packId: byId.id,
      };
    }

    const byFile = SPEECH_MODELS.find(
      (m) => normalizeExtractedName(m.packFilename) === normalizeExtractedName(langOrPackId)
    );
    if (byFile) {
      return {
        file: normalizeExtractedName(byFile.packFilename),
        lang: byFile.isoCodes[0] ?? 'en',
        packId: byFile.id,
      };
    }

    const baseCode = langOrPackId.split('-')[0].toLowerCase();
    const mapped = EXTRA_LANG_TO_META[baseCode] ?? EXTRA_LANG_TO_META[langOrPackId.toLowerCase()];
    if (mapped) {
      const matchingCatalog = SPEECH_MODELS.find(
        (m) => normalizeExtractedName(m.packFilename) === mapped.file
      );
      return {
        file: mapped.file,
        lang: mapped.code,
        packId: matchingCatalog?.id,
      };
    }

    return {
      file: 'en-ru-uk.tzf',
      lang: 'en',
      packId: 'tinyasr-en-ru-uk',
    };
  }

  private async pickWasmBinary(prefix: string): Promise<ArrayBuffer> {
    try {
      const relaxed = await readOrFetchCachedBinary({
        cacheKeyName: `${prefix.replace('/tinyasr/', '')}-relaxed.wasm`,
        fetchUrl: `${prefix}-relaxed.wasm`,
        expectedMb: 0.9,
        label: 'TinyASR WASM (SIMD)',
      });
      if (WebAssembly.validate(relaxed)) {
        return relaxed;
      }
    } catch {
      // Fallback to baseline WASM
    }

    return readOrFetchCachedBinary({
      cacheKeyName: `${prefix.replace('/tinyasr/', '')}.wasm`,
      fetchUrl: `${prefix}.wasm`,
      expectedMb: 0.9,
      label: 'TinyASR WASM',
    });
  }

  public async ensureInitialized(params?: {
    usePar?: boolean;
    useLid?: boolean;
    awaitLid?: boolean;
    onProgress?: (ev: TinyAsrProgressEvent) => void;
  }): Promise<void> {
    if (params?.onProgress) {
      this.onProgressCb = params.onProgress;
    }

    if (!this.ready || !this.worker) {
      if (!this.initPromise) {
        this.initPromise = (async () => {
          try {
            this.emitProgress({
              phase: 'wasm',
              label: 'Initializing TinyASR WASM & Silero VAD…',
            });

            const canMt =
              typeof self !== 'undefined' &&
              self.crossOriginIsolated &&
              typeof SharedArrayBuffer === 'function';
            const threads = canMt ? Math.min(4, navigator.hardwareConcurrency || 1) : 1;

            const vadSpec = TINYASR_CORE_MODULES[0];
            const parSpec = TINYASR_CORE_MODULES[2];

            const [wasm, mt, vad, para] = await Promise.all([
              this.pickWasmBinary('/tinyasr/tinyasr'),
              threads > 1
                ? this.pickWasmBinary('/tinyasr/tinyasr-mt').catch(() => null)
                : Promise.resolve(null),
              readOrFetchCachedBinary({
                cacheKeyName: vadSpec.extractedName,
                fetchUrl: resolveTinyAsrModelUrl(vadSpec.filename),
                expectedMb: vadSpec.mb,
                label: vadSpec.name,
                onProgress: (ev) => this.emitProgress(ev),
              }),
              params?.usePar !== false
                ? readOrFetchCachedBinary({
                    cacheKeyName: parSpec.extractedName,
                    fetchUrl: resolveTinyAsrModelUrl(parSpec.filename),
                    expectedMb: parSpec.mb,
                    label: parSpec.name,
                    onProgress: (ev) => this.emitProgress(ev),
                  }).catch(() => null)
                : Promise.resolve(null),
            ]);

            this.wasmCache = { wasm, mt, threads };
            this.vadBytes = vad;
            this.paraBytes = para;

            await new Promise<void>((resolve, reject) => {
              const worker = createInlineWorker(ASR_WORKER_SNIPPET);
              this.worker = worker;

              const initTimeout = window.setTimeout(() => {
                reject(new Error('TinyASR WASM initialization timed out.'));
              }, 20000);

              worker.onmessage = (ev) => {
                const m = ev.data;
                if (m.type === 'ready') {
                  window.clearTimeout(initTimeout);
                  this.ready = true;
                  this.threadsCount = Number(m.threads || 1);
                  resolve();
                  return;
                }
                this.handleWorkerMessage(m);
              };

              worker.onerror = (err) => {
                window.clearTimeout(initTimeout);
                reject(new Error(err.message || 'TinyASR WASM worker error'));
              };

              const wasmCopy = wasm.slice(0);
              const vadCopy = vad.slice(0);
              const paraCopy = para ? para.slice(0) : null;
              const mtCopy = mt ? mt.slice(0) : null;

              const transfer: Transferable[] = [wasmCopy, vadCopy];
              if (paraCopy) transfer.push(paraCopy);
              if (mtCopy) transfer.push(mtCopy);

              worker.postMessage(
                {
                  type: 'init',
                  wasm: wasmCopy,
                  vad: vadCopy,
                  para: paraCopy,
                  mt: mtCopy,
                  threads,
                  helper: HELPER_WORKER_SNIPPET,
                },
                transfer
              );
            });
          } catch (err) {
            this.initPromise = null;
            throw err;
          }
        })();
      }
      await this.initPromise;
    }

    if (params?.useLid !== false) {
      const lidPromise = this.ensureLidReady();
      if (params?.awaitLid) {
        await lidPromise;
      } else {
        void lidPromise.catch(() => {
          // optional when user already has a cached pack offline
        });
      }
    }
  }

  public async ensureLidReady(): Promise<void> {
    if (this.lidWorker && this.lidLangs) return;
    if (this.lidBootPromise) return this.lidBootPromise;

    this.lidBootPromise = (async () => {
      try {
        if (!this.wasmCache) {
          await this.ensureInitialized({ useLid: false });
        }
        if (!this.wasmCache) {
          throw new Error('TinyASR WASM binaries are not initialized.');
        }

        const lidSpec = TINYASR_CORE_MODULES[1];
        const model = await readOrFetchCachedBinary({
          cacheKeyName: lidSpec.extractedName,
          fetchUrl: resolveTinyAsrModelUrl(lidSpec.filename),
          expectedMb: lidSpec.mb,
          label: lidSpec.name,
          onProgress: (ev) => this.emitProgress(ev),
        });

        await new Promise<void>((resolve, reject) => {
          const w = createInlineWorker(LID_WORKER_SNIPPET);
          this.lidWorker = w;
          const timeout = window.setTimeout(() => {
            reject(new Error('tinylid initialization timed out.'));
          }, 15000);

          w.onmessage = (ev) => {
            const m = ev.data;
            if (m.type === 'ready') {
              window.clearTimeout(timeout);
              this.lidLangs = m.langs;
              resolve();
            } else if (m.type === 'probs') {
              this.lidWaiters.get(m.id)?.(m.probs);
              this.lidWaiters.delete(m.id);
            } else if (m.type === 'error') {
              window.clearTimeout(timeout);
              reject(new Error(m.text || 'tinylid worker error'));
            }
          };

          w.onerror = (err) => {
            window.clearTimeout(timeout);
            reject(new Error(err.message || 'tinylid worker error'));
          };

          const { wasm, mt, threads } = this.wasmCache!;
          const wasmCopy = wasm.slice(0);
          const mtCopy = mt ? mt.slice(0) : null;
          const modelCopy = model.slice(0);
          const transfer: Transferable[] = [wasmCopy, modelCopy];
          if (mtCopy) transfer.push(mtCopy);

          w.postMessage(
            {
              type: 'init',
              wasm: wasmCopy,
              model: modelCopy,
              mt: mtCopy,
              threads,
              helper: HELPER_WORKER_SNIPPET,
            },
            transfer
          );
        });
      } catch (err) {
        this.lidBootPromise = null;
        throw err;
      }
    })();

    return this.lidBootPromise;
  }

  /**
   * Silently pre-warms WASM, Silero VAD, tinylid, and an already-cached preferred pack
   * at app startup without triggering any unrequested network downloads.
   */
  public async warmupIfCached(preferredModelId?: string): Promise<void> {
    if (this.warmupStarted) return;
    this.warmupStarted = true;
    try {
      const [hasVad, hasLid, cachedPacks] = await Promise.all([
        isTinyAsrAssetCached(TINYASR_CORE_MODULES[0].extractedName),
        isTinyAsrAssetCached(TINYASR_CORE_MODULES[1].extractedName),
        listCachedTinyAsrPacks(),
      ]);
      if (!hasVad && cachedPacks.length === 0) return;

      await this.ensureInitialized({
        useLid: hasLid,
        usePar: true,
        awaitLid: false,
      });

      if (cachedPacks.length > 0) {
        const preferred = preferredModelId
          ? this.resolvePackMeta(preferredModelId).file
          : null;
        const target =
          preferred && cachedPacks.includes(preferred) ? preferred : cachedPacks[0];
        await this.ensurePackDownloadedAndLoaded(target);
      }
    } catch {
      // Warmup is best-effort and never blocks the UI.
    }
  }

  private async ensurePoolWorker(
    slot: number,
    packFile: string
  ): Promise<{ worker: Worker; loadedModels: Set<string>; busy: boolean }> {
    if (!this.wasmCache || !this.vadBytes) {
      throw new Error('TinyASR runtime is not initialized.');
    }
    const modelBytes = this.modelBytesCache.get(packFile);
    if (!modelBytes) {
      throw new Error(`Model bytes for ${packFile} are not warmed in memory.`);
    }

    let entry = this.poolWorkers[slot];
    if (!entry) {
      const worker = createInlineWorker(ASR_WORKER_SNIPPET);
      entry = { worker, loadedModels: new Set<string>(), busy: false };
      this.poolWorkers[slot] = entry;

      await new Promise<void>((resolve, reject) => {
        const timeout = window.setTimeout(() => {
          reject(new Error('TinyASR pool worker initialization timed out.'));
        }, 20000);
        const onInit = (ev: MessageEvent) => {
          const m = ev.data;
          if (m?.type === 'ready') {
            window.clearTimeout(timeout);
            worker.removeEventListener('message', onInit);
            resolve();
          } else if (m?.type === 'error') {
            window.clearTimeout(timeout);
            worker.removeEventListener('message', onInit);
            reject(new Error(m.text || 'TinyASR pool worker error'));
          }
        };
        worker.addEventListener('message', onInit);

        const wasmCopy = this.wasmCache!.wasm.slice(0);
        const vadCopy = this.vadBytes!.slice(0);
        const paraCopy = this.paraBytes ? this.paraBytes.slice(0) : null;
        const mtCopy = this.wasmCache!.mt ? this.wasmCache!.mt.slice(0) : null;
        const transfer: Transferable[] = [wasmCopy, vadCopy];
        if (paraCopy) transfer.push(paraCopy);
        if (mtCopy) transfer.push(mtCopy);

        worker.postMessage(
          {
            type: 'init',
            wasm: wasmCopy,
            vad: vadCopy,
            para: paraCopy,
            mt: mtCopy,
            threads: 1, // Pool workers parallelize across chunks on separate cores.
            helper: HELPER_WORKER_SNIPPET,
          },
          transfer
        );
      });
    }

    if (!entry.loadedModels.has(packFile)) {
      await new Promise<void>((resolve, reject) => {
        const onLoaded = (ev: MessageEvent) => {
          const m = ev.data;
          if (m?.type === 'loaded' && m.file === packFile) {
            entry.worker.removeEventListener('message', onLoaded);
            entry.loadedModels.add(packFile);
            resolve();
          } else if (m?.type === 'error') {
            entry.worker.removeEventListener('message', onLoaded);
            reject(new Error(m.text || `Failed loading ${packFile} in pool worker`));
          }
        };
        entry.worker.addEventListener('message', onLoaded);
        const copy = modelBytes.slice(0);
        entry.worker.postMessage({ type: 'model', file: packFile, buf: copy }, [copy]);
      });
    }

    return entry;
  }

  private async runChunkOnWorker(
    worker: Worker,
    packFile: string,
    lang: string,
    pcm16k: Float32Array
  ): Promise<{ text: string; lang: string; rtf: number }> {
    return new Promise((resolve, reject) => {
      const paras: TinyAsrWord[][] = [[]];
      let openWords: TinyAsrWord[] = [];
      let tailWords: TinyAsrWord[] = [];

      const onMsg = (ev: MessageEvent) => {
        const m = ev.data;
        if (!m || typeof m !== 'object') return;
        if (m.type === 'events' && Array.isArray(m.ev)) {
          if (m.reset) {
            paras.length = 0;
            paras.push([]);
            openWords = [];
            tailWords = [];
          }
          for (const e of m.ev as WorkerEvent[]) {
            if (e.type === 'commit') {
              paras[paras.length - 1].push(...(e.words ?? []));
              openWords = [];
              tailWords = [];
            } else if (e.type === 'replace') {
              paras[paras.length - 1] = [...(e.words ?? [])];
              openWords = [];
              tailWords = [];
            } else if (e.type === 'partial') {
              openWords = e.open ?? [];
              tailWords = e.tail ?? [];
            }
          }
        } else if (m.type === 'filedone') {
          worker.removeEventListener('message', onMsg);
          resolve({
            text: assembleTinyAsrTranscript(paras, openWords, tailWords).trim(),
            lang: m.lang || lang,
            rtf: Number(m.rtf ?? 0),
          });
        } else if (m.type === 'error') {
          worker.removeEventListener('message', onMsg);
          reject(new Error(m.text || 'TinyASR chunk transcription error.'));
        }
      };

      worker.addEventListener('message', onMsg);
      const transfer = pcm16k.slice();
      worker.postMessage(
        {
          type: 'file',
          file: packFile,
          x: transfer,
          lang,
        },
        [transfer.buffer]
      );
    });
  }

  private handleWorkerMessage(m: {
    type: string;
    file?: string;
    text?: string;
    reset?: boolean;
    ev?: WorkerEvent[];
    done?: number;
    lang?: string;
    rtf?: number;
  }): void {
    if (m.type === 'loaded' && m.file) {
      this.loadedModels.add(m.file);
      return;
    }

    if (m.type === 'events' && Array.isArray(m.ev)) {
      if (m.reset) {
        this.paras = [[]];
        this.openWords = [];
        this.tailWords = [];
      }
      for (const e of m.ev) {
        if (e.type === 'commit') {
          this.paras[this.paras.length - 1].push(...(e.words ?? []));
          this.openWords = [];
          this.tailWords = [];
        } else if (e.type === 'replace') {
          this.paras[this.paras.length - 1] = [...(e.words ?? [])];
          this.openWords = [];
          this.tailWords = [];
        } else if (e.type === 'partial') {
          this.openWords = e.open ?? [];
          this.tailWords = e.tail ?? [];
        }
      }
      this.onTranscriptCb?.({
        rawText: assembleTinyAsrTranscript(this.paras, this.openWords, this.tailWords),
        detectedLang: this.currentLang,
        packFilename: this.currentPackFile ?? '',
      });
      return;
    }

    if (m.type === 'stopped') {
      const waiters = this.stopWaiters.splice(0);
      waiters.forEach((w) => w.resolve());
      return;
    }

    if (m.type === 'progress') {
      this.emitProgress({
        phase: 'transcribing',
        filename: this.currentPackFile ?? undefined,
        detectedLang: this.currentLang,
        label: `Transcribing ${getLanguageDisplayName(this.currentLang)} offline with TinyASR…`,
        percent: Math.round((m.done ?? 0) * 100),
      });
      return;
    }

    if (m.type === 'filedone') {
      const waiters = this.fileWaiters.splice(0);
      waiters.forEach((w) =>
        w.resolve({ rtf: Number(m.rtf ?? 0), lang: m.lang || this.currentLang })
      );
      return;
    }

    if (m.type === 'error') {
      const err = new Error(m.text || 'TinyASR WASM execution error.');
      this.fileWaiters.splice(0).forEach((w) => w.reject(err));
      this.stopWaiters.splice(0).forEach((w) => w.reject(err));
    }
  }

  public async ensurePackDownloadedAndLoaded(
    packIdOrFilename: string,
    onProgress?: (ev: TinyAsrProgressEvent) => void,
    customLabel?: string
  ): Promise<boolean> {
    if (onProgress) this.onProgressCb = onProgress;
    await this.ensureInitialized({ onProgress });

    const filename =
      packIdOrFilename.endsWith('.tzf') || packIdOrFilename.endsWith('.tzf.gz')
        ? normalizeExtractedName(packIdOrFilename)
        : this.resolvePackMeta(packIdOrFilename).file;

    if (this.loadedModels.has(filename)) return false;
    const inflight = this.loadingModels.get(filename);
    if (inflight) {
      await inflight;
      return false;
    }

    const wasCached = await isTinyAsrAssetCached(filename);
    const catalogEntry = SPEECH_MODELS.find(
      (m) => normalizeExtractedName(m.packFilename) === filename
    );
    const displayLabel = customLabel ?? catalogEntry?.name ?? filename;

    const loadPromise = (async () => {
      try {
        const unpacked = await readOrFetchCachedBinary({
          cacheKeyName: filename,
          fetchUrl: resolveTinyAsrModelUrl(filename),
          expectedMb: catalogEntry?.mb ?? 34,
          label: displayLabel,
          onProgress: (ev) => this.emitProgress(ev),
        });
        this.modelBytesCache.set(filename, unpacked);

        this.emitProgress({
          phase: 'loading',
          filename,
          label: `Loading ${catalogEntry?.languages ?? filename} into TinyASR WASM…`,
        });

        await new Promise<void>((resolve, reject) => {
          const w = this.worker;
          if (!w) {
            reject(new Error('TinyASR worker is unavailable.'));
            return;
          }
          const handler = (ev: MessageEvent) => {
            const msg = ev.data;
            if (msg.type === 'loaded' && msg.file === filename) {
              w.removeEventListener('message', handler);
              this.loadedModels.add(filename);
              resolve();
            } else if (msg.type === 'error') {
              w.removeEventListener('message', handler);
              reject(new Error(msg.text || `Failed loading ${filename}`));
            }
          };
          w.addEventListener('message', handler);
          const bufCopy = unpacked.slice(0);
          w.postMessage({ type: 'model', file: filename, buf: bufCopy }, [bufCopy]);
        });
      } finally {
        this.loadingModels.delete(filename);
      }
    })();

    this.loadingModels.set(filename, loadPromise);
    await loadPromise;
    return !wasCached;
  }

  private async detectLanguage(
    pcm16k: Float32Array
  ): Promise<{ lang: string; p: number; top: Array<{ lang: string; p: number }> } | null> {
    if (!this.lidWorker || !this.lidLangs) return null;
    const id = ++this.lidSeq;
    const langs = this.lidLangs;
    return new Promise((resolve) => {
      const timeout = window.setTimeout(() => {
        this.lidWaiters.delete(id);
        resolve(null);
      }, 4500);
      this.lidWaiters.set(id, (probs) => {
        window.clearTimeout(timeout);
        if (!probs) {
          resolve(null);
          return;
        }
        const top = Array.from(probs)
          .map((p, idx) => ({ lang: langs[idx], p }))
          .sort((a, b) => b.p - a.p)
          .slice(0, 12);
        resolve({ lang: top[0].lang, p: top[0].p, top });
      });
      const copy = pcm16k.slice();
      this.lidWorker?.postMessage({ type: 'predict', id, x: copy }, [copy.buffer]);
    });
  }

  private async evaluateLidWindow(
    pcm16k: Float32Array,
    sec: number,
    minProb: number,
    allowRawFallback = false
  ): Promise<
    | { lang: string; p: number; sure: boolean; top: Array<{ lang: string; p: number }> }
    | undefined
    | null
  > {
    const normalized = normalizeQuietPcm16k(pcm16k);
    const speech = extractSpeechSamples(normalized);
    const needed = Math.floor(sec * 16000);
    const input =
      speech.length >= needed && needed > 0
        ? speech.slice(0, needed)
        : allowRawFallback && normalized.length >= Math.floor(0.4 * 16000)
          ? normalized.slice(0, Math.min(normalized.length, Math.max(needed, 16000 * 30)))
          : null;
    if (!input) return undefined;
    const res = await this.detectLanguage(input);
    if (!res) return null;
    return {
      ...res,
      sure: res.p >= minProb && res.lang !== 'other',
    };
  }

  private async applyDetectedPackAndReplay(
    lang: string,
    confidence: number,
    finishAfterReplay: boolean
  ): Promise<void> {
    const target = this.resolvePackMeta(lang);
    const langName = getLanguageDisplayName(lang);
    const isCached = await isTinyAsrAssetCached(target.file);

    if (!isCached) {
      if (!this.autoDownloadEnabled || navigator.onLine === false) {
        throw new Error(
          `Detected ${langName} (${Math.round(confidence * 100)}%), but ${target.file} isn't downloaded yet. Connect to the internet to auto-download it.`
        );
      }
      const downloaded = await this.ensurePackDownloadedAndLoaded(
        target.file,
        this.onProgressCb ?? undefined,
        `${langName} (${target.file}) — detected ${Math.round(confidence * 100)}%`
      );
      if (downloaded) this.autoDownloadedThisSession = true;
    } else if (!this.loadedModels.has(target.file)) {
      await this.ensurePackDownloadedAndLoaded(target.file, this.onProgressCb ?? undefined);
    }

    this.currentPackFile = target.file;
    this.currentLang = target.lang;
    this.hasActiveSessionModel = true;

    if (finishAfterReplay) {
      this.emitProgress({
        phase: 'transcribing',
        filename: target.file,
        detectedLang: target.lang,
        label: `Transcribing full saved ${langName} audio…`,
      });
    }

    const validChunks = this.recAudio.filter((c) => c.length > 0);
    const totalLen = validChunks.reduce((acc, c) => acc + c.length, 0);
    const joined = new Float32Array(totalLen);
    let writeOff = 0;
    for (const c of validChunks) {
      joined.set(c, writeOff);
      writeOff += c.length;
    }
    const normalized = normalizeQuietPcm16k(joined);

    if (finishAfterReplay && this.worker) {
      // Use TinyASR's batched file decoder when finishing a switched-pack recording:
      // dramatically faster than 500 tiny 40ms streaming pushes and keeps every word.
      this.paras = [[]];
      this.openWords = [];
      this.tailWords = [];
      await new Promise<{ rtf: number; lang: string }>((resolve, reject) => {
        const timeout = window.setTimeout(
          () => reject(new Error('TinyASR timed out while finishing saved audio.')),
          60000
        );
        this.fileWaiters.push({
          resolve: (res) => {
            window.clearTimeout(timeout);
            resolve(res);
          },
          reject: (err) => {
            window.clearTimeout(timeout);
            reject(err);
          },
        });
        const pcmTransfer = normalized.slice();
        this.worker?.postMessage(
          {
            type: 'file',
            file: target.file,
            x: pcmTransfer,
            lang: target.lang,
          },
          [pcmTransfer.buffer]
        );
      });
      return;
    }

    // Batch live mid-recording replay into 0.5s (8000-sample) chunks instead of 40ms slices
    // to eliminate hundreds of redundant WASM/JS boundary crossings.
    const replayChunks: Float32Array[] = [];
    for (let i = 0; i < normalized.length; i += 8000) {
      replayChunks.push(normalized.slice(i, Math.min(i + 8000, normalized.length)));
    }

    this.worker?.postMessage({
      type: 'replay',
      file: target.file,
      lang: target.lang,
      chunks: replayChunks,
      finish: finishAfterReplay,
    });
  }

  private stepLiveAutoDetect(): void {
    if (
      !this.autoDetectEnabled ||
      this.lidBusy ||
      this.recStopped ||
      this.isFlushingMic
    ) {
      return;
    }
    const total = this.recAudio.reduce((acc, c) => acc + c.length, 0);
    const inInitialEscalation = this.lidStep < LID_THRESHOLDS.length;
    const [sec, minP] = inInitialEscalation
      ? LID_THRESHOLDS[this.lidStep]
      : [4.0, 0.6];

    if (inInitialEscalation) {
      if (total < sec * 16000) return;
    } else {
      // After initial 1s/2s/4s checks, re-evaluate every >= 4s of new audio when a pause
      // or low-confidence state indicates a possible language/speaker switch.
      if (total - this.lastLidCheckSamples < 4 * 16000) return;
    }

    const joined = new Float32Array(total);
    let offset = 0;
    for (const c of this.recAudio) {
      joined.set(c, offset);
      offset += c.length;
    }

    if (!inInitialEscalation) {
      const trailingSilenceSec = measureTrailingSilenceSec(joined);
      if (
        !shouldRunStickyLid({
          autoDetectEnabled: this.autoDetectEnabled,
          lidConfirmed: this.lidConfirmed,
          currentPackFile: this.currentPackFile,
          lastConfidence: this.lastLidConfidence,
          trailingSilenceSec,
          speechSecAvailable: Math.min(4.5, total / 16000),
        })
      ) {
        return;
      }
    }

    this.lidBusy = true;
    this.lastLidCheckSamples = total;
    const lidProbe =
      !inInitialEscalation && joined.length > 4.5 * 16000
        ? joined.subarray(joined.length - Math.floor(4.5 * 16000))
        : joined;

    void this.evaluateLidWindow(lidProbe, sec, minP)
      .then(async (verdict) => {
        this.lidBusy = false;
        if (verdict !== undefined && inInitialEscalation) this.lidStep++;
        if (!verdict) return;

        const cachedPacks = await listCachedTinyAsrPacks();
        const decision = resolveAutoDetectedPackDecision({
          candidates: verdict.top,
          supportedLangToFile: SUPPORTED_LANG_TO_FILE,
          cachedPackFiles: cachedPacks,
          currentPackFile: this.currentPackFile,
          minConfidence: minP,
          allowAutoDownload: this.autoDownloadEnabled,
          isOnline: navigator.onLine !== false,
        });
        if (!decision || decision.action === 'needs_online_download') return;

        const currentBase = this.currentLang.split('-')[0].toLowerCase();
        const samePackAndLang =
          this.hasActiveSessionModel &&
          decision.packFile === this.currentPackFile &&
          decision.selectedLang === currentBase;

        if (samePackAndLang) {
          this.lidConfirmed = true;
          this.lastLidConfidence = decision.confidence;
          return;
        }
        // Always allow switching to a different spoken language pack even if the preferred
        // pack is already downloaded and previously confirmed.
        if (this.lidConfirmed && decision.confidence < 0.6) return;

        this.lidConfirmed = true;
        this.lastLidConfidence = decision.confidence;
        this.pendingSwitchPromise = this.applyDetectedPackAndReplay(
          decision.selectedLang,
          decision.confidence,
          false
        ).finally(() => {
          this.pendingSwitchPromise = null;
        });
        await this.pendingSwitchPromise;
      })
      .catch(() => {
        this.lidBusy = false;
      });
  }

  private async openMicrophone16k(
    onChunk: (samples: Float32Array) => void
  ): Promise<{ stream: MediaStream; ctx: AudioContext; flushTail: () => Promise<void> }> {
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: true,
        noiseSuppression: true,
        autoGainControl: true,
      },
    });
    let ctx: AudioContext;
    try {
      ctx = new AudioContext({ sampleRate: 16000 });
    } catch {
      ctx = new AudioContext();
    }
    if (ctx.state === 'suspended') {
      await ctx.resume();
    }

    const resamplerCode = `
      class TinyFlowPcmWorklet extends AudioWorkletProcessor {
        constructor() {
          super();
          this.r = sampleRate / 16000;
          this.needResample = Math.abs(sampleRate - 16000) > 1;
          this.t = 0;
          this.q = 0;
          this.o = [];
          this.taps = 15;
          this.half = 7;
          this.kernel = new Float32Array(this.taps);
          this.hist = new Float32Array(this.taps - 1);
          if (this.needResample) {
            const fc = Math.min(7200, sampleRate * 0.45) / sampleRate;
            let sum = 0;
            for (let i = 0; i < this.taps; i++) {
              const k = i - this.half;
              const sinc = k === 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * k) / (Math.PI * k);
              const hann = 0.5 * (1 - Math.cos((2 * Math.PI * i) / (this.taps - 1)));
              const w = sinc * hann;
              this.kernel[i] = w;
              sum += w;
            }
            for (let i = 0; i < this.taps; i++) this.kernel[i] /= sum || 1;
          }
          this.port.onmessage = (ev) => {
            if (ev.data === "flush") {
              if (this.o.length > 0) {
                const out = Float32Array.from(this.o);
                this.o = [];
                this.port.postMessage({ type: "chunk", data: out }, [out.buffer]);
              }
              this.port.postMessage({ type: "flushed" });
            }
          };
        }
        process(inputs) {
          const ch = inputs[0]?.[0];
          if (!ch) return true;
          const n = ch.length;
          if (!this.needResample) {
            for (let j = 0; j < n; j++) this.o.push(ch[j]);
          } else {
            const pad = this.hist.length;
            const buf = new Float32Array(pad + n);
            buf.set(this.hist, 0);
            buf.set(ch, pad);
            const x = new Float32Array(n);
            const kernel = this.kernel;
            const taps = this.taps;
            for (let j = 0; j < n; j++) {
              let acc = 0;
              for (let k = 0; k < taps; k++) acc += buf[j + k] * kernel[k];
              x[j] = acc;
            }
            this.hist.set(buf.subarray(n, n + pad));
            const r = this.r;
            let t = this.t;
            while (t < n - 1) {
              const k = Math.floor(t), f = t - k, a = k < 0 ? this.q : x[k];
              this.o.push(a + (x[k + 1] - a) * f);
              t += r;
            }
            this.t = t - n;
            this.q = x[n - 1];
          }
          if (this.o.length >= 640) {
            const out = Float32Array.from(this.o);
            this.o = [];
            this.port.postMessage({ type: "chunk", data: out }, [out.buffer]);
          }
          return true;
        }
      }
      registerProcessor("tinyflow-pcm", TinyFlowPcmWorklet);
    `;

    try {
      const workletUrl = URL.createObjectURL(
        new Blob([resamplerCode], { type: 'text/javascript' })
      );
      try {
        await ctx.audioWorklet.addModule(workletUrl);
      } finally {
        URL.revokeObjectURL(workletUrl);
      }
      const source = ctx.createMediaStreamSource(stream);
      const node = new AudioWorkletNode(ctx, 'tinyflow-pcm');
      let flushedResolvers: Array<() => void> = [];
      node.port.onmessage = (ev) => {
        const msg = ev.data;
        if (msg instanceof Float32Array) {
          onChunk(msg);
        } else if (msg && typeof msg === 'object' && msg.type === 'chunk' && msg.data instanceof Float32Array) {
          onChunk(msg.data);
        } else if (msg && typeof msg === 'object' && msg.type === 'flushed') {
          const pending = flushedResolvers.splice(0);
          pending.forEach((fn) => fn());
        }
      };
      source.connect(node);
      // Connect through a silent zero-gain sink so Android Chrome, Safari, and WebViews
      // continuously pull audio frames through AudioWorkletNode without playing feedback.
      const silentGain = ctx.createGain();
      silentGain.gain.value = 0;
      node.connect(silentGain);
      silentGain.connect(ctx.destination);
      const flushTail = () =>
        new Promise<void>((resolve) => {
          let settled = false;
          const finish = () => {
            if (settled) return;
            settled = true;
            window.clearTimeout(guard);
            resolve();
          };
          const guard = window.setTimeout(finish, 150);
          flushedResolvers.push(finish);
          try {
            node.port.postMessage('flush');
          } catch {
            finish();
          }
        });
      return { stream, ctx, flushTail };
    } catch {
      const source = ctx.createMediaStreamSource(stream);
      const proc = ctx.createScriptProcessor(2048, 1, 1);
      const ratio = ctx.sampleRate / 16000;
      let t = 0;
      const acc: number[] = [];
      proc.onaudioprocess = (ev) => {
        const input = ev.inputBuffer.getChannelData(0);
        const n = input.length;
        while (t < n - 1) {
          const k = Math.floor(t);
          const f = t - k;
          acc.push(input[k] + (input[k + 1] - input[k]) * f);
          t += ratio;
        }
        t -= n;
        while (acc.length >= 640) {
          const chunk = new Float32Array(acc.splice(0, 640));
          onChunk(chunk);
        }
      };
      source.connect(proc);
      proc.connect(ctx.destination);
      const flushTail = async () => {
        if (acc.length > 0) {
          const tail = new Float32Array(acc.splice(0, acc.length));
          onChunk(tail);
        }
      };
      return { stream, ctx, flushTail };
    }
  }

  public async startLiveListening(params: {
    activeSpeechModelId: string;
    autoDownload: boolean;
    useLid: boolean;
    usePar: boolean;
    onTranscriptUpdate?: (update: TinyAsrTranscriptUpdate) => void;
    onProgress?: (ev: TinyAsrProgressEvent) => void;
  }): Promise<{ detectFirstMode: boolean }> {
    this.onTranscriptCb = params.onTranscriptUpdate ?? null;
    this.onProgressCb = params.onProgress ?? null;
    this.autoDetectEnabled = true;
    this.autoDownloadEnabled = params.autoDownload !== false;
    this.autoDownloadedThisSession = false;

    const cachedPacks = await listCachedTinyAsrPacks();
    const preferredMeta = this.resolvePackMeta(params.activeSpeechModelId);
    const hasPreferredCached = cachedPacks.includes(preferredMeta.file);
    const detectFirstMode = cachedPacks.length === 0;
    const isLidCached = await isTinyAsrAssetCached('tinylid.bin');
    const shouldAwaitLid = detectFirstMode || isLidCached || navigator.onLine !== false;

    await this.ensureInitialized({
      useLid: true,
      usePar: params.usePar,
      awaitLid: shouldAwaitLid,
      onProgress: params.onProgress,
    }).catch(async (err) => {
      // If completely offline without tinylid cached yet, fall back to cached pack only.
      if (!detectFirstMode && cachedPacks.length > 0) {
        await this.ensureInitialized({
          useLid: false,
          usePar: params.usePar,
          awaitLid: false,
          onProgress: params.onProgress,
        });
        return;
      }
      throw err;
    });

    this.paras = [[]];
    this.openWords = [];
    this.tailWords = [];
    this.recAudio = [];
    this.micFlushFn = null;
    this.isFlushingMic = false;
    this.lidStep = 0;
    this.lidBusy = false;
    this.lidConfirmed = false;
    this.lastLidConfidence = 0;
    this.lastLidCheckSamples = 0;
    this.recStopped = false;
    this.hasActiveSessionModel = false;
    this.isListening = true;
    this.listeningStartedAt = Date.now();

    if (!detectFirstMode) {
      const startFile = hasPreferredCached
        ? preferredMeta.file
        : cachedPacks[0] ?? preferredMeta.file;
      const startMeta = this.resolvePackMeta(startFile);
      this.currentPackFile = startMeta.file;
      this.currentLang = hasPreferredCached ? preferredMeta.lang : startMeta.lang;
      const downloaded = await this.ensurePackDownloadedAndLoaded(
        startMeta.file,
        params.onProgress
      );
      if (downloaded) this.autoDownloadedThisSession = true;
      this.hasActiveSessionModel = true;
    } else {
      // Zero downloaded language packs yet! Do NOT pre-download English.
      // Only tinylid is loaded (~3.7 MB). Listen first, detect language, then download ONLY that pack.
      this.currentPackFile = null;
      this.currentLang = '';
      this.emitProgress({
        phase: 'detecting',
        label: 'Auto-detecting your language — speak now…',
      });
    }

    const onChunk = (chunk: Float32Array) => {
      if (this.recStopped || chunk.length === 0) return;
      const sliceCopy = chunk.slice();
      this.recAudio.push(sliceCopy);
      if (this.hasActiveSessionModel) {
        this.worker?.postMessage({ type: 'audio', x: chunk }, [chunk.buffer]);
      }
      this.stepLiveAutoDetect();
    };

    // Start the worker session BEFORE opening the microphone so zero opening words are dropped.
    if (this.hasActiveSessionModel && this.currentPackFile) {
      this.worker?.postMessage({
        type: 'start',
        file: this.currentPackFile,
        lang: this.currentLang,
      });
    }

    const opened = await this.openMicrophone16k(onChunk);
    this.stream = opened.stream;
    this.audioCtx = opened.ctx;
    this.micFlushFn = opened.flushTail;

    return { detectFirstMode };
  }

  private saveRecordingWavUrl(chunks: Float32Array[]): string | undefined {
    if (chunks.length === 0) return undefined;
    try {
      if (this.lastRecordingWavUrl) {
        URL.revokeObjectURL(this.lastRecordingWavUrl);
        this.lastRecordingWavUrl = null;
      }
      const wavBytes = encodePcm16kWav(chunks, 16000);
      const blob = new Blob([wavBytes as BlobPart], { type: 'audio/wav' });
      const url = URL.createObjectURL(blob);
      this.lastRecordingWavUrl = url;
      return url;
    } catch {
      return undefined;
    }
  }

  public async stopLiveListening(): Promise<TinyAsrResult> {
    this.isFlushingMic = true;
    this.isListening = false;
    const durationSec = Math.max(1, Math.round((Date.now() - this.listeningStartedAt) / 1000));

    // Flush the final buffered AudioWorklet / ScriptProcessor samples BEFORE closing the mic
    // so the very last syllable is always saved into this.recAudio and pushed to the worker.
    const flushFn = this.micFlushFn;
    this.micFlushFn = null;
    if (flushFn) {
      await flushFn().catch(() => {});
    }

    this.recStopped = true;
    this.isFlushingMic = false;

    this.stream?.getTracks().forEach((t) => t.stop());
    this.stream = null;
    if (this.audioCtx) {
      await this.audioCtx.close().catch(() => {});
      this.audioCtx = null;
    }

    const recordingWavUrl = this.saveRecordingWavUrl(this.recAudio);

    this.emitProgress({
      phase: 'transcribing',
      filename: this.currentPackFile ?? undefined,
      detectedLang: this.currentLang || undefined,
      label: 'Finishing live transcription of saved audio…',
    });

    if (this.pendingSwitchPromise) {
      await this.pendingSwitchPromise.catch(() => {});
    }

    // Build full saved PCM once and extract a compact 4.5s sample for fast tinylid verification.
    // Running tinylid on 15-30s of audio blocked stop by 1.3-3s+; 4.5s runs in ~200ms.
    const totalSamples = this.recAudio.reduce((acc, c) => acc + c.length, 0);
    let joinedSaved = new Float32Array(0);
    let peakSaved = 0;
    let speechSecSaved = 0;
    let lidInputSample = new Float32Array(0);

    if (totalSamples > 0) {
      joinedSaved = new Float32Array(totalSamples);
      let off = 0;
      for (const c of this.recAudio) {
        joinedSaved.set(c, off);
        off += c.length;
      }
      for (let i = 0; i < joinedSaved.length; i++) {
        const abs = Math.abs(joinedSaved[i]);
        if (abs > peakSaved) peakSaved = abs;
      }
      const maxLidSamples = 5 * 16000;
      if (joinedSaved.length <= maxLidSamples) {
        lidInputSample = joinedSaved;
      } else {
        // Sample first 2.5s + last 2.5s to catch both opening language and mid-clip switches cheaply.
        const half = Math.floor(maxLidSamples / 2);
        lidInputSample = new Float32Array(maxLidSamples);
        lidInputSample.set(joinedSaved.subarray(0, half), 0);
        lidInputSample.set(joinedSaved.subarray(joinedSaved.length - half), half);
      }
      const normalizedLidProbe = normalizeQuietPcm16k(lidInputSample);
      speechSecSaved = extractSpeechSamples(normalizedLidProbe).length / 16000;
    }

    // Always run the compact parallel 4.5s tinylid verification at stop so early false locks
    // or mid-recording language switches are always caught without adding sequential latency.
    const canRunLidCheck =
      this.autoDetectEnabled &&
      lidInputSample.length > 0 &&
      (speechSecSaved >= 0.2 || (joinedSaved.length >= 0.4 * 16000 && peakSaved >= 0.003));

    // Run final session finish on the ASR worker and the compact 4.5s tinylid check on the LID
    // worker IN PARALLEL so normal recordings finish in ~1 worker round-trip instead of waiting
    // sequentially for tinylid before even sending `stop`.
    const stopPromise =
      this.hasActiveSessionModel && this.worker
        ? new Promise<void>((resolve, reject) => {
            const timeout = window.setTimeout(resolve, 60000);
            this.stopWaiters.push({
              resolve: () => {
                window.clearTimeout(timeout);
                resolve();
              },
              reject: (err) => {
                window.clearTimeout(timeout);
                reject(err);
              },
            });
            this.worker?.postMessage({ type: 'stop' });
          })
        : Promise.resolve();

    const lidCheckPromise = canRunLidCheck
      ? (async () => {
          await this.ensureLidReady().catch(() => {});
          const targetSec = Math.min(4.5, Math.max(0.4, speechSecSaved || lidInputSample.length / 16000));
          const verdict = await this.evaluateLidWindow(
            lidInputSample,
            targetSec,
            0.55,
            true
          ).catch(() => null);
          if (!verdict) return null;
          const cachedPacks = await listCachedTinyAsrPacks();
          return resolveAutoDetectedPackDecision({
            candidates: verdict.top,
            supportedLangToFile: SUPPORTED_LANG_TO_FILE,
            cachedPackFiles: cachedPacks,
            currentPackFile: this.currentPackFile,
            minConfidence: 0.55,
            allowAutoDownload: this.autoDownloadEnabled,
            isOnline: navigator.onLine !== false,
            allowFallbackToTop: true,
          });
        })()
      : Promise.resolve(null);

    const [, decision] = await Promise.all([stopPromise, lidCheckPromise]);

    if (decision) {
      if (decision.action === 'needs_online_download') {
        throw new Error(
          `Detected ${getLanguageDisplayName(decision.selectedLang)}, but ${decision.packFile} is not downloaded yet. Connect to the internet to auto-download it.`
        );
      }
      const needsSwitch =
        !this.hasActiveSessionModel ||
        decision.packFile !== this.currentPackFile ||
        decision.selectedLang !== this.currentLang.split('-')[0].toLowerCase();
      if (needsSwitch) {
        await this.applyDetectedPackAndReplay(
          decision.selectedLang,
          decision.confidence,
          true
        );
      }
    }

    if (!this.hasActiveSessionModel) {
      throw new Error(
        'Could not detect a spoken language yet. Speak clearly for a second or download a language pack in Models.'
      );
    }

    let rawText = assembleTinyAsrTranscript(this.paras, this.openWords, this.tailWords).trim();

    // Rescue pass: gated strictly to cases where VAD/energy heard real speech and streaming
    // returned blank. Clean audio skips denoising; moderate/noisy audio runs fast CPU denoise.
    if (
      this.worker &&
      this.currentPackFile &&
      shouldRetryBlankSpeechChunk({
        rawText,
        speechSec:
          speechSecSaved >= 0.2
            ? speechSecSaved
            : joinedSaved.length >= 0.4 * 16000 && peakSaved >= 0.004
              ? joinedSaved.length / 16000
              : 0,
        minSpeechSec: 0.25,
      })
    ) {
      const prepared = prepareChunkForTinyAsr(joinedSaved, normalizeQuietPcm16k);
      if (!prepared.skip) {
        this.paras = [[]];
        this.openWords = [];
        this.tailWords = [];
        this.emitProgress({
          phase: 'transcribing',
          filename: this.currentPackFile,
          detectedLang: this.currentLang || undefined,
          label: `Re-checking saved ${getLanguageDisplayName(this.currentLang || 'en')} audio…`,
        });
        await new Promise<{ rtf: number; lang: string }>((resolve, reject) => {
          this.fileWaiters.push({ resolve, reject });
          const pcmTransfer = prepared.pcm.slice();
          this.worker?.postMessage(
            {
              type: 'file',
              file: this.currentPackFile,
              x: pcmTransfer,
              lang: this.currentLang,
            },
            [pcmTransfer.buffer]
          );
        });
        rawText = assembleTinyAsrTranscript(this.paras, this.openWords, this.tailWords).trim();
      }
    }

    const packFile = this.currentPackFile ?? 'en-ru-uk.tzf';
    const matchedPack = SPEECH_MODELS.find(
      (m) => normalizeExtractedName(m.packFilename) === packFile
    );

    return {
      rawText,
      detectedLang: this.currentLang || 'en',
      detectedLangName: getLanguageDisplayName(this.currentLang || 'en'),
      packFilename: packFile,
      packId: matchedPack?.id,
      autoDownloaded: this.autoDownloadedThisSession,
      durationSec,
      recordingWavUrl,
    };
  }

  public cancelListening(): void {
    this.recStopped = true;
    this.isFlushingMic = false;
    this.micFlushFn = null;
    this.isListening = false;
    this.stream?.getTracks().forEach((t) => t.stop());
    this.stream = null;
    if (this.audioCtx) {
      void this.audioCtx.close().catch(() => {});
      this.audioCtx = null;
    }
    if (this.hasActiveSessionModel) {
      this.worker?.postMessage({ type: 'stop' });
    }
  }

  public async transcribeAudioFile(
    file: File,
    options: {
      activeSpeechModelId: string;
      autoDownload: boolean;
      useLid: boolean;
      usePar: boolean;
      onTranscriptUpdate?: (update: TinyAsrTranscriptUpdate) => void;
      onProgress?: (ev: TinyAsrProgressEvent) => void;
    }
  ): Promise<TinyAsrResult> {
    this.onTranscriptCb = options.onTranscriptUpdate ?? null;
    this.onProgressCb = options.onProgress ?? null;
    this.autoDetectEnabled = true;
    this.autoDownloadEnabled = options.autoDownload !== false;

    const isLidCached = await isTinyAsrAssetCached('tinylid.bin');
    const shouldAwaitLid = isLidCached || navigator.onLine !== false;

    await this.ensureInitialized({
      useLid: true,
      usePar: options.usePar,
      awaitLid: shouldAwaitLid,
      onProgress: options.onProgress,
    }).catch(async (err) => {
      const existingPacks = await listCachedTinyAsrPacks();
      if (existingPacks.length > 0) {
        await this.ensureInitialized({
          useLid: false,
          usePar: options.usePar,
          awaitLid: false,
          onProgress: options.onProgress,
        });
        return;
      }
      throw err;
    });

    this.emitProgress({
      phase: 'transcribing',
      label: `Decoding ${file.name}…`,
      percent: 0,
    });

    const tmpCtx = new AudioContext();
    const decoded = await tmpCtx.decodeAudioData(await file.arrayBuffer());
    await tmpCtx.close();

    const offlineCtx = new OfflineAudioContext(
      1,
      Math.max(1, Math.ceil(decoded.duration * 16000)),
      16000
    );
    const src = offlineCtx.createBufferSource();
    src.buffer = decoded;
    src.connect(offlineCtx.destination);
    src.start();
    const rendered = await offlineCtx.startRendering();
    const pcm16k = normalizeQuietPcm16k(rendered.getChannelData(0).slice());

    const cachedPacks = await listCachedTinyAsrPacks();
    let meta = this.resolvePackMeta(options.activeSpeechModelId);
    let autoDownloaded = false;

    if (options.useLid && this.lidLangs) {
      this.emitProgress({
        phase: 'detecting',
        label: 'Detecting spoken language with tinylid…',
      });

      const speechSec = extractSpeechSamples(pcm16k).length / 16000;
      const windows: Array<[number, number]> = [
        [Math.min(5, speechSec), 0.6],
        ...[...LID_THRESHOLDS].reverse(),
      ];

      let bestVerdict: { lang: string; p: number; top: Array<{ lang: string; p: number }> } | null =
        null;
      for (const [sec, minP] of windows) {
        if (sec < 0.35) continue;
        const v = await this.evaluateLidWindow(pcm16k, sec, minP);
        if (v?.sure) {
          bestVerdict = v;
          break;
        }
        if (!bestVerdict && v) bestVerdict = v;
      }

      if (bestVerdict) {
        const decision = resolveAutoDetectedPackDecision({
          candidates: bestVerdict.top,
          supportedLangToFile: SUPPORTED_LANG_TO_FILE,
          cachedPackFiles: cachedPacks,
          currentPackFile: cachedPacks.includes(meta.file) ? meta.file : cachedPacks[0] ?? null,
          minConfidence: 0.6,
          allowAutoDownload: options.autoDownload,
          isOnline: navigator.onLine !== false,
          allowFallbackToTop: true,
        });

        if (decision) {
          if (decision.action === 'needs_online_download') {
            throw new Error(
              `Detected ${getLanguageDisplayName(decision.selectedLang)} (${Math.round(
                decision.confidence * 100
              )}%), but ${decision.packFile} isn't cached offline. Connect to the internet to auto-download it.`
            );
          }

          meta = this.resolvePackMeta(decision.selectedLang);
          if (decision.action === 'download_and_switch') {
            const langLabel = getLanguageDisplayName(decision.selectedLang);
            autoDownloaded = await this.ensurePackDownloadedAndLoaded(
              meta.file,
              options.onProgress,
              `${langLabel} (${meta.file}) — detected ${Math.round(decision.confidence * 100)}%`
            );
          }
        }
      }
    }

    if (!autoDownloaded) {
      const wasCached = await isTinyAsrAssetCached(meta.file);
      if (!wasCached && cachedPacks.length === 0 && !options.autoDownload) {
        throw new Error(
          `No language pack downloaded yet. Turn on Auto-Download or load ${meta.file} in Models.`
        );
      }
      autoDownloaded = await this.ensurePackDownloadedAndLoaded(meta.file, options.onProgress);
    }

    this.currentPackFile = meta.file;
    this.currentLang = meta.lang;
    this.hasActiveSessionModel = true;

    const fileSnr = estimateChunkSnr(pcm16k);
    if (fileSnr.tier === 'silence') {
      const matchedPack = SPEECH_MODELS.find(
        (m) => normalizeExtractedName(m.packFilename) === meta.file
      );
      return {
        rawText: '',
        detectedLang: meta.lang,
        detectedLangName: getLanguageDisplayName(meta.lang),
        packFilename: meta.file,
        packId: matchedPack?.id,
        autoDownloaded,
        durationSec: Math.max(1, Math.round(decoded.duration)),
        rtf: 0,
        recordingWavUrl: this.saveRecordingWavUrl([pcm16k]),
      };
    }

    const segments = segmentAudioForPool(pcm16k, {
      parallelThresholdSec: 20,
      targetSec: 12,
      minSec: 6,
      maxSec: 18,
    });
    const hwCores = typeof navigator !== 'undefined' ? navigator.hardwareConcurrency || 1 : 1;
    const useParallelPool =
      segments.length >= 2 && hwCores >= 2 && this.modelBytesCache.has(meta.file);

    let finalLang = meta.lang;
    let rawText = '';
    let finalRtf = 0;

    if (useParallelPool) {
      const poolSize = Math.min(segments.length, 3, Math.max(2, hwCores - 1));
      const tPoolStart = performance.now();
      const results = new Array<string>(segments.length).fill('');
      let nextIdx = 0;
      let doneCount = 0;

      const workerEntries = await Promise.all(
        Array.from({ length: poolSize }, (_, slot) => this.ensurePoolWorker(slot, meta.file))
      );

      const runSlot = async (slotEntry: {
        worker: Worker;
        loadedModels: Set<string>;
        busy: boolean;
      }) => {
        while (true) {
          const i = nextIdx++;
          if (i >= segments.length) break;
          const seg = segments[i];
          slotEntry.busy = true;
          try {
            // Fast SNR gate per chunk: clean chunks skip denoising completely.
            const prepared = prepareChunkForTinyAsr(seg.pcm, normalizeQuietPcm16k);
            if (prepared.skip) continue;

            let chunkOut = await this.runChunkOnWorker(
              slotEntry.worker,
              meta.file,
              meta.lang,
              prepared.pcm
            );
            // Retry ONLY the specific blank chunk when VAD/energy heard > 0.5s speech.
            if (
              shouldRetryBlankSpeechChunk({
                rawText: chunkOut.text,
                speechSec: seg.snr.speechSec,
                minSpeechSec: 0.5,
              })
            ) {
              const rescued = normalizeQuietPcm16k(applyLightweightDenoise(seg.pcm));
              chunkOut = await this.runChunkOnWorker(
                slotEntry.worker,
                meta.file,
                meta.lang,
                rescued
              );
            }
            if (chunkOut.lang) finalLang = chunkOut.lang;
            results[i] = chunkOut.text;
          } finally {
            slotEntry.busy = false;
            doneCount++;
            this.emitProgress({
              phase: 'transcribing',
              filename: meta.file,
              detectedLang: meta.lang,
              label: `Transcribing ${getLanguageDisplayName(meta.lang)} offline with TinyASR…`,
              percent: Math.round((doneCount / segments.length) * 100),
            });
            this.onTranscriptCb?.({
              rawText: results.filter(Boolean).join(' '),
              detectedLang: meta.lang,
              packFilename: meta.file,
            });
          }
        }
      };

      await Promise.all(workerEntries.map((entry) => runSlot(entry)));
      rawText = results.filter(Boolean).join(' ').trim();
      finalRtf =
        decoded.duration > 0 ? (performance.now() - tPoolStart) / 1000 / decoded.duration : 0;
    } else {
      const prepared = prepareChunkForTinyAsr(pcm16k, normalizeQuietPcm16k);
      this.paras = [[]];
      this.openWords = [];
      this.tailWords = [];

      const doneInfo = await new Promise<{ rtf: number; lang: string }>((resolve, reject) => {
        this.fileWaiters.push({ resolve, reject });
        const pcmTransfer = prepared.pcm.slice();
        this.worker?.postMessage(
          {
            type: 'file',
            file: meta.file,
            x: pcmTransfer,
            lang: meta.lang,
          },
          [pcmTransfer.buffer]
        );
      });

      finalLang = doneInfo.lang || meta.lang;
      finalRtf = doneInfo.rtf;
      rawText = assembleTinyAsrTranscript(this.paras, this.openWords, this.tailWords).trim();

      if (
        shouldRetryBlankSpeechChunk({
          rawText,
          speechSec: fileSnr.speechSec,
          minSpeechSec: 0.5,
        })
      ) {
        const rescued = normalizeQuietPcm16k(applyLightweightDenoise(pcm16k));
        this.paras = [[]];
        this.openWords = [];
        this.tailWords = [];
        await new Promise<{ rtf: number; lang: string }>((resolve, reject) => {
          this.fileWaiters.push({ resolve, reject });
          const pcmTransfer = rescued.slice();
          this.worker?.postMessage(
            {
              type: 'file',
              file: meta.file,
              x: pcmTransfer,
              lang: meta.lang,
            },
            [pcmTransfer.buffer]
          );
        });
        rawText = assembleTinyAsrTranscript(this.paras, this.openWords, this.tailWords).trim();
      }
    }

    const matchedPack = SPEECH_MODELS.find(
      (m) => normalizeExtractedName(m.packFilename) === meta.file
    );

    const recordingWavUrl = this.saveRecordingWavUrl([pcm16k]);

    return {
      rawText,
      detectedLang: finalLang,
      detectedLangName: getLanguageDisplayName(finalLang),
      packFilename: meta.file,
      packId: matchedPack?.id,
      autoDownloaded,
      durationSec: Math.max(1, Math.round(decoded.duration)),
      rtf: finalRtf,
      recordingWavUrl,
    };
  }

  public getThreadsCount(): number {
    return this.threadsCount;
  }

  public isEngineReady(): boolean {
    return this.ready;
  }

  public isActiveListening(): boolean {
    return this.isListening;
  }
}

export const tinyAsrWebEngine = new TinyAsrBrowserRuntime();
