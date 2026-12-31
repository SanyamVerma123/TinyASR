import test from 'node:test';
import assert from 'node:assert/strict';
import {
  applyLightweightDenoise,
  estimateChunkSnr,
  measureTrailingSilenceSec,
  prepareChunkForTinyAsr,
  segmentAudioForPool,
  shouldRetryBlankSpeechChunk,
  shouldRunStickyLid,
} from './audioPipeline';

function makeTone(
  length: number,
  amp: number,
  freqHz = 440,
  sampleRate = 16000
): Float32Array {
  const out = new Float32Array(length);
  for (let i = 0; i < length; i++) {
    out[i] = amp * Math.sin((2 * Math.PI * freqHz * i) / sampleRate);
  }
  return out;
}

function makePseudoNoise(length: number, amp: number): Float32Array {
  const out = new Float32Array(length);
  let seed = 1337;
  for (let i = 0; i < length; i++) {
    seed = (seed * 1664525 + 1013904223) >>> 0;
    out[i] = ((seed / 0xffffffff) * 2 - 1) * amp;
  }
  return out;
}

test('estimateChunkSnr classifies silence, clean speech, moderate noise, and heavy noise accurately', () => {
  const silence = new Float32Array(16000 * 2);
  assert.equal(estimateChunkSnr(silence).tier, 'silence');

  // 1s low noise floor + 1s clear speech -> clean (>= 18 dB SNR)
  const clean = new Float32Array(16000 * 2);
  clean.set(makePseudoNoise(16000, 0.002), 0);
  clean.set(makeTone(16000, 0.25), 16000);
  const cleanRes = estimateChunkSnr(clean);
  assert.equal(cleanRes.tier, 'clean');
  assert.ok(cleanRes.snrDb >= 18, `expected >=18 dB SNR, got ${cleanRes.snrDb}`);

  // Moderate background noise (~14 dB SNR)
  const moderate = makePseudoNoise(16000 * 2, 0.04);
  const speechMod = makeTone(16000, 0.2);
  for (let i = 0; i < speechMod.length; i++) moderate[16000 + i] += speechMod[i];
  const modRes = estimateChunkSnr(moderate);
  assert.equal(modRes.tier, 'moderate');

  // Heavy noise (~4 dB SNR)
  const noisy = makePseudoNoise(16000 * 2, 0.14);
  const speechNoisy = makeTone(16000, 0.14);
  for (let i = 0; i < speechNoisy.length; i++) noisy[16000 + i] += speechNoisy[i];
  const noisyRes = estimateChunkSnr(noisy);
  assert.equal(noisyRes.tier, 'noisy');
});

test('prepareChunkForTinyAsr skips denoising on clean speech and drops pure silence', () => {
  const silence = new Float32Array(16000 * 2);
  const silentPrep = prepareChunkForTinyAsr(silence, (s) => s);
  assert.equal(silentPrep.skip, true);
  assert.equal(silentPrep.denoised, false);

  const clean = new Float32Array(16000 * 2);
  clean.set(makePseudoNoise(16000, 0.001), 0);
  clean.set(makeTone(16000, 0.3), 16000);
  const cleanPrep = prepareChunkForTinyAsr(clean, (s) => s);
  assert.equal(cleanPrep.skip, false);
  assert.equal(cleanPrep.denoised, false);
  assert.equal(cleanPrep.pcm, clean);

  const moderate = makePseudoNoise(16000 * 2, 0.04);
  const tone = makeTone(16000, 0.2);
  for (let i = 0; i < tone.length; i++) moderate[16000 + i] += tone[i];
  const modPrep = prepareChunkForTinyAsr(moderate, (s) => s);
  assert.equal(modPrep.skip, false);
  assert.equal(modPrep.denoised, true);
});

test('applyLightweightDenoise attenuates low-frequency rumble and stationary noise floor', () => {
  // 1s of 35 Hz rumble + 1s of speech
  const clip = new Float32Array(16000 * 2);
  const rumble = makeTone(16000, 0.08, 35);
  const speech = makeTone(16000, 0.3, 440);
  clip.set(rumble, 0);
  clip.set(speech, 16000);

  const out = applyLightweightDenoise(clip);
  let inRumble = 0;
  let outRumble = 0;
  for (let i = 4000; i < 12000; i++) {
    inRumble += clip[i] * clip[i];
    outRumble += out[i] * out[i];
  }
  assert.ok(outRumble < inRumble * 0.25, 'expected strong rumble attenuation');

  let inSpeech = 0;
  let outSpeech = 0;
  for (let i = 20000; i < 28000; i++) {
    inSpeech += clip[i] * clip[i];
    outSpeech += out[i] * out[i];
  }
  assert.ok(outSpeech > inSpeech * 0.7, 'expected speech energy to be preserved');
});

test('segmentAudioForPool keeps short clips whole, splits long clips at pause valleys, and drops silence', () => {
  const shortSpeech = new Float32Array(16000 * 8);
  shortSpeech.set(makeTone(16000 * 6, 0.25), 16000);
  const shortSegs = segmentAudioForPool(shortSpeech);
  assert.equal(shortSegs.length, 1);
  assert.equal(shortSegs[0].startSample, 0);

  // 30s audio: [0..11s speech][11..13s silence][13..24s speech][24..30s pure silence]
  const longClip = new Float32Array(16000 * 30);
  longClip.set(makeTone(16000 * 11, 0.25), 0);
  longClip.set(makeTone(16000 * 11, 0.25), 16000 * 13);

  const segs = segmentAudioForPool(longClip, {
    parallelThresholdSec: 20,
    targetSec: 12,
    minSec: 6,
    maxSec: 18,
  });
  assert.ok(segs.length >= 2, `expected >= 2 segments, got ${segs.length}`);
  // Boundary should land inside the 11..13s silence valley, not mid-tone
  const splitSec = segs[0].endSample / 16000;
  assert.ok(
    splitSec >= 10.9 && splitSec <= 13.1,
    `expected split inside 11-13s valley, got ${splitSec}s`
  );
  // Pure trailing silence chunk (24..30s) should be dropped
  for (const seg of segs) {
    assert.notEqual(seg.snr.tier, 'silence');
  }
});

test('shouldRunStickyLid avoids sub-second spam and keeps Hinglish/English packs sticky mid-segment', () => {
  assert.equal(
    shouldRunStickyLid({
      autoDetectEnabled: true,
      lidConfirmed: false,
      currentPackFile: null,
      lastConfidence: 0,
      trailingSilenceSec: 0,
      speechSecAvailable: 0.2,
    }),
    false
  );

  // Confirmed Hinglish stays sticky mid-utterance
  assert.equal(
    shouldRunStickyLid({
      autoDetectEnabled: true,
      lidConfirmed: true,
      currentPackFile: 'hi-mr-ur.tzf',
      lastConfidence: 0.62,
      trailingSilenceSec: 0.3,
      speechSecAvailable: 2.0,
    }),
    false
  );

  // High-confidence English stays sticky mid-utterance
  assert.equal(
    shouldRunStickyLid({
      autoDetectEnabled: true,
      lidConfirmed: true,
      currentPackFile: 'en-ru-uk.tzf',
      lastConfidence: 0.88,
      trailingSilenceSec: 0.4,
      speechSecAvailable: 3.0,
    }),
    false
  );

  // Long pause (new segment / speaker) re-opens LID check
  assert.equal(
    shouldRunStickyLid({
      autoDetectEnabled: true,
      lidConfirmed: true,
      currentPackFile: 'en-ru-uk.tzf',
      lastConfidence: 0.88,
      trailingSilenceSec: 2.2,
      speechSecAvailable: 3.0,
    }),
    true
  );
});

test('shouldRetryBlankSpeechChunk only triggers when VAD heard >= 0.5s speech and ASR returned blank', () => {
  assert.equal(shouldRetryBlankSpeechChunk({ rawText: '', speechSec: 0.8 }), true);
  assert.equal(shouldRetryBlankSpeechChunk({ rawText: '   ', speechSec: 0.5 }), true);
  assert.equal(shouldRetryBlankSpeechChunk({ rawText: '', speechSec: 0.3 }), false);
  assert.equal(shouldRetryBlankSpeechChunk({ rawText: 'hello world', speechSec: 2.0 }), false);
});

test('measureTrailingSilenceSec returns accurate silence tail length', () => {
  const clip = new Float32Array(16000 * 3);
  clip.set(makeTone(16000, 0.25), 0); // 1s speech followed by 2s silence
  const tail = measureTrailingSilenceSec(clip);
  assert.ok(tail >= 1.9 && tail <= 2.1, `expected ~2.0s trailing silence, got ${tail}`);
});
