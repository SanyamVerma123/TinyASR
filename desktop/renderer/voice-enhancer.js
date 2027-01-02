// Zero-dependency real-time Voice Enhancer & Noise Remover (runs in parallel per 16 kHz chunk)
// 1) 80 Hz high-pass IIR filter (removes fan, AC hum, wind, desk rumble)
// 2) Adaptive noise-floor tracker + soft-knee noise gate (attenuates background hiss without clipping words)
// 3) Gentle Automatic Gain Control (AGC) + soft tanh limiter (keeps quiet speech crisp for TinyASR)
window.TinyFlowVoiceEnhancer = class VoiceEnhancer {
  constructor(sampleRate = 16000) {
    this.sr = sampleRate;
    const rc = 1.0 / (2.0 * Math.PI * 80.0);
    const dt = 1.0 / sampleRate;
    this.hpAlpha = rc / (rc + dt);
    this.prevIn = 0;
    this.prevOut = 0;

    this.noiseFloor = 0.008;
    this.gateGain = 1.0;
    this.agcGain = 1.6;
  }

  reset() {
    this.prevIn = 0;
    this.prevOut = 0;
    this.noiseFloor = 0.008;
    this.gateGain = 1.0;
    this.agcGain = 1.6;
  }

  process(input) {
    const out = new Float32Array(input.length);
    const hpA = this.hpAlpha;
    let prevIn = this.prevIn;
    let prevOut = this.prevOut;

    // Step 1: High-pass filter + measure chunk RMS
    let sumSq = 0;
    for (let i = 0; i < input.length; i++) {
      const x = input[i];
      const y = hpA * (prevOut + x - prevIn);
      prevIn = x;
      prevOut = y;
      out[i] = y;
      sumSq += y * y;
    }
    this.prevIn = prevIn;
    this.prevOut = prevOut;

    const rms = Math.sqrt(sumSq / Math.max(1, input.length));

    // Step 2: Adaptive noise floor (updates quickly downward, very slowly upward)
    if (rms < this.noiseFloor * 1.6) {
      this.noiseFloor = this.noiseFloor * 0.90 + rms * 0.10;
    } else {
      this.noiseFloor = Math.min(0.045, this.noiseFloor * 0.996 + rms * 0.004);
    }

    // Soft-knee noise gate target
    const thresh = Math.max(0.009, this.noiseFloor * 1.85);
    const targetGate = rms >= thresh ? 1.0 : Math.max(0.22, (rms / thresh) * (rms / thresh));
    const gateSmooth = targetGate > this.gateGain ? 0.55 : 0.16; // fast open, smooth close
    this.gateGain += (targetGate - this.gateGain) * gateSmooth;

    // Step 3: Gentle AGC when speech is present
    if (rms > thresh * 1.25) {
      const desired = Math.max(0.95, Math.min(3.8, 0.11 / Math.max(0.015, rms)));
      this.agcGain += (desired - this.agcGain) * 0.08;
    }

    const totalGain = this.gateGain * this.agcGain;
    let outSq = 0;
    for (let i = 0; i < out.length; i++) {
      const v = Math.tanh(out[i] * totalGain * 1.15) * 0.94;
      out[i] = v;
      outSq += v * v;
    }
    return {
      pcm: out,
      level: Math.min(1, Math.sqrt(outSq / Math.max(1, out.length)) * 5.2),
    };
  }
};
