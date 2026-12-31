export type AppTab = 'floating' | 'models' | 'history' | 'library';

export type DockEdge = 'left' | 'right';

export type BubblePhase = 'collapsed' | 'listening' | 'processing';

export interface AppPreferences {
  bubbleTransparency: number; // 0 to 75 (percent transparency), default 20
  dockEdge: DockEdge;
  bubbleYRatio: number; // 0.12 to 0.82 of viewport height
  overlayEnabled: boolean;
  onlyShowOnTextCursor: boolean;
  activeSpeechModelId: string;
  activeRefinementModelId: string;
  activeStyleId: string;
  autoPunctuation: boolean;
  smartFormatting: boolean;
  tinyAsrAutoDownload: boolean;
  tinyAsrVadEnabled: boolean;
  tinyAsrLidEnabled: boolean;
  tinyAsrParEnabled: boolean;
  tinyAsrThreads: number;
  downloadedTinyAsrPacks: string[];
}

export interface SpeechModel {
  id: string;
  engine: 'TinyASR';
  packFilename: string;
  name: string;
  runtime: 'On-Device WASM INT4';
  sizeLabel: string;
  mb: number;
  ramLabel: string;
  latencyLabel: string;
  languages: string;
  isoCodes: string[];
  description: string;
  downloadUrl: string;
}

export interface AiRefinementModel {
  id: string;
  name: string;
  provider: 'Local Engine';
  latencyLabel: string;
  description: string;
}

export interface DictationEntry {
  id: string;
  createdAt: string;
  durationSec: number;
  rawText: string;
  refinedText: string;
  styleName: string;
  modelName: string;
  wordCount: number;
}

export interface LibrarySnippet {
  id: string;
  trigger: string;
  expansion: string;
  enabled: boolean;
}

export interface LibraryStyle {
  id: string;
  name: string;
  instruction: string;
  isDefault?: boolean;
}

export interface VocabularyTerm {
  id: string;
  term: string;
  phoneticHint: string;
}
