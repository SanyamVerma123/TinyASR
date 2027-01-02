// Transparent, ASR-safe real-time Voice Enhancer for TinyFlow Desktop.
// Keeps neural ASR (Silero VAD + TinyASR) happy with clean, LINEAR speech:
// 1) Gentle 80 Hz 1st-order high-pass IIR filter (removes AC hum, fan rumble, desk bumps).
// 2) Zero nonlinear tanh distortion and zero consonant-eating noise gate!
// 3) Mild peak-safe linear boost only if input is extremely quiet.
window.TinyFlowVoiceEnhancer = class VoiceEnhancer {
  constructor(sampleRate = 16000) {
    this.sr = sampleRate;
    const rc = 1.0 / (2.0 * Math.PI * 80.0);
    const dt = 1.0 / sampleRate;
    this.hpAlpha = rc / (rc + dt);
    this.prevIn = 0;
    this.prevOut = 0;
    this.rmsSmooth = 0.02;
  }

  reset() {
    this.prevIn = 0;
    this.prevOut = 0;
    this.rmsSmooth = 0.02;
  }

  process(input) {
    const out = new Float32Array(input.length);
    const hpA = this.hpAlpha;
    let prevIn = this.prevIn;
    let prevOut = this.prevOut;

    let sumSq = 0;
    let peak = 0;
    for (let i = 0; i < input.length; i++) {
      const x = input[i];
      const y = hpA * (prevOut + x - prevIn);
      prevIn = x;
      prevOut = y;
      out[i] = y;
      sumSq += y * y;
      const ay = y < 0 ? -y : y;
      if (ay > peak) peak = ay;
    }
    this.prevIn = prevIn;
    this.prevOut = prevOut;

    const rms = Math.sqrt(sumSq / Math.max(1, input.length));
    this.rmsSmooth = this.rmsSmooth * 0.92 + rms * 0.08;

    // Gentle linear makeup gain only if mic signal is very quiet (never clips or distorts)
    let gain = 1.0;
    if (this.rmsSmooth > 0.002 && this.rmsSmooth < 0.05) {
      gain = Math.min(1.8, 0.055 / this.rmsSmooth);
      if (peak * gain > 0.95) gain = 0.95 / Math.max(0.001, peak);
    }

    if (gain !== 1.0) {
      for (let i = 0; i < out.length; i++) {
        const v = out[i] * gain;
        out[i] = v > 0.98 ? 0.98 : v < -0.98 ? -0.98 : v;
      }
    }

    return {
      pcm: out,
      level: Math.min(1, rms * 8.5),
    };
  }
};
