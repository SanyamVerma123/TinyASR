import React, { useEffect, useState } from 'react';
import { Check, Download, HardDrive, Trash2 } from 'lucide-react';
import type { AiRefinementModel, AppPreferences, SpeechModel } from '../types/tinyflow';
import { TINYASR_CORE_MODULES, TINYASR_HF_BASE_URL } from '../utils/storage';
import {
  deleteCachedTinyAsrAsset,
  listCachedTinyAsrAssets,
  tinyAsrWebEngine,
  type TinyAsrProgressEvent,
} from '../utils/tinyAsrWebEngine';

interface ModelsScreenProps {
  preferences: AppPreferences;
  speechModels: SpeechModel[];
  refinementModels: AiRefinementModel[];
  onUpdatePreferences: (patch: Partial<AppPreferences>) => void;
}

const THREAD_OPTIONS = [
  { value: 2, label: '2 Threads (Battery)' },
  { value: 4, label: '4 Threads (Balanced)' },
  { value: 0, label: 'Auto (WASM / SIMD)' },
];

export const ModelsScreen: React.FC<ModelsScreenProps> = ({
  preferences,
  speechModels,
  refinementModels,
  onUpdatePreferences,
}) => {
  const [downloadingPackId, setDownloadingPackId] = useState<string | null>(null);
  const [downloadProgress, setDownloadProgress] = useState<TinyAsrProgressEvent | null>(null);
  const [downloadError, setDownloadError] = useState<string | null>(null);
  const [cachedAssets, setCachedAssets] = useState<string[]>([]);
  const [preparingCore, setPreparingCore] = useState(false);

  const refreshCachedAssets = async () => {
    const assets = await listCachedTinyAsrAssets();
    setCachedAssets(assets);
    const cachedPackIds = speechModels
      .filter((m) => assets.includes(m.packFilename.replace(/\.gz$/i, '')))
      .map((m) => m.id);
    if (
      cachedPackIds.length !== preferences.downloadedTinyAsrPacks.length ||
      cachedPackIds.some((id) => !preferences.downloadedTinyAsrPacks.includes(id))
    ) {
      onUpdatePreferences({ downloadedTinyAsrPacks: cachedPackIds });
    }
  };

  useEffect(() => {
    void refreshCachedAssets();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const handleInstallPack = async (modelId: string) => {
    if (downloadingPackId) return;
    setDownloadingPackId(modelId);
    setDownloadError(null);
    setDownloadProgress({ phase: 'downloading', label: 'Connecting to HuggingFace…', percent: 0 });
    try {
      await tinyAsrWebEngine.ensurePackDownloadedAndLoaded(modelId, (ev) => {
        setDownloadProgress(ev);
      });
      await refreshCachedAssets();
      const nextPacks = Array.from(new Set([...preferences.downloadedTinyAsrPacks, modelId]));
      onUpdatePreferences({
        downloadedTinyAsrPacks: nextPacks,
        activeSpeechModelId: modelId,
      });
    } catch (err) {
      setDownloadError(
        err instanceof Error ? err.message : 'Unable to download TinyASR pack from HuggingFace.'
      );
    } finally {
      setDownloadingPackId(null);
      setDownloadProgress(null);
    }
  };

  const handlePrepareCore = async () => {
    if (preparingCore || downloadingPackId) return;
    setPreparingCore(true);
    setDownloadError(null);
    try {
      await tinyAsrWebEngine.ensureInitialized({
        useLid: true,
        usePar: preferences.tinyAsrParEnabled,
        onProgress: (ev) => setDownloadProgress(ev),
      });
      await refreshCachedAssets();
    } catch (err) {
      setDownloadError(
        err instanceof Error ? err.message : 'Unable to initialize TinyASR WASM core.'
      );
    } finally {
      setPreparingCore(false);
      setDownloadProgress(null);
    }
  };

  const handleRemovePack = async (model: SpeechModel) => {
    await deleteCachedTinyAsrAsset(model.packFilename);
    await refreshCachedAssets();
    const remaining = preferences.downloadedTinyAsrPacks.filter((id) => id !== model.id);
    const nextActive =
      preferences.activeSpeechModelId === model.id
        ? (remaining[0] ?? speechModels[0].id)
        : preferences.activeSpeechModelId;
    onUpdatePreferences({
      downloadedTinyAsrPacks: remaining,
      activeSpeechModelId: nextActive,
    });
  };

  return (
    <div className="space-y-6">
      <header>
        <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-slate-900">
          Models
        </h1>
        <p className="text-sm text-slate-600 mt-1">
          TinyASR WebAssembly runs inside your browser with HuggingFace models cached for offline testing, paired exclusively with the local refiner.
        </p>
      </header>

      {downloadProgress ? (
        <div
          role="status"
          className="glass-card rounded-2xl p-4 border border-sky-200/80 bg-sky-50/70 space-y-2"
        >
          <div className="flex items-center justify-between gap-3 text-xs font-medium text-sky-900">
            <span>{downloadProgress.label}</span>
            {downloadProgress.loadedBytes !== undefined && downloadProgress.totalBytes ? (
              <span className="font-mono-tabular">
                {(downloadProgress.loadedBytes / 1e6).toFixed(1)} /{' '}
                {(downloadProgress.totalBytes / 1e6).toFixed(1)} MB (
                {downloadProgress.percent ?? 0}%)
              </span>
            ) : null}
          </div>
          <div className="h-2 rounded-full bg-white/80 overflow-hidden">
            <div
              className="h-full bg-sky-600 transition-all duration-150"
              style={{ width: `${downloadProgress.percent ?? 35}%` }}
            />
          </div>
        </div>
      ) : null}

      {downloadError ? (
        <div
          role="alert"
          className="glass-card rounded-2xl p-4 border border-amber-200 bg-amber-50/85 text-xs text-amber-900"
        >
          {downloadError}
        </div>
      ) : null}

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
        {/* Left Column: TinyASR HuggingFace Language Packs & Core Pipeline */}
        <div className="lg:col-span-7 space-y-6">
          <section className="glass-card rounded-3xl p-5 sm:p-6">
            <div className="flex items-start justify-between gap-4 mb-4">
              <div>
                <h2 className="font-display text-base font-semibold text-slate-900">
                  TinyASR HuggingFace Packs (Browser WASM)
                </h2>
                <p className="text-xs text-slate-500 mt-0.5">
                  Source:{' '}
                  <a
                    href={TINYASR_HF_BASE_URL}
                    target="_blank"
                    rel="noreferrer"
                    className="font-mono-tabular text-sky-700 hover:underline"
                  >
                    TelegramMessenger/TinyASR/models
                  </a>
                </p>
              </div>
              <span className="text-xs font-mono-tabular text-sky-700 whitespace-nowrap">
                {preferences.downloadedTinyAsrPacks.length} cached offline
              </span>
            </div>

            <div className="space-y-3" role="radiogroup" aria-label="TinyASR Language Packs">
              {speechModels.map((model) => {
                const extractedName = model.packFilename.replace(/\.gz$/i, '');
                const isCached =
                  cachedAssets.includes(extractedName) ||
                  preferences.downloadedTinyAsrPacks.includes(model.id);
                const selected = preferences.activeSpeechModelId === model.id;
                const isDownloading = downloadingPackId === model.id;

                return (
                  <div
                    key={model.id}
                    className={`p-4 rounded-2xl transition-all duration-150 ${
                      selected
                        ? 'bg-white shadow-sm ring-1 ring-sky-500/40'
                        : 'bg-white/45 hover:bg-white/80'
                    }`}
                  >
                    <div className="flex items-start justify-between gap-3">
                      <button
                        type="button"
                        role="radio"
                        aria-checked={selected}
                        onClick={() => onUpdatePreferences({ activeSpeechModelId: model.id })}
                        className="flex-1 text-left focus-visible:outline-2 focus-visible:outline-sky-600"
                      >
                        <div className="flex items-center gap-2 flex-wrap">
                          <p className="text-sm font-semibold text-slate-900">{model.name}</p>
                          {isCached ? (
                            <span className="inline-flex items-center gap-1 text-[11px] font-medium text-teal-700">
                              <HardDrive className="w-3 h-3" />
                              Cached Offline
                            </span>
                          ) : null}
                        </div>
                        <p className="text-xs text-slate-500 mt-0.5 font-mono-tabular">
                          {model.runtime} · {model.sizeLabel} · {model.ramLabel} ·{' '}
                          {model.languages}
                        </p>
                        <p className="text-xs text-slate-400 mt-0.5 font-mono-tabular">
                          {model.packFilename}
                        </p>
                      </button>

                      <div className="flex items-center gap-2 shrink-0">
                        {isCached ? (
                          <>
                            <button
                              type="button"
                              onClick={() =>
                                onUpdatePreferences({ activeSpeechModelId: model.id })
                              }
                              aria-label={`Select ${model.name}`}
                              className={`px-3 py-1.5 rounded-xl text-xs font-medium min-h-[36px] inline-flex items-center gap-1.5 whitespace-nowrap ${
                                selected
                                  ? 'bg-sky-600 text-white'
                                  : 'bg-white/85 text-slate-700 hover:bg-white'
                              }`}
                            >
                              {selected ? (
                                <>
                                  <Check className="w-3.5 h-3.5" />
                                  <span>Active</span>
                                </>
                              ) : (
                                <span>Use</span>
                              )}
                            </button>
                            <button
                              type="button"
                              onClick={() => void handleRemovePack(model)}
                              aria-label={`Remove ${model.name} from browser cache`}
                              className="p-2 rounded-xl text-slate-400 hover:text-rose-700 hover:bg-white/80 min-h-[36px] min-w-[36px] flex items-center justify-center"
                            >
                              <Trash2 className="w-3.5 h-3.5" />
                            </button>
                          </>
                        ) : (
                          <button
                            type="button"
                            onClick={() => void handleInstallPack(model.id)}
                            disabled={Boolean(downloadingPackId)}
                            aria-label={`Download ${model.name}`}
                            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/90 hover:bg-white text-sky-700 text-xs font-medium min-h-[36px] whitespace-nowrap shadow-xs disabled:opacity-60"
                          >
                            <Download className="w-3.5 h-3.5" />
                            <span>{isDownloading ? 'Downloading…' : 'Load in Browser'}</span>
                          </button>
                        )}
                      </div>
                    </div>

                    <p className="text-xs text-slate-600 mt-2 leading-relaxed">
                      {model.description}
                    </p>
                  </div>
                );
              })}
            </div>
          </section>

          {/* TinyASR Pipeline Modules */}
          <section className="glass-card rounded-3xl p-5 sm:p-6 space-y-4">
            <div className="flex items-start justify-between gap-3">
              <div>
                <h2 className="font-display text-base font-semibold text-slate-900">
                  TinyASR Core Modules &amp; Auto-Detect
                </h2>
                <p className="text-xs text-slate-500 mt-0.5">
                  Cached inside browser CacheStorage so TinyASR runs completely offline after loading.
                </p>
              </div>
              <button
                type="button"
                onClick={() => void handlePrepareCore()}
                disabled={preparingCore || Boolean(downloadingPackId)}
                className="px-3 py-1.5 rounded-xl bg-white/90 hover:bg-white text-sky-700 text-xs font-medium min-h-[36px] whitespace-nowrap shadow-xs disabled:opacity-60"
              >
                {preparingCore ? 'Preparing…' : 'Preload Core Engine'}
              </button>
            </div>

            <div className="space-y-3">
              <div className="flex items-center justify-between gap-4">
                <div>
                  <p className="text-sm font-medium text-slate-900">
                    Auto-Download Detected Languages
                  </p>
                  <p className="text-xs text-slate-500 mt-0.5">
                    Always active — even when a preferred language is already downloaded, speaking another language fetches its <span className="font-mono-tabular">.tzf.gz</span> pack automatically while online.
                  </p>
                </div>
                <span className="text-xs font-medium text-sky-700 whitespace-nowrap shrink-0">
                  Always On
                </span>
              </div>

              {TINYASR_CORE_MODULES.map((mod) => {
                const isLidLocked = mod.id === 'tinylid';
                const modCached = cachedAssets.includes(mod.extractedName);
                const checked =
                  mod.id === 'silero-vad'
                    ? preferences.tinyAsrVadEnabled
                    : mod.id === 'tinylid'
                      ? true
                      : preferences.tinyAsrParEnabled;
                const onToggle = () => {
                  if (isLidLocked) return;
                  if (mod.id === 'silero-vad') {
                    onUpdatePreferences({ tinyAsrVadEnabled: !preferences.tinyAsrVadEnabled });
                  } else {
                    onUpdatePreferences({ tinyAsrParEnabled: !preferences.tinyAsrParEnabled });
                  }
                };
                return (
                  <div
                    key={mod.id}
                    className="flex items-center justify-between gap-4 pt-3 border-t border-slate-900/6"
                  >
                    <div>
                      <p className="text-sm font-medium text-slate-900">
                        {mod.name}{' '}
                        <span className="font-mono-tabular text-xs font-normal text-slate-500">
                          · {mod.filename} · {mod.sizeLabel}
                        </span>
                        {modCached ? (
                          <span className="ml-2 text-[11px] font-medium text-teal-700">
                            · Cached
                          </span>
                        ) : null}
                      </p>
                      <p className="text-xs text-slate-500 mt-0.5">{mod.role}</p>
                    </div>
                    {isLidLocked ? (
                      <span className="text-xs font-medium text-sky-700 whitespace-nowrap">
                        Always On
                      </span>
                    ) : (
                      <button
                        type="button"
                        role="switch"
                        aria-checked={checked}
                        aria-label={`Toggle ${mod.name}`}
                        onClick={onToggle}
                        className={`relative w-12 h-7 rounded-full transition-colors shrink-0 ${
                          checked ? 'bg-sky-600' : 'bg-slate-300'
                        }`}
                      >
                        <span
                          className={`block w-5 h-5 rounded-full bg-white shadow-sm transition-transform ${
                            checked ? 'translate-x-6' : 'translate-x-1'
                          }`}
                        />
                      </button>
                    )}
                  </div>
                );
              })}

              <div className="flex items-center justify-between gap-4 pt-3 border-t border-slate-900/6">
                <div>
                  <label htmlFor="tinyasr-threads" className="text-sm font-medium text-slate-800">
                    CPU Inference Threads
                  </label>
                  <p className="text-xs text-slate-500">
                    Configures TinyASR WASM worker parallelism when cross-origin isolation is active.
                  </p>
                </div>
                <select
                  id="tinyasr-threads"
                  value={preferences.tinyAsrThreads}
                  onChange={(e) => onUpdatePreferences({ tinyAsrThreads: Number(e.target.value) })}
                  className="px-3.5 py-2 rounded-xl bg-white/85 text-sm text-slate-900 border border-slate-200/70 min-h-[40px] focus-visible:outline-2 focus-visible:outline-sky-600"
                >
                  {THREAD_OPTIONS.map((opt) => (
                    <option key={opt.value} value={opt.value}>
                      {opt.label}
                    </option>
                  ))}
                </select>
              </div>
            </div>
          </section>
        </div>

        {/* Right Column: Offline Local Refiner & Formatting Preferences */}
        <div className="lg:col-span-5 space-y-6">
          <section className="glass-card rounded-3xl p-5 sm:p-6">
            <h2 className="font-display text-base font-semibold text-slate-900">
              Offline Local Refiner
            </h2>
            <p className="text-xs text-slate-500 mt-0.5 mb-4">
              Gemini cloud auto-correction is disabled. TinyASR transcripts are formatted strictly offline on this device.
            </p>

            <div className="space-y-3" role="radiogroup" aria-label="Local Refinement Engine">
              {refinementModels.map((model) => {
                const selected = preferences.activeRefinementModelId === model.id;
                return (
                  <button
                    key={model.id}
                    type="button"
                    role="radio"
                    aria-checked={selected}
                    onClick={() =>
                      onUpdatePreferences({ activeRefinementModelId: model.id })
                    }
                    className={`w-full text-left p-4 rounded-2xl transition-all duration-150 focus-visible:outline-2 focus-visible:outline-sky-600 ${
                      selected
                        ? 'bg-white shadow-sm ring-1 ring-sky-500/40'
                        : 'bg-white/45 hover:bg-white/80'
                    }`}
                  >
                    <div className="flex items-start justify-between gap-3">
                      <div>
                        <p className="text-sm font-semibold text-slate-900">{model.name}</p>
                        <p className="text-xs text-slate-500 mt-0.5 font-mono-tabular">
                          {model.provider} · {model.latencyLabel}
                        </p>
                      </div>
                      <span
                        className={`w-6 h-6 rounded-full flex items-center justify-center shrink-0 ${
                          selected
                            ? 'bg-sky-600 text-white'
                            : 'bg-slate-900/5 text-transparent'
                        }`}
                      >
                        <Check className="w-3.5 h-3.5" />
                      </span>
                    </div>
                    <p className="text-xs text-slate-600 mt-2 leading-relaxed">
                      {model.description}
                    </p>
                  </button>
                );
              })}
            </div>
          </section>

          <section className="glass-card rounded-3xl p-5 sm:p-6 space-y-4">
            <h2 className="font-display text-base font-semibold text-slate-900">
              Formatting Preferences
            </h2>

            <div className="flex items-center justify-between gap-4">
              <div>
                <p className="text-sm font-medium text-slate-800">Auto-Punctuation</p>
                <p className="text-xs text-slate-500">
                  Apply TinyASR native punctuation &amp; sentence capitalization.
                </p>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={preferences.autoPunctuation}
                aria-label="Toggle Auto-Punctuation"
                onClick={() =>
                  onUpdatePreferences({ autoPunctuation: !preferences.autoPunctuation })
                }
                className={`relative w-12 h-7 rounded-full transition-colors shrink-0 ${
                  preferences.autoPunctuation ? 'bg-sky-600' : 'bg-slate-300'
                }`}
              >
                <span
                  className={`block w-5 h-5 rounded-full bg-white shadow-sm transition-transform ${
                    preferences.autoPunctuation ? 'translate-x-6' : 'translate-x-1'
                  }`}
                />
              </button>
            </div>

            <div className="flex items-center justify-between gap-4 pt-3 border-t border-slate-900/6">
              <div>
                <p className="text-sm font-medium text-slate-800">Smart Formatting</p>
                <p className="text-xs text-slate-500">
                  Resolve spoken self-corrections and structure points, bullets, and emails locally.
                </p>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={preferences.smartFormatting}
                aria-label="Toggle Smart Formatting"
                onClick={() =>
                  onUpdatePreferences({ smartFormatting: !preferences.smartFormatting })
                }
                className={`relative w-12 h-7 rounded-full transition-colors shrink-0 ${
                  preferences.smartFormatting ? 'bg-sky-600' : 'bg-slate-300'
                }`}
              >
                <span
                  className={`block w-5 h-5 rounded-full bg-white shadow-sm transition-transform ${
                    preferences.smartFormatting ? 'translate-x-6' : 'translate-x-1'
                  }`}
                />
              </button>
            </div>
          </section>
        </div>
      </div>
    </div>
  );
};
