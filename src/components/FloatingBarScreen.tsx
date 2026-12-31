import React, { useRef, useState } from 'react';
import { Check, Copy, Eye, EyeOff, FileAudio, PanelLeft, PanelRight } from 'lucide-react';
import type {
  AppPreferences,
  BubblePhase,
  DictationEntry,
  DockEdge,
  LibraryStyle,
} from '../types/tinyflow';
import { EDGE_INSET_PX, type DictationCommitStage } from '../utils/dictationEngine';
import type { TinyAsrProgressEvent } from '../utils/tinyAsrWebEngine';
import { FrostedGlassBubbleButton } from './FloatingBubbleOverlay';

interface FloatingBarScreenProps {
  preferences: AppPreferences;
  bubblePhase: BubblePhase;
  isStartingMic: boolean;
  processingLabel: string;
  elapsedSec: number;
  activeEngineLabel: string;
  isCursorActive: boolean;
  liveTranscript: string;
  commitStage: DictationCommitStage | null;
  lastRecordingWavUrl: string | null;
  tinyAsrProgress: TinyAsrProgressEvent | null;
  styles: LibraryStyle[];
  latestEntry: DictationEntry | undefined;
  onChangeTransparency: (value: number) => void;
  onChangeDockEdge: (edge: DockEdge) => void;
  onToggleOverlay: (enabled: boolean) => void;
  onToggleCursorOnly: (enabled: boolean) => void;
  onSelectStyle: (styleId: string) => void;
  onTapBubble: () => void;
  onTestAudioFile: (file: File) => void;
  onOpenHistory: () => void;
}

export const FloatingBarScreen: React.FC<FloatingBarScreenProps> = ({
  preferences,
  bubblePhase,
  isStartingMic,
  processingLabel,
  elapsedSec,
  activeEngineLabel,
  isCursorActive,
  liveTranscript,
  commitStage,
  lastRecordingWavUrl,
  tinyAsrProgress,
  styles,
  latestEntry,
  onChangeTransparency,
  onChangeDockEdge,
  onToggleOverlay,
  onToggleCursorOnly,
  onSelectStyle,
  onTapBubble,
  onTestAudioFile,
  onOpenHistory,
}) => {
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [previewNote, setPreviewNote] = useState('');
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const handleCopyLatest = async () => {
    if (!latestEntry) return;
    try {
      await navigator.clipboard.writeText(latestEntry.refinedText);
    } catch {
      // Clipboard fallback in headless environments
    }
    setCopiedId(latestEntry.id);
    window.setTimeout(() => setCopiedId(null), 1600);
  };

  return (
    <div className="space-y-6">
      <header className="flex flex-col sm:flex-row sm:items-end sm:justify-between gap-3">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-slate-900">
            Floating Bar
          </h1>
          <p className="text-sm text-slate-600 mt-1">
            In-browser TinyASR WebAssembly with HuggingFace packs &amp; offline local refining. Tap the orb to speak or test with an audio clip.
          </p>
        </div>

        <button
          type="button"
          onClick={() => onToggleOverlay(!preferences.overlayEnabled)}
          className="inline-flex items-center gap-2 self-start sm:self-auto px-4 py-2.5 rounded-2xl text-sm font-medium glass-card text-slate-800 hover:bg-white transition-colors min-h-[44px] whitespace-nowrap shrink-0 focus-visible:outline-2 focus-visible:outline-sky-600"
        >
          {preferences.overlayEnabled ? (
            <>
              <Eye className="w-4 h-4 text-sky-700" />
              <span>
                {preferences.onlyShowOnTextCursor
                  ? isCursorActive
                    ? 'Floating Ball Visible'
                    : 'Floating Ball: On Cursor'
                  : 'Floating Overlay Active'}
              </span>
            </>
          ) : (
            <>
              <EyeOff className="w-4 h-4 text-slate-500" />
              <span>Show Floating Overlay</span>
            </>
          )}
        </button>
      </header>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
        {/* Left / Primary Column: Interactive Floating Bar Preview + Bubble Transparency Slider */}
        <section
          aria-label="Floating Bar Preview and Transparency"
          className="lg:col-span-7 glass-card rounded-3xl p-5 sm:p-6"
        >
          <div className="flex flex-col sm:flex-row sm:items-center sm:justify-between gap-3 mb-4">
            <div>
              <h2 className="font-display text-base font-semibold text-slate-900">
                Interactive Preview
              </h2>
              <p className="text-xs text-slate-500 mt-0.5">
                {activeEngineLabel} · {preferences.dockEdge === 'right' ? 'Right Edge' : 'Left Edge'}
              </p>
            </div>
            <div className="flex items-center gap-1 p-1 rounded-xl bg-slate-900/5 self-start sm:self-auto">
              <button
                type="button"
                onClick={() => onChangeDockEdge('left')}
                aria-pressed={preferences.dockEdge === 'left'}
                className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium min-h-[36px] whitespace-nowrap transition-colors ${
                  preferences.dockEdge === 'left'
                    ? 'bg-white text-slate-900 shadow-sm'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                <PanelLeft className="w-3.5 h-3.5" />
                <span>Left Edge</span>
              </button>
              <button
                type="button"
                onClick={() => onChangeDockEdge('right')}
                aria-pressed={preferences.dockEdge === 'right'}
                className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium min-h-[36px] whitespace-nowrap transition-colors ${
                  preferences.dockEdge === 'right'
                    ? 'bg-white text-slate-900 shadow-sm'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                <PanelRight className="w-3.5 h-3.5" />
                <span>Right Edge</span>
              </button>
            </div>
          </div>

          {tinyAsrProgress ? (
            <div
              role="status"
              data-testid="tinyasr-progress-banner"
              className="mb-3 rounded-2xl bg-sky-50/85 border border-sky-200/80 px-3.5 py-2.5 space-y-1.5"
            >
              <div className="flex items-center justify-between gap-2 text-[11px] font-medium text-sky-900">
                <span>{tinyAsrProgress.label}</span>
                {tinyAsrProgress.percent !== undefined ? (
                  <span className="font-mono-tabular">{tinyAsrProgress.percent}%</span>
                ) : null}
              </div>
              <div className="h-1.5 rounded-full bg-white/80 overflow-hidden">
                <div
                  className="h-full bg-sky-600 transition-all duration-150"
                  style={{ width: `${tinyAsrProgress.percent ?? 35}%` }}
                />
              </div>
            </div>
          ) : null}

          {/* Preview Stage */}
          <div className="relative mx-auto w-full max-w-[340px] h-64 rounded-3xl overflow-hidden tinyflow-mesh-bg border border-white/80 shadow-inner flex flex-col justify-between p-4">
            <div className="space-y-1.5">
              <label
                htmlFor="preview-cursor-target"
                className="block text-[11px] font-medium text-slate-600"
              >
                {liveTranscript && bubblePhase !== 'collapsed'
                  ? commitStage === 'refining'
                    ? `Refining locally: ${liveTranscript}`
                    : commitStage === 'transcribing'
                      ? `Finishing saved audio: ${liveTranscript}`
                      : `TinyASR live: ${liveTranscript}`
                  : isCursorActive
                    ? 'Cursor active — live floating ball visible'
                    : 'Tap below to place cursor & show floating ball'}
              </label>
              <textarea
                id="preview-cursor-target"
                data-testid="preview-cursor-target"
                aria-label="Dictation cursor target"
                rows={3}
                value={previewNote}
                onChange={(e) => setPreviewNote(e.target.value)}
                placeholder="Click here to open cursor…"
                className="w-full rounded-2xl bg-white/75 px-3 py-2 text-xs leading-snug text-slate-800 placeholder:text-slate-400 border border-white/90 focus:outline-2 focus:outline-sky-500 resize-none shadow-xs"
              />
            </div>

            {/* Preview Edge-Anchored VoiceInput */}
            <div
              data-tinyflow-bubble="true"
              onMouseDown={(e) => e.preventDefault()}
              style={{
                position: 'absolute',
                top: '68%',
                ...(preferences.dockEdge === 'left'
                  ? { left: `${EDGE_INSET_PX}px` }
                  : { right: `${EDGE_INSET_PX}px` }),
                transform: 'translateY(-50%)',
                transition: 'left 180ms cubic-bezier(0.16, 1, 0.3, 1), right 180ms cubic-bezier(0.16, 1, 0.3, 1)',
              }}
            >
              <FrostedGlassBubbleButton
                testId="preview-floating-bubble"
                phase={bubblePhase}
                starting={isStartingMic}
                processingLabel={processingLabel}
                transparency={preferences.bubbleTransparency}
                dockEdge={preferences.dockEdge}
                elapsedSec={elapsedSec}
                onTap={onTapBubble}
                ariaLabel={
                  isStartingMic
                    ? 'Opening microphone'
                    : bubblePhase === 'collapsed'
                      ? 'Tap preview orb to start dictation'
                      : bubblePhase === 'listening'
                        ? 'Tap preview pill to finish dictation'
                        : processingLabel
                }
              />
            </div>

            <div className="flex items-center justify-between gap-2 text-[11px] text-slate-500 pt-2">
              <span>
                {isStartingMic
                  ? 'Opening microphone…'
                  : bubblePhase === 'collapsed'
                    ? 'Tap orb to dictate'
                    : bubblePhase === 'listening'
                      ? isCursorActive
                        ? 'Saving full audio · Tap to stop & refine'
                        : 'Saving full audio · Will copy after refine'
                      : commitStage === 'transcribing'
                        ? 'Finishing transcription…'
                        : 'Refining before paste…'}
              </span>
              <div className="flex items-center gap-2">
                <input
                  ref={fileInputRef}
                  type="file"
                  accept="audio/*,video/*"
                  data-testid="offline-audio-file-input"
                  className="hidden"
                  onChange={(e) => {
                    const picked = e.target.files?.[0];
                    if (picked) {
                      onTestAudioFile(picked);
                      e.target.value = '';
                    }
                  }}
                />
                <button
                  type="button"
                  data-testid="test-audio-file-btn"
                  disabled={bubblePhase !== 'collapsed' || isStartingMic}
                  onClick={() => fileInputRef.current?.click()}
                  onMouseDown={(e) => e.preventDefault()}
                  className="inline-flex items-center gap-1 px-2.5 py-1 rounded-xl bg-white/80 hover:bg-white text-sky-700 font-medium shadow-xs disabled:opacity-50"
                >
                  <FileAudio className="w-3 h-3" />
                  <span>Test audio clip</span>
                </button>
              </div>
            </div>
          </div>

          {/* Persisted Bubble Transparency Slider (0%-75%, default 20%) right beneath Floating Bar preview */}
          <div className="mt-6 pt-5 border-t border-slate-900/6">
            <div className="flex items-center justify-between gap-4 mb-2.5">
              <label
                htmlFor="bubble-transparency-slider"
                className="text-sm font-medium text-slate-900"
              >
                Bubble Transparency
              </label>
              <span
                data-testid="transparency-value"
                className="font-mono-tabular text-sm font-semibold text-sky-700"
              >
                {preferences.bubbleTransparency}%
              </span>
            </div>
            <input
              id="bubble-transparency-slider"
              type="range"
              min={0}
              max={75}
              step={1}
              value={preferences.bubbleTransparency}
              onChange={(e) => onChangeTransparency(Number(e.target.value))}
              style={{
                background: `linear-gradient(90deg, #0284C7 ${(preferences.bubbleTransparency / 75) * 100}%, rgba(148, 163, 184, 0.28) ${(preferences.bubbleTransparency / 75) * 100}%)`,
              }}
              className="tinyflow-slider w-full"
            />
            <div className="flex items-center justify-between text-xs text-slate-500 mt-1.5">
              <span>0% Frosted</span>
              <span>Default 20%</span>
              <span>75% Sheer</span>
            </div>

            <div className="mt-5 pt-4 border-t border-slate-900/6 flex items-center justify-between gap-4">
              <div>
                <p className="text-sm font-medium text-slate-900">
                  Show Only When Typing
                </p>
                <p className="text-xs text-slate-500 mt-0.5">
                  Shows the floating ball only when the keyboard cursor is active, and hides it otherwise.
                </p>
              </div>
              <button
                type="button"
                role="switch"
                data-testid="cursor-only-toggle"
                aria-label="Show floating ball only when typing"
                aria-checked={preferences.onlyShowOnTextCursor}
                onClick={() => onToggleCursorOnly(!preferences.onlyShowOnTextCursor)}
                className={`relative inline-flex h-7 w-12 shrink-0 items-center rounded-full transition-colors cursor-pointer ${
                  preferences.onlyShowOnTextCursor ? 'bg-sky-600' : 'bg-slate-300'
                }`}
              >
                <span
                  className={`inline-block h-5 w-5 transform rounded-full bg-white shadow-sm transition-transform ${
                    preferences.onlyShowOnTextCursor ? 'translate-x-6' : 'translate-x-1'
                  }`}
                />
              </button>
            </div>
          </div>
        </section>

        {/* Right Column: Refinement Style + Latest Captured Dictation */}
        <div className="lg:col-span-5 space-y-6">
          <section className="glass-card rounded-3xl p-5 sm:p-6">
            <h2 className="font-display text-base font-semibold text-slate-900">
              Active Dictation Style
            </h2>
            <p className="text-xs text-slate-500 mt-0.5 mb-4">
              Formatted 100% locally offline when TinyASR finishes transcribing.
            </p>
            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-1 gap-2">
              {styles.map((style) => {
                const selected = preferences.activeStyleId === style.id;
                return (
                  <button
                    key={style.id}
                    type="button"
                    onClick={() => onSelectStyle(style.id)}
                    aria-pressed={selected}
                    className={`w-full text-left px-4 py-3 rounded-2xl transition-all duration-150 min-h-[44px] focus-visible:outline-2 focus-visible:outline-sky-600 ${
                      selected
                        ? 'bg-white shadow-sm ring-1 ring-sky-500/35'
                        : 'bg-white/45 hover:bg-white/75'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-sm font-medium text-slate-900">
                        {style.name}
                      </span>
                      {selected ? (
                        <span className="text-xs font-medium text-sky-700">Active</span>
                      ) : null}
                    </div>
                    <p className="text-xs text-slate-500 mt-0.5 line-clamp-2">
                      {style.instruction}
                    </p>
                  </button>
                );
              })}
            </div>
          </section>

          <section className="glass-card rounded-3xl p-5 sm:p-6">
            <div className="flex items-center justify-between gap-2 mb-3">
              <h2 className="font-display text-base font-semibold text-slate-900">
                Latest Capture
              </h2>
              <button
                type="button"
                onClick={onOpenHistory}
                className="text-xs font-medium text-sky-700 hover:text-sky-800 hover:underline min-h-[36px] px-1 whitespace-nowrap"
              >
                View all history
              </button>
            </div>

            {latestEntry ? (
              <div>
                <p className="text-sm text-slate-800 leading-relaxed whitespace-pre-line">
                  {latestEntry.refinedText}
                </p>
                {lastRecordingWavUrl ? (
                  <div className="mt-3 pt-2.5 border-t border-slate-900/6">
                    <p className="text-[11px] font-medium text-slate-500 mb-1.5">
                      Saved full recording
                    </p>
                    <audio
                      controls
                      preload="metadata"
                      data-testid="saved-recording-audio"
                      src={lastRecordingWavUrl}
                      className="w-full h-8"
                    />
                  </div>
                ) : null}
                <div className="flex items-center justify-between gap-3 mt-4 pt-3 border-t border-slate-900/6">
                  <span className="text-xs text-slate-500 font-mono-tabular">
                    {latestEntry.styleName} · {latestEntry.wordCount} words
                  </span>
                  <button
                    type="button"
                    onClick={handleCopyLatest}
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-white text-xs font-medium text-slate-800 shadow-xs min-h-[36px] whitespace-nowrap"
                  >
                    {copiedId === latestEntry.id ? (
                      <>
                        <Check className="w-3.5 h-3.5 text-teal-700" />
                        <span>Copied</span>
                      </>
                    ) : (
                      <>
                        <Copy className="w-3.5 h-3.5 text-slate-600" />
                        <span>Copy</span>
                      </>
                    )}
                  </button>
                </div>
              </div>
            ) : (
              <p className="text-sm text-slate-500">
                No dictations yet. Tap the floating orb to capture your first voice note.
              </p>
            )}
          </section>
        </div>
      </div>
    </div>
  );
};
