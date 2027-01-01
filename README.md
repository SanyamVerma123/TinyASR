# TinyFlow

Fast, private, on-device voice dictation for Android — inspired by Wispr Flow's invisible floating UX, redesigned with a **Dark Obsidian + Electric Cyan / Soft Indigo** glassmorphic UI and powered by **Telegram's open-source [TinyASR v10](https://github.com/dkaraush/tinyasr)** engine.

## Features

- **Real on-device TinyASR v10 engine (Rust → `libtinyasr.a` → JNI)** compiled for `arm64-v8a` with 16 KB page alignment
- **Glassmorphic Floating Flow Pill** (`SYSTEM_ALERT_WINDOW`):
  - Snaps to left/right screen edges with adjustable opacity (`40%–100%`)
  - Expands into a live Cyan→Indigo reactive waveform bar while listening
  - Sweeping Cyan→Indigo→Violet animated border while polishing/formatting
  - Auto-hides over password/sensitive fields and inserts formatted text right at your cursor via Accessibility Service
- **Full Telegram TinyASR Catalog (`models.json`)**:
  - 75 languages with quick presets (English, Hindi, Marathi, Urdu, Spanish, French, German)
  - Automatic `silero-vad`, `tinylid` (spoken language auto-detect), and `tinypar` (paragraph splitting) helpers
  - Atomic gzipped downloads straight from `TelegramMessenger/TinyASR` on Hugging Face
- **Smart Formatting & Library**:
  - Styles: `Clean`, `Email`, `Bullet`, `Raw`
  - Filler removal, spoken self-corrections, numbered/bullet list detection, math & grammar cleanup
  - **Dictionary** (context biasing + misspelling auto-replace) and **Snippets** (spoken trigger expansions)
  - Searchable local transcript history (Room)

## Getting the APK

Every push to `main` builds the APK automatically via GitHub Actions:
1. Open the **Releases** tab to download `TinyFlow-arm64.apk`, or
2. Download `TinyFlow-arm64-apk` from the latest **Actions** workflow run.

## Permissions Required

- **Microphone** — live 16 kHz audio capture for on-device TinyASR
- **Display over other apps** — floating Flow Pill overlay
- **Accessibility Service** — detects focused text fields and inserts formatted text at your cursor
- **Notifications** — keeps the foreground dictation service active
