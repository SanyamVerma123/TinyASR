import React, { useCallback, useEffect, useRef, useState } from 'react';
import type {
  AppPreferences,
  AppTab,
  BubblePhase,
  DictationEntry,
  DockEdge,
  LibrarySnippet,
  LibraryStyle,
  VocabularyTerm,
} from './types/tinyflow';
import {
  applySnippetsAndVocabulary,
  canDeliverDictationText,
  clampTransparency,
  countWords,
  formatDictationLocally,
  isEditableInputDescriptor,
  resolveDictationDeliveryAction,
  shouldShowFloatingBubble,
  type DictationCommitStage,
} from './utils/dictationEngine';
import {
  loadHistory,
  loadPreferences,
  loadSnippets,
  loadStyles,
  loadVocabulary,
  REFINEMENT_MODELS,
  saveHistory,
  savePreferences,
  saveSnippets,
  saveStyles,
  saveVocabulary,
  SPEECH_MODELS,
} from './utils/storage';
import {
  listCachedTinyAsrAssets,
  tinyAsrWebEngine,
  type TinyAsrProgressEvent,
  type TinyAsrResult,
} from './utils/tinyAsrWebEngine';
import { NavigationChrome } from './components/NavigationChrome';
import { FloatingBarScreen } from './components/FloatingBarScreen';
import { ModelsScreen } from './components/ModelsScreen';
import { HistoryScreen } from './components/HistoryScreen';
import { LibraryScreen } from './components/LibraryScreen';
import { LiveFloatingBubbleOverlay } from './components/FloatingBubbleOverlay';
import { LotusIcon } from './components/LotusIcon';

async function copyTextToClipboard(text: string): Promise<boolean> {
  if (!text) return false;
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      // Fall back to execCommand copy below if Clipboard API is restricted
    }
  }
  if (typeof document !== 'undefined') {
    const prevActive = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const helper = document.createElement('textarea');
    helper.value = text;
    helper.setAttribute('readonly', 'true');
    helper.style.position = 'fixed';
    helper.style.top = '-9999px';
    helper.style.left = '-9999px';
    helper.style.opacity = '0';
    document.body.appendChild(helper);
    try {
      helper.select();
      const copied = document.execCommand('copy');
      return copied;
    } catch {
      return false;
    } finally {
      document.body.removeChild(helper);
      prevActive?.focus?.({ preventScroll: true });
    }
  }
  return false;
}

function isEditableDomElement(el: Element | null): el is HTMLElement {
  if (!(el instanceof HTMLElement)) return false;
  const inputEl = el as HTMLInputElement | HTMLTextAreaElement;
  return isEditableInputDescriptor({
    tagName: el.tagName,
    inputType: 'type' in inputEl ? inputEl.type : undefined,
    isContentEditable: el.isContentEditable,
    readOnly: 'readOnly' in inputEl ? inputEl.readOnly : false,
    disabled: 'disabled' in inputEl ? inputEl.disabled : false,
  });
}

export default function App() {
  const [activeTab, setActiveTab] = useState<AppTab>('floating');
  const [preferences, setPreferences] = useState<AppPreferences>(() => loadPreferences());
  const [history, setHistory] = useState<DictationEntry[]>(() => loadHistory());
  const [snippets, setSnippets] = useState<LibrarySnippet[]>(() => loadSnippets());
  const [styles, setStyles] = useState<LibraryStyle[]>(() => loadStyles());
  const [vocabulary, setVocabulary] = useState<VocabularyTerm[]>(() => loadVocabulary());

  const [bubblePhase, setBubblePhase] = useState<BubblePhase>('collapsed');
  const [isStartingMic, setIsStartingMic] = useState(false);
  const [elapsedSec, setElapsedSec] = useState(0);
  const [isCursorActive, setIsCursorActive] = useState(false);
  const [dictationNotice, setDictationNotice] = useState<string | null>(null);
  const [liveTranscript, setLiveTranscript] = useState('');
  const [tinyAsrProgress, setTinyAsrProgress] = useState<TinyAsrProgressEvent | null>(null);
  const [commitStage, setCommitStage] = useState<DictationCommitStage | null>(null);
  const [lastRecordingWavUrl, setLastRecordingWavUrl] = useState<string | null>(null);

  const listeningSessionRef = useRef(0);
  const isStartingMicRef = useRef(false);
  const timerRef = useRef<number | null>(null);
  const elapsedRef = useRef(0);
  const activeEditableRef = useRef<HTMLElement | null>(null);
  const isCursorActiveRef = useRef(false);

  useEffect(() => {
    savePreferences(preferences);
  }, [preferences]);

  useEffect(() => {
    saveHistory(history);
  }, [history]);

  useEffect(() => {
    saveSnippets(snippets);
  }, [snippets]);

  useEffect(() => {
    saveStyles(styles);
  }, [styles]);

  useEffect(() => {
    saveVocabulary(vocabulary);
  }, [vocabulary]);

  // Sync downloadedTinyAsrPacks with real browser CacheStorage on startup and warm cached models
  useEffect(() => {
    void listCachedTinyAsrAssets().then((assets) => {
      const cachedIds = SPEECH_MODELS.filter((m) =>
        assets.includes(m.packFilename.replace(/\.gz$/i, ''))
      ).map((m) => m.id);
      setPreferences((prev) => {
        if (
          cachedIds.length === prev.downloadedTinyAsrPacks.length &&
          cachedIds.every((id) => prev.downloadedTinyAsrPacks.includes(id))
        ) {
          return prev;
        }
        return { ...prev, downloadedTinyAsrPacks: cachedIds };
      });
      void tinyAsrWebEngine.warmupIfCached(preferences.activeSpeechModelId);
    });
  }, []);

  useEffect(() => {
    const syncCursorFromActiveElement = () => {
      const active = document.activeElement;
      if (active instanceof Element && active.closest('[data-tinyflow-bubble="true"]')) {
        return;
      }
      if (isEditableDomElement(active)) {
        activeEditableRef.current = active;
        isCursorActiveRef.current = true;
        setIsCursorActive(true);
      } else {
        activeEditableRef.current = null;
        isCursorActiveRef.current = false;
        setIsCursorActive(false);
      }
    };

    const handleFocusIn = (e: FocusEvent) => {
      const target = e.target as Element | null;
      if (target && target.closest('[data-tinyflow-bubble="true"]')) {
        return;
      }
      if (isEditableDomElement(target)) {
        activeEditableRef.current = target;
        isCursorActiveRef.current = true;
        setIsCursorActive(true);
      } else {
        activeEditableRef.current = null;
        isCursorActiveRef.current = false;
        setIsCursorActive(false);
      }
    };

    const handleFocusOut = (e: FocusEvent) => {
      const next = e.relatedTarget as Element | null;
      if (next && next.closest('[data-tinyflow-bubble="true"]')) {
        return;
      }
      window.setTimeout(syncCursorFromActiveElement, 0);
    };

    syncCursorFromActiveElement();
    document.addEventListener('focusin', handleFocusIn);
    document.addEventListener('focusout', handleFocusOut);
    return () => {
      document.removeEventListener('focusin', handleFocusIn);
      document.removeEventListener('focusout', handleFocusOut);
    };
  }, []);

  useEffect(() => {
    return () => {
      if (timerRef.current !== null) window.clearInterval(timerRef.current);
      if (tinyAsrWebEngine.isActiveListening()) {
        tinyAsrWebEngine.cancelListening();
      }
    };
  }, []);

  const updatePreferences = useCallback((patch: Partial<AppPreferences>) => {
    setPreferences((prev) => ({
      ...prev,
      ...patch,
      bubbleTransparency:
        patch.bubbleTransparency !== undefined
          ? clampTransparency(patch.bubbleTransparency)
          : prev.bubbleTransparency,
    }));
  }, []);

  const syncCachedPacks = useCallback(async () => {
    const assets = await listCachedTinyAsrAssets();
    const cachedIds = SPEECH_MODELS.filter((m) =>
      assets.includes(m.packFilename.replace(/\.gz$/i, ''))
    ).map((m) => m.id);
    updatePreferences({ downloadedTinyAsrPacks: cachedIds });
  }, [updatePreferences]);

  const deliverFinalTranscript = useCallback(
    async (asrResult: TinyAsrResult) => {
      if (asrResult.recordingWavUrl) {
        setLastRecordingWavUrl(asrResult.recordingWavUrl);
      }

      const rawSpoken = asrResult.rawText.trim();
      if (!rawSpoken) {
        setDictationNotice(
          'No speech detected by TinyASR. Speak clearly into your mic or check audio volume.'
        );
        return;
      }

      // Transition strictly to refining before any paste or clipboard delivery happens.
      setCommitStage('refining');
      setTinyAsrProgress({
        phase: 'transcribing',
        filename: asrResult.packFilename,
        detectedLang: asrResult.detectedLang,
        label: 'Refining locally before pasting…',
        percent: 100,
      });

      const activeStyle =
        styles.find((s) => s.id === preferences.activeStyleId) ?? styles[0];
      const activeRefiner =
        REFINEMENT_MODELS.find((m) => m.id === preferences.activeRefinementModelId) ??
        REFINEMENT_MODELS[0];

      // Strictly offline Local Refiner (Gemini cloud auto-correction is disabled)
      const refinedText =
        activeRefiner.id === 'local-verbatim-tinyasr'
          ? applySnippetsAndVocabulary(rawSpoken, snippets, vocabulary)
          : formatDictationLocally({
              rawText: rawSpoken,
              styleName: activeStyle?.name ?? 'Clean Notes',
              autoPunctuation: preferences.autoPunctuation,
              smartFormatting: preferences.smartFormatting,
              splitParagraphs: preferences.tinyAsrParEnabled,
              snippets,
              vocabulary,
            });

      const readyStage: DictationCommitStage = 'refined';
      setCommitStage(readyStage);
      if (!canDeliverDictationText(readyStage)) {
        return;
      }

      if (asrResult.packId && asrResult.autoDownloaded) {
        updatePreferences({ activeSpeechModelId: asrResult.packId });
      }

      const modelLabel =
        activeRefiner.id === 'local-verbatim-tinyasr'
          ? `TinyASR WASM (${asrResult.detectedLangName}) · Raw`
          : `TinyASR WASM (${asrResult.detectedLangName}) + Local Refiner`;

      const newEntry: DictationEntry = {
        id: `dict-${Date.now()}`,
        createdAt: new Date().toISOString(),
        durationSec: Math.max(1, asrResult.durationSec),
        rawText: rawSpoken,
        refinedText,
        styleName: activeStyle?.name ?? 'Clean Notes',
        modelName: modelLabel,
        wordCount: countWords(refinedText),
      };

      setHistory((prev) => [newEntry, ...prev]);

      // Paste/insert strictly once right after refining completes (or copy if blurred).
      const target = activeEditableRef.current;
      const hasActiveWritingTarget = Boolean(
        target &&
          target.isConnected &&
          isCursorActiveRef.current &&
          isEditableDomElement(target) &&
          (document.activeElement === target ||
            Boolean(document.activeElement?.closest('[data-tinyflow-bubble="true"]')))
      );
      const deliveryAction = resolveDictationDeliveryAction({ hasActiveWritingTarget });

      if (deliveryAction === 'insert_at_cursor' && target) {
        if (target instanceof HTMLTextAreaElement || target instanceof HTMLInputElement) {
          const start = target.selectionStart ?? target.value.length;
          const end = target.selectionEnd ?? target.value.length;
          const before = target.value.slice(0, start);
          const after = target.value.slice(end);
          const needsLeadingSpace = before.length > 0 && !/\s$/.test(before);
          const needsTrailingSpace = after.length > 0 && !/^\s/.test(after);
          const inserted = `${needsLeadingSpace ? ' ' : ''}${refinedText}${needsTrailingSpace ? ' ' : ''}`;
          const nextValue = `${before}${inserted}${after}`;

          const prototype =
            target instanceof HTMLTextAreaElement
              ? HTMLTextAreaElement.prototype
              : HTMLInputElement.prototype;
          const nativeSetter = Object.getOwnPropertyDescriptor(prototype, 'value')?.set;
          if (nativeSetter) {
            nativeSetter.call(target, nextValue);
          } else {
            target.value = nextValue;
          }
          target.dispatchEvent(new Event('input', { bubbles: true }));
          const nextCaret = before.length + inserted.length;
          try {
            target.setSelectionRange(nextCaret, nextCaret);
          } catch {
            // Some input types do not support setSelectionRange
          }
        } else if (target.isContentEditable) {
          const currentText = target.textContent ?? '';
          const sep = currentText.length > 0 && !/\s$/.test(currentText) ? ' ' : '';
          target.textContent = `${currentText}${sep}${refinedText}`;
          target.dispatchEvent(new Event('input', { bubbles: true }));
        }
      } else {
        const copied = await copyTextToClipboard(refinedText);
        const prefix = asrResult.autoDownloaded
          ? `Detected ${asrResult.detectedLangName} & downloaded ${asrResult.packFilename}. `
          : '';
        setDictationNotice(
          copied
            ? `${prefix}No writing field active — copied dictation to clipboard.`
            : `${prefix}No writing field active — saved to History (clipboard blocked by browser).`
        );
      }
      if (
        deliveryAction === 'insert_at_cursor' &&
        target &&
        asrResult.autoDownloaded
      ) {
        setDictationNotice(
          `Detected ${asrResult.detectedLangName} — downloaded ${asrResult.packFilename} for offline use.`
        );
      }
    },
    [preferences, snippets, styles, updatePreferences, vocabulary]
  );

  const startListening = useCallback(async () => {
    if (isStartingMicRef.current) return;
    isStartingMicRef.current = true;
    setIsStartingMic(true);
    setDictationNotice(null);
    setLiveTranscript('');
    setCommitStage(null);
    setBubblePhase('collapsed');
    setElapsedSec(0);
    elapsedRef.current = 0;
    const sessionId = ++listeningSessionRef.current;

    if (!navigator.mediaDevices?.getUserMedia) {
      isStartingMicRef.current = false;
      setIsStartingMic(false);
      setBubblePhase('collapsed');
      setDictationNotice('Microphone recording is unavailable in this browser.');
      return;
    }

    try {
      await tinyAsrWebEngine.startLiveListening({
        activeSpeechModelId: preferences.activeSpeechModelId,
        autoDownload: true,
        useLid: true,
        usePar: preferences.tinyAsrParEnabled,
        onProgress: (ev) => {
          if (listeningSessionRef.current === sessionId) {
            setTinyAsrProgress(ev);
          }
        },
        onTranscriptUpdate: (update) => {
          if (listeningSessionRef.current === sessionId) {
            setLiveTranscript(update.rawText);
          }
        },
      });

      if (listeningSessionRef.current !== sessionId) {
        tinyAsrWebEngine.cancelListening();
        return;
      }

      isStartingMicRef.current = false;
      setIsStartingMic(false);
      setTinyAsrProgress(null);
      setCommitStage('recording');
      setBubblePhase('listening');
      await syncCachedPacks();

      if (timerRef.current !== null) window.clearInterval(timerRef.current);
      timerRef.current = window.setInterval(() => {
        elapsedRef.current += 1;
        setElapsedSec(elapsedRef.current);
      }, 1000);
    } catch (err) {
      if (listeningSessionRef.current !== sessionId) return;
      if (timerRef.current !== null) {
        window.clearInterval(timerRef.current);
        timerRef.current = null;
      }
      isStartingMicRef.current = false;
      setIsStartingMic(false);
      setTinyAsrProgress(null);
      setCommitStage(null);
      setBubblePhase('collapsed');
      const errName = err instanceof DOMException ? err.name : '';
      if (errName === 'NotAllowedError' || errName === 'PermissionDeniedError') {
        setDictationNotice('Microphone access is blocked. Allow microphone permission to dictate.');
      } else if (errName === 'NotFoundError' || errName === 'DevicesNotFoundError') {
        setDictationNotice('No microphone detected. Connect a microphone or test an audio clip.');
      } else {
        setDictationNotice(
          err instanceof Error
            ? err.message
            : 'Unable to start TinyASR WASM. Check model cache or microphone permissions.'
        );
      }
    }
  }, [preferences, syncCachedPacks]);

  const stopAndProcess = useCallback(async () => {
    listeningSessionRef.current += 1;
    if (timerRef.current !== null) {
      window.clearInterval(timerRef.current);
      timerRef.current = null;
    }

    setCommitStage('transcribing');
    setBubblePhase('processing');
    try {
      const asrResult = await tinyAsrWebEngine.stopLiveListening();
      await syncCachedPacks();
      await deliverFinalTranscript(asrResult);
    } catch (err) {
      setDictationNotice(
        err instanceof Error ? err.message : 'TinyASR failed while finalizing audio.'
      );
    } finally {
      setTinyAsrProgress(null);
      setLiveTranscript('');
      setCommitStage(null);
      setElapsedSec(0);
      setBubblePhase('collapsed');
    }
  }, [deliverFinalTranscript, syncCachedPacks]);

  const handleTestAudioFile = useCallback(
    async (file: File) => {
      if (bubblePhase !== 'collapsed' || isStartingMicRef.current) return;
      setDictationNotice(null);
      setLiveTranscript('');
      setCommitStage('transcribing');
      setBubblePhase('processing');

      try {
        const asrResult = await tinyAsrWebEngine.transcribeAudioFile(file, {
          activeSpeechModelId: preferences.activeSpeechModelId,
          autoDownload: true,
          useLid: true,
          usePar: preferences.tinyAsrParEnabled,
          onTranscriptUpdate: (update) => setLiveTranscript(update.rawText),
          onProgress: (ev) => setTinyAsrProgress(ev),
        });
        await syncCachedPacks();
        await deliverFinalTranscript(asrResult);
      } catch (err) {
        setDictationNotice(
          err instanceof Error
            ? err.message
            : 'Unable to transcribe audio file with TinyASR WASM.'
        );
      } finally {
        setTinyAsrProgress(null);
        setLiveTranscript('');
        setCommitStage(null);
        setElapsedSec(0);
        setBubblePhase('collapsed');
      }
    },
    [bubblePhase, deliverFinalTranscript, preferences, syncCachedPacks]
  );

  const handleTapBubble = useCallback(() => {
    if (isStartingMicRef.current) return;
    if (bubblePhase === 'collapsed') {
      void startListening();
    } else if (bubblePhase === 'listening') {
      void stopAndProcess();
    }
  }, [bubblePhase, startListening, stopAndProcess]);

  const handleCommitPosition = useCallback(
    (edge: DockEdge, yRatio: number) => {
      updatePreferences({ dockEdge: edge, bubbleYRatio: yRatio });
    },
    [updatePreferences]
  );

  const activeSpeechModel =
    SPEECH_MODELS.find((m) => m.id === preferences.activeSpeechModelId) ?? SPEECH_MODELS[0];
  const hasAnyCachedPack = preferences.downloadedTinyAsrPacks.length > 0;
  const isActiveModelCached = preferences.downloadedTinyAsrPacks.includes(activeSpeechModel.id);
  const activeEngineLabel = hasAnyCachedPack
    ? `TinyASR WASM (${activeSpeechModel.languages}${
        isActiveModelCached ? ' · Offline Ready' : ''
      } · Always Auto-Detect) + Local Refiner`
    : 'TinyASR Always Auto-Detect (downloads spoken language on first use) + Local Refiner';

  const processingLabel = 'TinyASR refining…';

  const isLiveBubbleVisible = shouldShowFloatingBubble({
    overlayEnabled: preferences.overlayEnabled,
    onlyShowOnTextCursor: preferences.onlyShowOnTextCursor,
    isCursorActive,
    bubblePhase,
  });

  return (
    <div className="min-h-screen tinyflow-mesh-bg text-slate-900">
      {/* Mobile Compact Header */}
      <header className="lg:hidden sticky top-0 z-30 glass-nav px-4 py-3 flex items-center justify-between">
        <div className="flex items-center gap-2.5">
          <div className="w-8 h-8 rounded-xl bg-white shadow-xs flex items-center justify-center text-sky-600">
            <LotusIcon className="w-5 h-5" strokeWidth={2.5} />
          </div>
          <span className="font-display text-base font-semibold tracking-tight text-slate-900">
            TinyFlow
          </span>
        </div>
        <span className="text-xs text-slate-500 font-mono-tabular">
          {preferences.dockEdge === 'right' ? 'Right Edge' : 'Left Edge'} ·{' '}
          {preferences.bubbleTransparency}%
        </span>
      </header>

      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 pt-5 pb-28 lg:py-5 flex gap-6 items-start">
        <NavigationChrome
          activeTab={activeTab}
          onSelectTab={setActiveTab}
          historyCount={history.length}
        />

        <main className="flex-1 min-w-0">
          {activeTab === 'floating' ? (
            <FloatingBarScreen
              preferences={preferences}
              bubblePhase={bubblePhase}
              isStartingMic={isStartingMic}
              processingLabel={processingLabel}
              elapsedSec={elapsedSec}
              activeEngineLabel={activeEngineLabel}
              isCursorActive={isCursorActive}
              liveTranscript={liveTranscript}
              commitStage={commitStage}
              lastRecordingWavUrl={lastRecordingWavUrl}
              tinyAsrProgress={tinyAsrProgress}
              styles={styles}
              latestEntry={history[0]}
              onChangeTransparency={(val) =>
                updatePreferences({ bubbleTransparency: val })
              }
              onChangeDockEdge={(edge) => updatePreferences({ dockEdge: edge })}
              onToggleOverlay={(enabled) =>
                updatePreferences({ overlayEnabled: enabled })
              }
              onToggleCursorOnly={(enabled) =>
                updatePreferences({ onlyShowOnTextCursor: enabled })
              }
              onSelectStyle={(styleId) =>
                updatePreferences({ activeStyleId: styleId })
              }
              onTapBubble={handleTapBubble}
              onTestAudioFile={(file) => void handleTestAudioFile(file)}
              onOpenHistory={() => setActiveTab('history')}
            />
          ) : null}

          {activeTab === 'models' ? (
            <ModelsScreen
              preferences={preferences}
              speechModels={SPEECH_MODELS}
              refinementModels={REFINEMENT_MODELS}
              onUpdatePreferences={updatePreferences}
            />
          ) : null}

          {activeTab === 'history' ? (
            <HistoryScreen
              entries={history}
              styles={styles}
              onDeleteEntry={(id) =>
                setHistory((prev) => prev.filter((item) => item.id !== id))
              }
              onUpdateEntry={(id, nextText) =>
                setHistory((prev) =>
                  prev.map((item) =>
                    item.id === id
                      ? { ...item, refinedText: nextText, wordCount: countWords(nextText) }
                      : item
                  )
                )
              }
              onClearAll={() => setHistory([])}
            />
          ) : null}

          {activeTab === 'library' ? (
            <LibraryScreen
              snippets={snippets}
              styles={styles}
              vocabulary={vocabulary}
              onAddSnippet={(trigger, expansion) =>
                setSnippets((prev) => [
                  { id: `snip-${Date.now()}`, trigger, expansion, enabled: true },
                  ...prev,
                ])
              }
              onUpdateSnippet={(id, trigger, expansion) =>
                setSnippets((prev) =>
                  prev.map((item) =>
                    item.id === id ? { ...item, trigger, expansion } : item
                  )
                )
              }
              onToggleSnippet={(id) =>
                setSnippets((prev) =>
                  prev.map((item) =>
                    item.id === id ? { ...item, enabled: !item.enabled } : item
                  )
                )
              }
              onDeleteSnippet={(id) =>
                setSnippets((prev) => prev.filter((item) => item.id !== id))
              }
              onAddStyle={(name, instruction) =>
                setStyles((prev) => [
                  ...prev,
                  { id: `style-${Date.now()}`, name, instruction },
                ])
              }
              onUpdateStyle={(id, name, instruction) =>
                setStyles((prev) =>
                  prev.map((item) =>
                    item.id === id ? { ...item, name, instruction } : item
                  )
                )
              }
              onDeleteStyle={(id) =>
                setStyles((prev) => prev.filter((item) => item.id !== id))
              }
              onAddVocabulary={(term, phoneticHint) =>
                setVocabulary((prev) => [
                  { id: `voc-${Date.now()}`, term, phoneticHint },
                  ...prev,
                ])
              }
              onUpdateVocabulary={(id, term, phoneticHint) =>
                setVocabulary((prev) =>
                  prev.map((item) =>
                    item.id === id ? { ...item, term, phoneticHint } : item
                  )
                )
              }
              onDeleteVocabulary={(id) =>
                setVocabulary((prev) => prev.filter((item) => item.id !== id))
              }
            />
          ) : null}
        </main>
      </div>

      {dictationNotice ? (
        <div
          role="status"
          data-testid="dictation-notice"
          onMouseDown={(e) => e.preventDefault()}
          className={`fixed bottom-20 lg:bottom-6 left-1/2 -translate-x-1/2 z-40 max-w-md w-[calc(100%-2rem)] rounded-2xl px-4 py-3 flex items-center justify-between gap-3 text-xs shadow-lg backdrop-blur-xl border ${
            dictationNotice.toLowerCase().includes('copied') ||
            dictationNotice.toLowerCase().includes('downloaded')
              ? 'bg-teal-50/95 border-teal-200 text-teal-900'
              : 'bg-amber-50/95 border-amber-200 text-amber-900'
          }`}
        >
          <span className="leading-snug">{dictationNotice}</span>
          <button
            type="button"
            onClick={() => setDictationNotice(null)}
            className={`font-medium px-2 py-1 rounded-lg shrink-0 ${
              dictationNotice.toLowerCase().includes('copied') ||
              dictationNotice.toLowerCase().includes('downloaded')
                ? 'text-teal-800 hover:bg-teal-100/70'
                : 'text-amber-800 hover:bg-amber-100/70'
            }`}
          >
            Dismiss
          </button>
        </div>
      ) : null}

      <LiveFloatingBubbleOverlay
        visible={isLiveBubbleVisible}
        phase={bubblePhase}
        starting={isStartingMic}
        processingLabel={processingLabel}
        transparency={preferences.bubbleTransparency}
        dockEdge={preferences.dockEdge}
        yRatio={preferences.bubbleYRatio}
        elapsedSec={elapsedSec}
        onTapBubble={handleTapBubble}
        onCommitPosition={handleCommitPosition}
      />
    </div>
  );
}
