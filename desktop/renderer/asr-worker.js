// Official Telegram TinyASR v10 WebAssembly Worker
let x = null;
let MEM = null;
const models = {};
let S = 0;
let M = 0;
let vad = null;
let para = null;
const BEAM = 1; // fast real-time desktop decoding (full-context re-decodes happen continuously on pauses)

const mem = () => new Uint8Array(MEM.buffer);
function str(p) {
  const m = mem();
  let e = p;
  while (m[e]) e++;
  return new TextDecoder().decode(m.subarray(p, e));
}
function put(b) {
  const p = x.tinyasr_alloc(b.length);
  mem().set(b, p);
  return [p, b.length];
}
function cstr(s) { return put(new TextEncoder().encode(s + "\0")); }
function free([p, n]) { x.tinyasr_dealloc(p, n); }
function withPcm(a, f) {
  const p = x.tinyasr_alloc(a.length * 4);
  new Float32Array(MEM.buffer, p, a.length).set(a);
  try { return f(p); } finally { x.tinyasr_dealloc(p, a.length * 4); }
}

function loadModel(file, buf) {
  if (models[file]) return;
  const a = put(new Uint8Array(buf));
  const v = put(vad);
  const err = x.tinyasr_alloc(256);
  const m = x.tinyasr_load(a[0], a[1], v[0], v[1], err, 256);
  free(a); free(v);
  const e = str(err);
  x.tinyasr_dealloc(err, 256);
  if (!m) throw new Error(e || "Failed to load " + file);
  if (para) {
    const pb = put(para), pe = x.tinyasr_alloc(256);
    x.tinyasr_set_para(m, pb[0], pb[1], pe, 256);
    free(pb); x.tinyasr_dealloc(pe, 256);
  }
  models[file] = m;
}

function newSession(lang) {
  const l = cstr(lang || "");
  const err = x.tinyasr_alloc(512);
  mem()[err] = 0;
  const p = x.tinyasr_session_new(M, l[0], x.tinyasr_clock(), BEAM, 0, err, 512);
  const e = str(err);
  free(l); x.tinyasr_dealloc(err, 512);
  if (!p) throw new Error(e || "Could not start TinyASR session");
  return p;
}

function stopSession() {
  if (!S) return;
  const ev = JSON.parse(str(x.tinyasr_session_finish(S)));
  postMessage({ type: "events", ev });
  x.tinyasr_session_free(S);
  S = 0;
}

onmessage = async (ev) => {
  const m = ev.data;
  try {
    if (m.type === "init") {
      vad = new Uint8Array(m.vad);
      para = m.para ? new Uint8Array(m.para) : null;
      const now = () => performance.now() / 1000;
      const mod = await WebAssembly.compile(m.wasm);
      const inst = await WebAssembly.instantiate(mod, { env: { now } });
      x = inst.exports;
      MEM = x.memory;
      postMessage({ type: "ready" });
    } else if (m.type === "model") {
      loadModel(m.file, m.buf);
      postMessage({ type: "loaded", file: m.file });
    } else if (m.type === "start") {
      stopSession();
      M = models[m.file];
      S = newSession(m.lang);
      postMessage({ type: "started" });
    } else if (m.type === "audio") {
      if (S) {
        const res = JSON.parse(str(withPcm(m.x, (p) => x.tinyasr_session_push(S, p, m.x.length))));
        if (res.length) postMessage({ type: "events", ev: res });
      }
    } else if (m.type === "stop") {
      stopSession();
      postMessage({ type: "stopped" });
    }
  } catch (err) {
    postMessage({ type: "error", message: err.message || String(err) });
  }
};
