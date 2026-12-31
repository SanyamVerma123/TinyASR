import type {
  AiRefinementModel,
  AppPreferences,
  DictationEntry,
  LibrarySnippet,
  LibraryStyle,
  SpeechModel,
  VocabularyTerm,
} from '../types/tinyflow';
import { clampTransparency, DEFAULT_TRANSPARENCY } from './dictationEngine';

const STORAGE_KEYS = {
  preferences: 'tinyflow.preferences.v3',
  history: 'tinyflow.history.v1',
  snippets: 'tinyflow.snippets.v1',
  styles: 'tinyflow.styles.v1',
  vocabulary: 'tinyflow.vocabulary.v1',
} as const;

export const TINYASR_HF_BASE_URL =
  'https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/';

export const TINYASR_CORE_MODULES = [
  {
    id: 'silero-vad',
    filename: 'silero_vad.onnx.gz',
    extractedName: 'silero_vad.onnx',
    name: 'Silero VAD Frontend',
    sizeLabel: '1.8 MiB',
    mb: 1.9,
    role: 'Required voice activity & end-of-turn detector',
  },
  {
    id: 'tinylid',
    filename: 'tinylid.bin.gz',
    extractedName: 'tinylid.bin',
    name: 'tinylid Spoken Language Auto-Detect',
    sizeLabel: '3.7 MiB',
    mb: 3.9,
    role: 'Detects 60+ languages on device and loads the matching HuggingFace pack',
  },
  {
    id: 'tinypar',
    filename: 'tinypar.tpar.gz',
    extractedName: 'tinypar.tpar',
    name: 'tinypar Paragraph Splitter',
    sizeLabel: '700 KB',
    mb: 0.7,
    role: 'Automatic paragraph & line-break segmentation',
  },
] as const;

export const SPEECH_MODELS: SpeechModel[] = [
  {
    id: 'tinyasr-en-ru-uk',
    engine: 'TinyASR',
    packFilename: 'en-ru-uk.tzf.gz',
    name: 'TinyASR · English / Russian / Ukrainian',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '33.4 MiB',
    mb: 33.4,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'EN · RU · UK',
    isoCodes: ['en', 'ru', 'uk'],
    description:
      'Multilingual Zipformer pack with built-in punctuation and streaming partial results.',
    downloadUrl: `${TINYASR_HF_BASE_URL}en-ru-uk.tzf.gz`,
  },
  {
    id: 'tinyasr-en-es-it-pt',
    engine: 'TinyASR',
    packFilename: 'en-es-it-pt.tzf.gz',
    name: 'TinyASR · Spanish / Italian / Portuguese',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '32.2 MiB',
    mb: 32.2,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'ES · IT · PT',
    isoCodes: ['es', 'it', 'pt'],
    description:
      'Spanish, Italian, and Portuguese pack with English inline code-switching from HuggingFace.',
    downloadUrl: `${TINYASR_HF_BASE_URL}en-es-it-pt.tzf.gz`,
  },
  {
    id: 'tinyasr-fr-de',
    engine: 'TinyASR',
    packFilename: 'fr-de.tzf.gz',
    name: 'TinyASR · French / German',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '32.3 MiB',
    mb: 32.3,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'FR · DE',
    isoCodes: ['fr', 'de'],
    description:
      'Dedicated French and German Zipformer pack downloaded from HuggingFace when detected.',
    downloadUrl: `${TINYASR_HF_BASE_URL}fr-de.tzf.gz`,
  },
  {
    id: 'tinyasr-hi-mr-ur',
    engine: 'TinyASR',
    packFilename: 'hi-mr-ur.tzf.gz',
    name: 'TinyASR · Hindi / Marathi / Urdu',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '31.8 MiB',
    mb: 31.8,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'HI · MR · UR',
    isoCodes: ['hi', 'hi-Deva', 'mr', 'mr-Deva', 'ur'],
    description:
      'Hindi, Marathi, and Urdu Zipformer pack with inline English support.',
    downloadUrl: `${TINYASR_HF_BASE_URL}hi-mr-ur.tzf.gz`,
  },
  {
    id: 'tinyasr-ar',
    engine: 'TinyASR',
    packFilename: 'ar.tzf.gz',
    name: 'TinyASR · Arabic (Standard + 11 Dialects)',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '31.3 MiB',
    mb: 31.3,
    ramLabel: '45 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'AR',
    isoCodes: [
      'ar',
      'ar-EG',
      'ar-Levantine',
      'ar-Gulf',
      'ar-IQ',
      'ar-MA',
      'ar-DZ',
      'ar-TN',
      'ar-LY',
      'ar-SD',
      'ar-YE',
      'ar-MR',
    ],
    description:
      'Arabic Zipformer pack supporting Modern Standard Arabic and 11 regional dialects.',
    downloadUrl: `${TINYASR_HF_BASE_URL}ar.tzf.gz`,
  },
  {
    id: 'tinyasr-gu-bn-pa-si-or-as',
    engine: 'TinyASR',
    packFilename: 'gu-bn-pa-si-or-as.tzf.gz',
    name: 'TinyASR · East Indic & Sinhala',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '36.5 MiB',
    mb: 36.5,
    ramLabel: '48 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'GU · BN · PA · SI · OR · AS',
    isoCodes: ['gu', 'bn', 'pa', 'si', 'or', 'as'],
    description:
      'Gujarati, Bengali, Punjabi, Sinhala, Odia, and Assamese multilingual Zipformer pack.',
    downloadUrl: `${TINYASR_HF_BASE_URL}gu-bn-pa-si-or-as.tzf.gz`,
  },
  {
    id: 'tinyasr-ta-te-kn-ml',
    engine: 'TinyASR',
    packFilename: 'ta-te-kn-ml.tzf.gz',
    name: 'TinyASR · Dravidian Languages',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '37.0 MiB',
    mb: 37.0,
    ramLabel: '48 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'TA · TE · KN · ML',
    isoCodes: ['ta', 'te', 'kn', 'ml'],
    description:
      'Tamil, Telugu, Kannada, and Malayalam Zipformer pack with English code-switching.',
    downloadUrl: `${TINYASR_HF_BASE_URL}ta-te-kn-ml.tzf.gz`,
  },
  {
    id: 'tinyasr-ja',
    engine: 'TinyASR',
    packFilename: 'ja.tzf.gz',
    name: 'TinyASR · Japanese',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '37.0 MiB',
    mb: 37.0,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'JA',
    isoCodes: ['ja', 'ja-Hira', 'ja-Kana'],
    description:
      'Dedicated Japanese Zipformer acoustic & language pack fetched from HuggingFace.',
    downloadUrl: `${TINYASR_HF_BASE_URL}ja.tzf.gz`,
  },
  {
    id: 'tinyasr-zh',
    engine: 'TinyASR',
    packFilename: 'zh.tzf.gz',
    name: 'TinyASR · Chinese (Mandarin)',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '37.2 MiB',
    mb: 37.2,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'ZH',
    isoCodes: ['zh-Hans', 'zh-Hant', 'zh'],
    description:
      'Mandarin Chinese Zipformer pack supporting Simplified and Traditional scripts.',
    downloadUrl: `${TINYASR_HF_BASE_URL}zh.tzf.gz`,
  },
  {
    id: 'tinyasr-ko',
    engine: 'TinyASR',
    packFilename: 'ko.tzf.gz',
    name: 'TinyASR · Korean',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '36.0 MiB',
    mb: 36.0,
    ramLabel: '46 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'KO',
    isoCodes: ['ko'],
    description:
      'Dedicated Korean Zipformer pack downloaded on demand from TelegramMessenger/TinyASR.',
    downloadUrl: `${TINYASR_HF_BASE_URL}ko.tzf.gz`,
  },
  {
    id: 'tinyasr-pl-cs-sk',
    engine: 'TinyASR',
    packFilename: 'pl-cs-sk.tzf.gz',
    name: 'TinyASR · Polish / Czech / Slovak',
    runtime: 'On-Device WASM INT4',
    sizeLabel: '31.8 MiB',
    mb: 31.8,
    ramLabel: '45 MB RAM',
    latencyLabel: 'On-Device',
    languages: 'PL · CS · SK',
    isoCodes: ['pl', 'cs', 'sk'],
    description:
      'Central European Zipformer pack with strict diacritic isolation.',
    downloadUrl: `${TINYASR_HF_BASE_URL}pl-cs-sk.tzf.gz`,
  },
];

export const REFINEMENT_MODELS: AiRefinementModel[] = [
  {
    id: 'local-rules-formatter',
    name: 'TinyFlow Local Refiner (Offline)',
    provider: 'Local Engine',
    latencyLabel: '< 5 ms',
    description:
      '100% offline Wispr Flow-style local refiner: removes fillers, resolves spoken self-corrections, applies snippets & vocabulary, and auto-formats points, bullets, and emails.',
  },
  {
    id: 'local-verbatim-tinyasr',
    name: 'Raw TinyASR Output (No Local Formatting)',
    provider: 'Local Engine',
    latencyLabel: '0 ms',
    description:
      'Outputs TinyASR punctuation and capitalization directly with snippets & vocabulary only, useful for inspecting raw model output.',
  },
];

export const DEFAULT_PREFERENCES: AppPreferences = {
  bubbleTransparency: DEFAULT_TRANSPARENCY,
  dockEdge: 'right',
  bubbleYRatio: 0.66,
  overlayEnabled: true,
  onlyShowOnTextCursor: true,
  activeSpeechModelId: 'tinyasr-en-ru-uk',
  activeRefinementModelId: 'local-rules-formatter',
  activeStyleId: 'style-clean-notes',
  autoPunctuation: true,
  smartFormatting: true,
  tinyAsrAutoDownload: true,
  tinyAsrVadEnabled: true,
  tinyAsrLidEnabled: true,
  tinyAsrParEnabled: true,
  tinyAsrThreads: 4,
  downloadedTinyAsrPacks: [],
};

export const SEED_HISTORY: DictationEntry[] = [
  {
    id: 'dict-1',
    createdAt: new Date(Date.now() - 1000 * 60 * 18).toISOString(),
    durationSec: 11,
    rawText: 'um let us review the onboarding checklist before thursday morning and assign owner names to each milestone',
    refinedText: 'Let us review the onboarding checklist before Thursday morning and assign owner names to each milestone.',
    styleName: 'Clean Notes',
    modelName: 'TinyASR WASM + Local Refiner',
    wordCount: 16,
  },
  {
    id: 'dict-2',
    createdAt: new Date(Date.now() - 1000 * 60 * 95).toISOString(),
    durationSec: 14,
    rawText: 'hey maya thanks for sending the audio metrics over i will update the room database schema and share a build by four pm',
    refinedText:
      'Hi Maya,\n\nThanks for sending the audio metrics over. I will update the Room database schema and share a build by 4:00 PM.\n\nBest regards,',
    styleName: 'Email Draft',
    modelName: 'TinyASR WASM + Local Refiner',
    wordCount: 25,
  },
  {
    id: 'dict-3',
    createdAt: new Date(Date.now() - 1000 * 60 * 60 * 5).toISOString(),
    durationSec: 9,
    rawText: 'pick up oat milk coffee beans and check the parcel locker on the way home',
    refinedText:
      '• Pick up oat milk and coffee beans\n• Check the parcel locker on the way home',
    styleName: 'Bullet Action Items',
    modelName: 'TinyASR WASM + Local Refiner',
    wordCount: 15,
  },
];

export const SEED_SNIPPETS: LibrarySnippet[] = [
  {
    id: 'snip-1',
    trigger: 'insert calendar link',
    expansion: 'https://cal.tinyflow.app/30min',
    enabled: true,
  },
  {
    id: 'snip-2',
    trigger: 'my sign off',
    expansion: 'Warmly, Priya Nair',
    enabled: true,
  },
  {
    id: 'snip-3',
    trigger: 'standup summary',
    expansion: 'Yesterday: wired TinyASR WASM bridge. Today: testing HuggingFace offline local refining.',
    enabled: true,
  },
];

export const SEED_STYLES: LibraryStyle[] = [
  {
    id: 'style-clean-notes',
    name: 'Clean Notes',
    instruction:
      'Remove fillers, fix punctuation, and automatically format spoken points, numbered steps, bullets, and paragraphs.',
    isDefault: true,
  },
  {
    id: 'style-bullet-actions',
    name: 'Bullet Action Items',
    instruction:
      'Organize spoken tasks, ideas, and action items into crisp single-line "• " bullets with optional section headings.',
  },
  {
    id: 'style-email-draft',
    name: 'Email Draft',
    instruction:
      'Format as a polite, well-structured email with greeting, clean paragraphs or bulleted points, and sign-off.',
  },
  {
    id: 'style-raw',
    name: 'Raw Transcript',
    instruction: 'Keep verbatim spoken words with snippet & vocabulary replacements only.',
  },
];

export const SEED_VOCABULARY: VocabularyTerm[] = [
  { id: 'voc-1', term: 'TinyFlow', phoneticHint: 'tiny flow' },
  { id: 'voc-2', term: 'TinyASR', phoneticHint: 'tiny asr, tiny a s r' },
  { id: 'voc-3', term: 'Silero VAD', phoneticHint: 'silero vad' },
  { id: 'voc-4', term: 'DataStore', phoneticHint: 'data store' },
  { id: 'voc-5', term: 'OkHttp', phoneticHint: 'ok http, okay http' },
];

function safeRead<T>(key: string, fallback: T): T {
  try {
    if (typeof window === 'undefined') return fallback;
    const raw = window.localStorage.getItem(key);
    if (!raw) return fallback;
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

function safeWrite<T>(key: string, value: T): void {
  try {
    if (typeof window === 'undefined') return;
    window.localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Ignore storage quota errors cleanly
  }
}

export function loadPreferences(): AppPreferences {
  const stored = safeRead<Partial<AppPreferences>>(STORAGE_KEYS.preferences, {});
  const legacyRaw = safeRead<Partial<AppPreferences>>('tinyflow.preferences.v2', {});

  const candidateActiveId =
    stored.activeSpeechModelId ??
    legacyRaw.activeSpeechModelId ??
    DEFAULT_PREFERENCES.activeSpeechModelId;

  const validActiveId = SPEECH_MODELS.some((m) => m.id === candidateActiveId)
    ? candidateActiveId
    : DEFAULT_PREFERENCES.activeSpeechModelId;

  const candidateRefinerId =
    stored.activeRefinementModelId ??
    legacyRaw.activeRefinementModelId ??
    DEFAULT_PREFERENCES.activeRefinementModelId;

  const validRefinerId = REFINEMENT_MODELS.some((m) => m.id === candidateRefinerId)
    ? candidateRefinerId
    : DEFAULT_PREFERENCES.activeRefinementModelId;

  const rawPacks =
    stored.downloadedTinyAsrPacks ??
    legacyRaw.downloadedTinyAsrPacks ??
    DEFAULT_PREFERENCES.downloadedTinyAsrPacks;
  const validPacks = rawPacks.filter((id) => SPEECH_MODELS.some((m) => m.id === id));

  return {
    ...DEFAULT_PREFERENCES,
    ...legacyRaw,
    ...stored,
    activeSpeechModelId: validActiveId,
    activeRefinementModelId: validRefinerId,
    tinyAsrLidEnabled: true,
    tinyAsrAutoDownload: true,
    bubbleTransparency: clampTransparency(
      stored.bubbleTransparency ??
        legacyRaw.bubbleTransparency ??
        DEFAULT_PREFERENCES.bubbleTransparency
    ),
    downloadedTinyAsrPacks: validPacks,
  };
}

export function savePreferences(prefs: AppPreferences): void {
  safeWrite(STORAGE_KEYS.preferences, {
    ...prefs,
    tinyAsrLidEnabled: true,
    tinyAsrAutoDownload: true,
    bubbleTransparency: clampTransparency(prefs.bubbleTransparency),
  });
}

export function loadHistory(): DictationEntry[] {
  return safeRead<DictationEntry[]>(STORAGE_KEYS.history, SEED_HISTORY);
}

export function saveHistory(entries: DictationEntry[]): void {
  safeWrite(STORAGE_KEYS.history, entries);
}

export function loadSnippets(): LibrarySnippet[] {
  return safeRead<LibrarySnippet[]>(STORAGE_KEYS.snippets, SEED_SNIPPETS);
}

export function saveSnippets(snippets: LibrarySnippet[]): void {
  safeWrite(STORAGE_KEYS.snippets, snippets);
}

export function loadStyles(): LibraryStyle[] {
  const stored = safeRead<LibraryStyle[]>(STORAGE_KEYS.styles, SEED_STYLES);
  const seedById = new Map(SEED_STYLES.map((s) => [s.id, s]));
  return stored.map((style) => {
    const updatedSeed = seedById.get(style.id);
    return updatedSeed ? { ...style, instruction: updatedSeed.instruction } : style;
  });
}

export function saveStyles(styles: LibraryStyle[]): void {
  safeWrite(STORAGE_KEYS.styles, styles);
}

export function loadVocabulary(): VocabularyTerm[] {
  return safeRead<VocabularyTerm[]>(STORAGE_KEYS.vocabulary, SEED_VOCABULARY);
}

export function saveVocabulary(terms: VocabularyTerm[]): void {
  safeWrite(STORAGE_KEYS.vocabulary, terms);
}
