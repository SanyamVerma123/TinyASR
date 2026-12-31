export type AudioNoiseTier = 'silence' | 'clean' | 'moderate' | 'noisy';

export interface ChunkSnrEstimate {
  snrDb: number;
  speechSec: number;
  noiseFloorDb: number;
  speechPeakDb: number;
  tier: AudioNoiseTier;
}

export interface AudioPoolSegment {
  index: number;
  startSample: number;
  endSample: number;
  pcm: Float32Array;
  snr: ChunkSnrEstimate;
}

const SAMPLE_RATE_16K = 16000;

/**
 * Fast 30 ms frame-energy SNR estimator (runs in < 1 ms per 30 s of audio).
 * Classifies chunks into silence / clean / moderate / noisy so clean speech
 * skips denoising completely and pure silence skips TinyASR altogether.
 */
export function estimateChunkSnr(
  pcm16k: Float32Array,
  sampleRate = SAMPLE_RATE_16K
): ChunkSnrEstimate {
  const hop = Math.round(sampleRate * 0.03); // 30 ms
  const numFrames = Math.floor(pcm16k.length / hop);
  if (numFrames <= 0) {
    return {
      snrDb: 0,
      speechSec: 0,
      noiseFloorDb: -90,
      speechPeakDb: -90,
      tier: 'silence',
    };
  }

  const db = new Float32Array(numFrames);
  for (let f = 0; f < numFrames; f++) {
    let energy = 0;
    const base = f * hop;
    for (let i = base; i < base + hop; i++) {
      const s = pcm16k[i];
      energy += s * s;
    }
    db[f] = 10 * Math.log10(energy / hop + 1e-12);
  }

  const sorted = Float32Array.from(db).sort();
  const noiseFloorDb = sorted[Math.floor(numFrames * 0.1)] ?? -90;
  const speechPeakDb = sorted[Math.min(numFrames - 1, Math.floor(numFrames * 0.9))] ?? -90;
  const snrDb = Math.max(0, speechPeakDb - noiseFloorDb);
  const relativeThreshold = Math.max(noiseFloorDb + 12, -55);

  let activeFrames = 0;
  let loudFrames = 0;
  for (let f = 0; f < numFrames; f++) {
    if (db[f] > relativeThreshold) activeFrames++;
    if (db[f] > -42) loudFrames++;
  }
  const relativeSpeechSec = (activeFrames * hop) / sampleRate;
  const loudSec = (loudFrames * hop) / sampleRate;
  // When heavy noise or continuous speech raises the 10th-percentile floor, relative SNR
  // shrinks; fall back to absolute loud-frame duration so real speech is never dropped.
  const speechSec =
    relativeSpeechSec >= 0.2 ? relativeSpeechSec : speechPeakDb >= -38 ? loudSec : relativeSpeechSec;

  let tier: AudioNoiseTier;
  if (speechPeakDb < -48 || speechSec < 0.2) {
    tier = 'silence';
  } else if (snrDb >= 18) {
    tier = 'clean';
  } else if (snrDb >= 10) {
    tier = 'moderate';
  } else {
    tier = 'noisy';
  }

  return { snrDb, speechSec, noiseFloorDb, speechPeakDb, tier };
}

/**
 * Lightweight in-memory CPU noise reduction (1-pole ~85 Hz high-pass rumble filter
 * plus smooth 20 ms soft noise-floor expander). Runs only on moderate/noisy chunks
 * so clean speech pays zero denoiser overhead.
 */
export function applyLightweightDenoise(
  pcm16k: Float32Array,
  sampleRate = SAMPLE_RATE_16K
): Float32Array {
  const n = pcm16k.length;
  if (n === 0) return pcm16k;

  // 1. High-pass filter (~85 Hz) to strip low mic rumble, wind, and AC hum.
  const rc = 1 / (2 * Math.PI * 85);
  const dt = 1 / sampleRate;
  const hpAlpha = rc / (rc + dt);
  const hp = new Float32Array(n);
  let prevX = pcm16k[0];
  let prevY = 0;
  for (let i = 0; i < n; i++) {
    const x = pcm16k[i];
    const y = hpAlpha * (prevY + x - prevX);
    hp[i] = y;
    prevX = x;
    prevY = y;
  }

  // 2. Measure stationary noise floor on 20 ms frames.
  const hop = Math.round(sampleRate * 0.02);
  const numFrames = Math.floor(n / hop);
  if (numFrames < 3) return hp;

  const rmsList = new Float32Array(numFrames);
  for (let f = 0; f < numFrames; f++) {
    let e = 0;
    const base = f * hop;
    for (let i = base; i < base + hop; i++) {
      const s = hp[i];
      e += s * s;
    }
    rmsList[f] = Math.sqrt(e / hop);
  }
  const sortedRms = Float32Array.from(rmsList).sort();
  const noiseFloor = sortedRms[Math.floor(numFrames * 0.15)] ?? 0;
  const gateOpen = Math.max(noiseFloor * 2.2, 0.004);
  const gateFloor = 0.25; // attenuate noise softly (~ -12 dB) so consonants stay natural

  // 3. Apply smoothed soft-expander gain per sample.
  const out = new Float32Array(n);
  let gain = 1;
  for (let f = 0; f < numFrames; f++) {
    const r = rmsList[f];
    const targetGain =
      r >= gateOpen
        ? 1
        : r <= noiseFloor * 0.9
          ? gateFloor
          : gateFloor +
            ((r - noiseFloor * 0.9) / Math.max(1e-6, gateOpen - noiseFloor * 0.9)) *
              (1 - gateFloor);

    const base = f * hop;
    const step = (targetGain - gain) / hop;
    for (let i = 0; i < hop; i++) {
      gain += step;
      out[base + i] = hp[base + i] * gain;
    }
  }
  // Copy trailing partial frame with the current smooth gain.
  for (let i = numFrames * hop; i < n; i++) {
    out[i] = hp[i] * gain;
  }

  return out;
}

/**
 * Gates denoising behind the fast SNR estimate so clean audio goes straight to
 * TinyASR with zero denoiser work and pure silence is dropped immediately.
 */
export function prepareChunkForTinyAsr(
  pcm16k: Float32Array,
  normalizeQuiet: (samples: Float32Array) => Float32Array
): {
  skip: boolean;
  denoised: boolean;
  snr: ChunkSnrEstimate;
  pcm: Float32Array;
} {
  const snr = estimateChunkSnr(pcm16k);
  if (snr.tier === 'silence') {
    return { skip: true, denoised: false, snr, pcm: pcm16k };
  }
  if (snr.tier === 'clean') {
    return { skip: false, denoised: false, snr, pcm: normalizeQuiet(pcm16k) };
  }
  return {
    skip: false,
    denoised: true,
    snr,
    pcm: normalizeQuiet(applyLightweightDenoise(pcm16k)),
  };
}

/**
 * Splits long single-pass 16 kHz PCM audio into chunks at low-energy pause valleys
 * (never mid-word) so multiple TinyASR workers can decode chunks in parallel while
 * skipping pure-silence segments before they touch ASR.
 */
export function segmentAudioForPool(
  pcm16k: Float32Array,
  options?: {
    sampleRate?: number;
    parallelThresholdSec?: number;
    targetSec?: number;
    minSec?: number;
    maxSec?: number;
  }
): AudioPoolSegment[] {
  const sr = options?.sampleRate ?? SAMPLE_RATE_16K;
  const parallelThreshold = Math.floor((options?.parallelThresholdSec ?? 20) * sr);
  if (pcm16k.length < parallelThreshold) {
    const snr = estimateChunkSnr(pcm16k, sr);
    if (snr.tier === 'silence') return [];
    return [
      {
        index: 0,
        startSample: 0,
        endSample: pcm16k.length,
        pcm: pcm16k,
        snr,
      },
    ];
  }

  const targetSamples = Math.floor((options?.targetSec ?? 12) * sr);
  const minSamples = Math.floor((options?.minSec ?? 6) * sr);
  const maxSamples = Math.floor((options?.maxSec ?? 18) * sr);
  const winSamples = Math.floor(0.1 * sr); // 100 ms valley window
  const stepSamples = Math.floor(0.05 * sr);

  const segments: AudioPoolSegment[] = [];
  let cursor = 0;

  while (cursor < pcm16k.length) {
    const remaining = pcm16k.length - cursor;
    let end = pcm16k.length;

    if (remaining > maxSamples) {
      const searchStart = Math.min(pcm16k.length - winSamples, cursor + minSamples);
      const searchEnd = Math.min(pcm16k.length - winSamples, cursor + maxSamples);
      let bestPos = Math.min(pcm16k.length, cursor + targetSamples);
      let bestEnergy = Infinity;

      for (let pos = searchStart; pos <= searchEnd; pos += stepSamples) {
        let energy = 0;
        for (let i = pos; i < pos + winSamples; i++) {
          const s = pcm16k[i];
          energy += s * s;
        }
        // Slight preference toward target length when multiple pauses are equally quiet.
        const distPenalty =
          Math.abs(pos + winSamples / 2 - (cursor + targetSamples)) / (maxSamples * 10000);
        const score = energy + distPenalty;
        if (score < bestEnergy) {
          bestEnergy = score;
          bestPos = pos + Math.floor(winSamples / 2);
        }
      }
      end = Math.max(cursor + minSamples, Math.min(pcm16k.length, bestPos));
    }

    const slice = pcm16k.subarray(cursor, end);
    const snr = estimateChunkSnr(slice, sr);
    if (snr.tier !== 'silence') {
      segments.push({
        index: segments.length,
        startSample: cursor,
        endSample: end,
        pcm: slice,
        snr,
      });
    }
    cursor = end;
  }

  return segments;
}

/**
 * Sticky language-ID gate: avoids redundant tinylid calls on sub-second snippets
 * and stops mid-word pack hopping on confirmed English or Hinglish segments.
 * Re-checks only when no pack is confirmed, confidence is low, or a long pause
 * (>= 1.8 s) marks a potential new speaker or segment.
 */
export function shouldRunStickyLid(params: {
  autoDetectEnabled: boolean;
  lidConfirmed: boolean;
  currentPackFile: string | null;
  lastConfidence: number;
  trailingSilenceSec: number;
  speechSecAvailable: number;
}): boolean {
  if (!params.autoDetectEnabled) return false;
  if (params.speechSecAvailable < 0.4) return false;
  if (!params.lidConfirmed || !params.currentPackFile) return true;

  // Keep Hinglish / Indic-English code-switch pack sticky inside an ongoing utterance.
  if (
    params.currentPackFile === 'hi-mr-ur.tzf' &&
    params.lastConfidence >= 0.55 &&
    params.trailingSilenceSec < 2.0
  ) {
    return false;
  }

  // High-confidence locked segment: only re-check after a clear pause / speaker switch.
  if (params.lastConfidence >= 0.78 && params.trailingSilenceSec < 1.8) {
    return false;
  }

  return params.lastConfidence < 0.65 || params.trailingSilenceSec >= 1.8;
}

/**
 * Returns true only when VAD/energy heard real speech (> 0.5 s) and TinyASR returned
 * blank output, so heavier fallback rescue runs strictly on dropped chunks.
 */
export function shouldRetryBlankSpeechChunk(params: {
  rawText: string;
  speechSec: number;
  minSpeechSec?: number;
}): boolean {
  const minSpeech = params.minSpeechSec ?? 0.5;
  return params.rawText.trim().length === 0 && params.speechSec >= minSpeech;
}

/**
 * Measures trailing silence duration (in seconds) on the tail of a 16 kHz PCM stream
 * to spot segment/speaker breaks for sticky language ID.
 */
export function measureTrailingSilenceSec(
  pcm16k: Float32Array,
  sampleRate = SAMPLE_RATE_16K
): number {
  const hop = Math.round(sampleRate * 0.05); // 50 ms
  const numFrames = Math.floor(pcm16k.length / hop);
  if (numFrames <= 0) return 0;

  let silentFrames = 0;
  for (let f = numFrames - 1; f >= 0; f--) {
    let e = 0;
    const base = f * hop;
    for (let i = base; i < base + hop; i++) {
      const s = pcm16k[i];
      e += s * s;
    }
    const db = 10 * Math.log10(e / hop + 1e-12);
    if (db > -45) break;
    silentFrames++;
  }
  return (silentFrames * hop) / sampleRate;
}
