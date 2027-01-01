# TinyFlow

Fast, private, on-device voice dictation for Android — redesigned with a **Dark Obsidian + Electric Cyan / Soft Indigo** glassmorphic UI and powered by **Telegram's open-source [TinyASR v10](https://github.com/dkaraush/tinyasr)** engine.

## Features

- **Play Protect Friendly (Zero Accessibility / Overlay permissions)**: Uses only `INTERNET`, `RECORD_AUDIO`, and `VIBRATE` plus a built-in **TinyFlow Voice Keyboard (`InputMethodService`)** so it never reads your screen and installs cleanly.
- **Real on-device TinyASR v10 engine (Rust → `libtinyasr.a` → JNI)** compiled for `arm64-v8a` with 16 KB page alignment.
- **TinyFlow Voice Keyboard**:
  - Switch in one tap from any app (`🌐` keyboard button)
  - Live Cyan→Indigo reactive waveform pill while listening
  - Sweeping Cyan→Indigo→Violet border while formatting (`Polishing…`)
  - Inserts formatted text straight at your cursor via `InputConnection.commitText()`
  - On-keyboard **Language** (`AUTO / EN / HI …`) & **Style** (`Clean / Email / Bullet / Raw`) toggles
- **Full Telegram TinyASR Catalog (`models.json`)** — 75 languages, quick presets, `silero-vad`, `tinylid` auto-detect, and `tinypar` paragraph splitting.
- **Smart Formatting & Library** — filler removal, self-corrections, list/email formatting, Dictionary biasing/replacements, Snippets, and searchable local history.

## Getting the APK

Download `TinyFlow-arm64.apk` from the latest **Releases** page on GitHub.
