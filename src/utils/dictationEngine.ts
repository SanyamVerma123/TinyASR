import type {
  BubblePhase,
  DictationEntry,
  DockEdge,
  LibrarySnippet,
  VocabularyTerm,
} from '../types/tinyflow';

const NON_TEXT_INPUT_TYPES = new Set([
  'range',
  'checkbox',
  'radio',
  'button',
  'submit',
  'reset',
  'color',
  'file',
  'hidden',
  'image',
]);

export function isEditableInputDescriptor(params: {
  tagName: string;
  inputType?: string;
  isContentEditable?: boolean;
  readOnly?: boolean;
  disabled?: boolean;
}): boolean {
  if (params.readOnly || params.disabled) return false;
  if (params.isContentEditable) return true;
  const tag = params.tagName.toUpperCase();
  if (tag === 'TEXTAREA') return true;
  if (tag === 'INPUT') {
    const type = (params.inputType ?? 'text').toLowerCase();
    return !NON_TEXT_INPUT_TYPES.has(type);
  }
  return false;
}

export function shouldShowFloatingBubble(params: {
  overlayEnabled: boolean;
  onlyShowOnTextCursor: boolean;
  isCursorActive: boolean;
  bubblePhase: BubblePhase;
}): boolean {
  if (!params.overlayEnabled) return false;
  if (params.bubblePhase !== 'collapsed') return true;
  if (!params.onlyShowOnTextCursor) return true;
  return params.isCursorActive;
}

export type DictationDeliveryAction = 'insert_at_cursor' | 'copy_to_clipboard';

export function resolveDictationDeliveryAction(params: {
  hasActiveWritingTarget: boolean;
}): DictationDeliveryAction {
  return params.hasActiveWritingTarget ? 'insert_at_cursor' : 'copy_to_clipboard';
}


export function normalizeAudioMimeType(mimeType?: string): string {
  const base = (mimeType ?? '').split(';')[0].trim().toLowerCase();
  if (!base || !base.startsWith('audio/')) return 'audio/webm';
  if (base === 'audio/x-wav' || base === 'audio/wave') return 'audio/wav';
  if (base === 'audio/x-m4a' || base === 'audio/m4a') return 'audio/mp4';
  return base;
}

export function cleanTranscriptResponse(text?: string): string {
  const trimmed = (text ?? '').trim().replace(/^["'`]+|["'`]+$/g, '').trim();
  if (!trimmed) return '';
  if (/^(\[|\()?(silence|no speech|inaudible|background noise|music|none)(\]|\))?\.?$/i.test(trimmed)) {
    return '';
  }
  return trimmed;
}

export const MIN_TRANSPARENCY = 0;
export const MAX_TRANSPARENCY = 75;
export const DEFAULT_TRANSPARENCY = 20;
export const EDGE_INSET_PX = 14;
export const COLLAPSED_ORB_SIZE = 56;
export const EXPANDED_PILL_WIDTH = 264;

export function clampTransparency(value: number): number {
  if (!Number.isFinite(value)) return DEFAULT_TRANSPARENCY;
  return Math.max(MIN_TRANSPARENCY, Math.min(MAX_TRANSPARENCY, Math.round(value)));
}

/**
 * Converts a 0..75% transparency setting into translucent frosted-white glass CSS tokens.
 * 0% transparency = maximally opaque milky white glass (0.94 alpha)
 * 75% transparency = ultra-sheer airy glass (0.26 alpha)
 */
export function computeBubbleGlassTokens(transparencyPercent: number): {
  topAlpha: number;
  bottomAlpha: number;
  sheenAlpha: number;
  rimAlpha: number;
  blurPx: number;
} {
  const t = clampTransparency(transparencyPercent) / 100; // 0 .. 0.75
  const baseOpacity = 0.94 - t * 0.9; // 0.94 down to ~0.265
  return {
    topAlpha: Number(Math.min(0.97, baseOpacity + 0.04).toFixed(3)),
    bottomAlpha: Number(Math.max(0.2, baseOpacity - 0.09).toFixed(3)),
    sheenAlpha: Number(Math.max(0.32, 0.9 - t * 0.65).toFixed(3)),
    rimAlpha: Number(Math.max(0.45, 0.98 - t * 0.52).toFixed(3)),
    blurPx: Math.round(24 - t * 10),
  };
}

/**
 * Strictly docks to Left or Right edge based on the center X of the dragged bubble.
 */
export function computeSnapEdge(centerX: number, containerWidth: number): DockEdge {
  if (containerWidth <= 0) return 'right';
  return centerX < containerWidth / 2 ? 'left' : 'right';
}

export function clampYRatio(ratio: number): number {
  if (!Number.isFinite(ratio)) return 0.62;
  return Math.max(0.14, Math.min(0.82, ratio));
}

/**
 * Computes edge-anchored horizontal coordinates so that right-docked pills
 * expand leftward without ever clipping past the right edge of the viewport.
 */
export function computeBubbleAnchor(params: {
  dockEdge: DockEdge;
  isExpanded: boolean;
  containerWidth: number;
  inset?: number;
  collapsedWidth?: number;
  expandedWidth?: number;
}): {
  left: number;
  width: number;
  anchorOrigin: 'left center' | 'right center';
} {
  const inset = params.inset ?? EDGE_INSET_PX;
  const collapsedWidth = params.collapsedWidth ?? COLLAPSED_ORB_SIZE;
  const expandedWidth = Math.min(
    params.expandedWidth ?? EXPANDED_PILL_WIDTH,
    Math.max(180, params.containerWidth - inset * 2)
  );
  const width = params.isExpanded ? expandedWidth : collapsedWidth;

  if (params.dockEdge === 'left') {
    return {
      left: inset,
      width,
      anchorOrigin: 'left center',
    };
  }

  const left = Math.max(inset, params.containerWidth - inset - width);
  return {
    left,
    width,
    anchorOrigin: 'right center',
  };
}

export function countWords(text: string): number {
  const trimmed = text.trim();
  if (!trimmed) return 0;
  return trimmed.split(/\s+/).length;
}

export function applySnippetsAndVocabulary(
  rawText: string,
  snippets: LibrarySnippet[],
  vocabulary: VocabularyTerm[]
): string {
  let result = rawText.trim();
  if (!result) return '';

  // 1. Apply personal vocabulary canonical casing/spelling to spoken words first
  for (const entry of vocabulary) {
    if (!entry.term.trim()) continue;
    const canonical = entry.term.trim();
    const candidates = [canonical];
    if (entry.phoneticHint.trim()) {
      for (const alias of entry.phoneticHint.split(',')) {
        const cleanAlias = alias.trim();
        if (cleanAlias) candidates.push(cleanAlias);
      }
    }
    for (const candidate of candidates) {
      const escaped = candidate.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const regex = new RegExp(`\\b${escaped}\\b`, 'gi');
      result = result.replace(regex, canonical);
    }
  }

  // 2. Apply enabled voice snippets (case-insensitive phrase replacement)
  for (const snippet of snippets) {
    if (!snippet.enabled || !snippet.trigger.trim()) continue;
    const escaped = snippet.trigger.trim().replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const regex = new RegExp(`\\b${escaped}\\b`, 'gi');
    result = result.replace(regex, snippet.expansion.trim());
  }

  return result;
}

function capitalizeLine(text: string): string {
  const trimmed = text.trim();
  if (!trimmed) return '';
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
}

function normalizePronounAndSentences(text: string, autoPunctuation: boolean): string {
  let out = text
    // Fix lowercase standalone "i" and contractions from raw ASR
    .replace(/\bi\b/g, 'I')
    .replace(/\bi('(?:m|ll|ve|d))\b/gi, (_m, suffix: string) => `I${suffix.toLowerCase()}`)
    // Normalize am/pm spacing & casing cleanly ("3 pm" -> "3 PM")
    .replace(/\b(\d{1,2}(?::\d{2})?)\s*(am|pm)\b/gi, (_m, t: string, mer: string) => `${t} ${mer.toUpperCase()}`);

  if (autoPunctuation) {
    // Capitalize first letter of each sentence after ., !, or ?
    out = out.replace(/(^|[.!?]\s+)([a-z])/g, (_m, prefix: string, ch: string) => `${prefix}${ch.toUpperCase()}`);
  }
  return out;
}

function cleanListItem(text: string): string {
  return text
    .trim()
    .replace(/^[,;:\-•–—.\s]+/, '')
    .replace(/^(?:and\s+then|and|then|also|next)\s+/i, '')
    .replace(/[,;.\s]+(?:and)?$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function formatIntroLine(intro: string): string {
  const cleaned = intro.trim().replace(/[,;\s]+$/, '');
  if (!cleaned) return '';
  const capitalized = capitalizeLine(cleaned);
  return /[:.!?]$/.test(capitalized) ? capitalized : `${capitalized}:`;
}

/**
 * Resolves spoken self-corrections & backtracking mid-dictation (Wispr Flow style):
 * - "meet on Tuesday, sorry not Tuesday but Wednesday" -> "meet on Wednesday"
 * - "meet on Tuesday, sorry not this but Wednesday" -> "meet on Wednesday"
 * - "call John, sorry not him, call David" -> "call David"
 * - "let's go to New York, sorry not this but San Francisco" -> "let's go to San Francisco"
 * - "send to John, wait no Sarah" -> "send to Sarah"
 * - "let's grab lunch, actually no, let's grab coffee" -> "let's grab coffee"
 * - "push it to Friday, scratch that, keep it on Thursday" -> "keep it on Thursday"
 */
export function resolveSpokenSelfCorrections(raw: string): string {
  let text = raw.replace(/[ \t]+/g, ' ').trim();
  if (!text) return '';

  // Remove accidental spoken stutters ("the the", "to to", "we we", "I I")
  text = text.replace(/\b(i|the|a|an|to|we|you|they|it|is|in|on|at|for|and|but|or|of)\s+\1\b/gi, '$1');

  // 1. Full clause / sentence reset cues ("scratch that", "never mind", "cancel that", "start over")
  const resetRegex =
    /(?:^|[.!?\n]\s*|,?\s+)(?:oh\s+)?(?:wait,?\s+)?(?:scratch\s+that|never\s*mind|cancel\s+that|start\s+over)\b[,:;.\s]*/i;
  for (let guard = 0; guard < 5; guard++) {
    const match = text.match(resetRegex);
    if (!match || match.index === undefined) break;
    const beforeCue = text.slice(0, match.index);
    const afterCue = text.slice(match.index + match[0].length).trim();
    const lastBoundary = Math.max(
      beforeCue.lastIndexOf('.'),
      beforeCue.lastIndexOf('!'),
      beforeCue.lastIndexOf('?'),
      beforeCue.lastIndexOf('\n')
    );
    const keptPrefix = lastBoundary >= 0 ? beforeCue.slice(0, lastBoundary + 1).trim() : '';
    text = [keptPrefix, afterCue].filter(Boolean).join(' ').trim();
  }

  // 2. Explicit negation replacement ("... X[.,] sorry not X (but)? Y" or "... X[.,] sorry not this/that/him/her/it (but)? Y")
  // Require "sorry" so ordinary sentences containing "not" (e.g. "I did not go") are never deleted.
  const explicitNegationRegex =
    /[.,;:]?\s*sorry[,]?\s+not\s+(this|that|him|her|them|it|[A-Za-z0-9:']+(?:\s+[A-Za-z0-9:']+){0,2}?)\s*(?:,\s*)?(?:but\s+|instead\s+|make\s+(?:it|that)\s+|use\s+)?(?=[A-Za-z0-9])/i;
  for (let guard = 0; guard < 5; guard++) {
    const m = text.match(explicitNegationRegex);
    if (!m || m.index === undefined) break;
    const before = text.slice(0, m.index).replace(/[.,;:!?]+$/, '').trimEnd();
    const negatedToken = m[1].trim();
    const after = text.slice(m.index + m[0].length).trimStart();

    if (!before || !after) break;

    const lowerNegated = negatedToken.toLowerCase();
    let trimmedBefore = before;
    if (
      lowerNegated === 'this' ||
      lowerNegated === 'that' ||
      lowerNegated === 'him' ||
      lowerNegated === 'her' ||
      lowerNegated === 'them' ||
      lowerNegated === 'it'
    ) {
      // Replace trailing time expression, multi-word proper noun (e.g. "New York"), or single last word
      const withoutTime = before.replace(
        /\s+\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.|p\.m\.)\s*$/i,
        ''
      );
      const withoutProperNoun = before.replace(/\s+[A-Z][a-z]+(?:\s+[A-Z][a-z]+)+\s*$/, '');
      if (withoutTime !== before) {
        trimmedBefore = withoutTime;
      } else if (withoutProperNoun !== before) {
        trimmedBefore = withoutProperNoun;
      } else {
        trimmedBefore = before.replace(/\s+[^\s,;:.!?]+$/, '');
        if (trimmedBefore === before) {
          trimmedBefore = before.replace(/\s+[^\s]+$/, '');
        }
      }
    } else {
      const escapedNeg = negatedToken.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const tailMatchRegex = new RegExp(`(?:^|\\s)${escapedNeg}[,;:\\s]*$`, 'i');
      if (tailMatchRegex.test(before)) {
        trimmedBefore = before.replace(tailMatchRegex, '');
      } else {
        const wordCount = negatedToken.split(/\s+/).length;
        const words = before.split(/\s+/);
        trimmedBefore = words.slice(0, Math.max(0, words.length - wordCount)).join(' ');
      }
    }

    // Deduplicate repeated boundary word if the user repeated a verb/preposition (e.g. "call John, sorry not John, call David")
    const beforeWords = trimmedBefore.trim().split(/\s+/).filter(Boolean);
    const afterFirstWord = after.split(/\s+/)[0]?.toLowerCase().replace(/[^a-z0-9]/g, '') ?? '';
    const beforeLastWord =
      beforeWords[beforeWords.length - 1]?.toLowerCase().replace(/[^a-z0-9]/g, '') ?? '';
    if (beforeLastWord && beforeLastWord === afterFirstWord) {
      trimmedBefore = beforeWords.slice(0, -1).join(' ');
    }

    text = `${trimmedBefore.trim()} ${after}`.trim();
  }

  // 3. Inline hesitation correction cues (", wait no,", ", I mean,", ", actually no,", ", make that", ", sorry,")
  const inlineCueRegex =
    /(?:(?:,\s*|\s+)(?:sorry\s+(?:make\s+that|make\s+it|I\s+mean)|sorry\s*,|wait\s+no\b|actually\s+no\b|I\s+mean\b)|,\s*make\s+(?:that|it)\b)[,;:\s]+/i;
  for (let guard = 0; guard < 5; guard++) {
    const m = text.match(inlineCueRegex);
    if (!m || m.index === undefined) break;
    const before = text.slice(0, m.index).trimEnd();
    const after = text.slice(m.index + m[0].length).trimStart();
    if (!before || !after) break;

    const beforeWords = before.split(/\s+/);
    const afterWords = after.split(/\s+/);

    // Check if the correction restarts from a shared prefix word (e.g. "let's grab lunch, actually no, let's grab coffee")
    const firstAfterLower = afterWords[0].toLowerCase().replace(/[^a-z0-9]/g, '');
    let overlapIdx = -1;
    const searchWindowStart = Math.max(0, beforeWords.length - 6);
    for (let i = beforeWords.length - 1; i >= searchWindowStart; i--) {
      if (beforeWords[i].toLowerCase().replace(/[^a-z0-9]/g, '') === firstAfterLower) {
        overlapIdx = i;
        break;
      }
    }

    if (overlapIdx >= 0) {
      const kept = beforeWords.slice(0, overlapIdx).join(' ');
      text = [kept, after].filter(Boolean).join(' ').trim();
      continue;
    }

    // Check if replacing a time expression (e.g. "at 2 PM, sorry, 3 PM")
    if (/^\d{1,2}(?::\d{2})?\b/.test(after) && /\b\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.|p\.m\.)?$/i.test(before)) {
      const stripped = before.replace(/\b\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.|p\.m\.)?$/i, '').trimEnd();
      text = `${stripped} ${after}`.trim();
      continue;
    }

    // Default: replace the last 1 word (e.g. "to John, I mean Sarah" -> "to Sarah")
    const kept = beforeWords.slice(0, Math.max(0, beforeWords.length - 1)).join(' ');
    text = [kept, after].filter(Boolean).join(' ').trim();
  }

  return text.replace(/[ \t]+/g, ' ').trim();
}

function tryFormatExplicitList(
  input: string,
  preferBullets: boolean,
  autoPunctuation: boolean
): string | null {
  // 1. Explicit bullet cues ("bullet point ...", "next bullet ...", "bullet ...")
  const bulletMarkerRegex =
    /(?:^|\s)(?:next\s+bullet|add\s+bullet|bullet\s+point|bullet)(?:\s+point)?\b[:,-]?\s*/gi;
  const bulletMatches = [...input.matchAll(bulletMarkerRegex)];
  if (bulletMatches.length >= 1) {
    const firstIdx = bulletMatches[0].index ?? 0;
    const intro = input.slice(0, firstIdx).trim();
    const items: string[] = [];
    for (let i = 0; i < bulletMatches.length; i++) {
      const start = (bulletMatches[i].index ?? 0) + bulletMatches[i][0].length;
      const end =
        i + 1 < bulletMatches.length ? (bulletMatches[i + 1].index ?? input.length) : input.length;
      const cleaned = cleanListItem(input.slice(start, end));
      if (cleaned) {
        const polished = normalizePronounAndSentences(cleaned, autoPunctuation);
        items.push(autoPunctuation ? capitalizeLine(polished) : polished);
      }
    }
    if (items.length >= 1) {
      const lines = items.map((item) => `• ${item}`);
      return intro ? `${formatIntroLine(intro)}\n${lines.join('\n')}` : lines.join('\n');
    }
  }

  // 2. Explicit numbered/point/step cues ("point one ...", "number 2 ...", "step one ...", "1. ...", "first ... second ...")
  const numberedCueRegex =
    /(?:^|\s)(?:(?:point|number|step|item)\s+(?:one|two|three|four|five|six|seven|eight|nine|ten|\d+)|\d{1,2}[.)]|(?:firstly|secondly|thirdly|fourthly|fifthly)|(?:first|second|third|fourth|fifth)(?!\s+(?:sentence|paragraph|thing|time|day|week|month|year|half|place|round|draft|pass))(?=[,\s]))[,:.)-]?\s+/gi;
  const numberedMatches = [...input.matchAll(numberedCueRegex)];
  if (numberedMatches.length >= 2) {
    const firstIdx = numberedMatches[0].index ?? 0;
    const intro = input.slice(0, firstIdx).trim();
    const items: string[] = [];
    for (let i = 0; i < numberedMatches.length; i++) {
      const start = (numberedMatches[i].index ?? 0) + numberedMatches[i][0].length;
      const end =
        i + 1 < numberedMatches.length
          ? (numberedMatches[i + 1].index ?? input.length)
          : input.length;
      const cleaned = cleanListItem(input.slice(start, end));
      if (cleaned) {
        const polished = normalizePronounAndSentences(cleaned, autoPunctuation);
        items.push(autoPunctuation ? capitalizeLine(polished) : polished);
      }
    }
    if (items.length >= 2) {
      const lines = items.map((item, idx) =>
        preferBullets ? `• ${item}` : `${idx + 1}. ${item}`
      );
      return intro ? `${formatIntroLine(intro)}\n${lines.join('\n')}` : lines.join('\n');
    }
  }

  // 3. Auto-detected intro + inline list (even without switching styles!)
  const introListMatch = input.match(
    /^(.*?\b(?:here\s+are\s+(?:the\s+|my\s+|some\s+)?(?:points|items|tasks|steps|things|notes|goals|updates|ideas)|things\s+to\s+do|action\s+items|shopping\s+list|checklist|agenda|key\s+takeaways|the\s+(?:three|four|five|\d+)\s+(?:things|points|steps|items)(?:\s+are)?))\b[:,-]?\s+(.+)$/i
  );
  if (introListMatch) {
    const intro = introListMatch[1].trim();
    const rest = introListMatch[2].trim();
    const parts = rest
      .split(/;\s+|,\s+(?:and\s+then|and|then)\s+|,\s+|\s+and\s+then\s+/i)
      .map((p) => cleanListItem(p.replace(/\.$/, '')))
      .filter(Boolean);
    if (parts.length >= 2) {
      const lines = parts.map((item, idx) => {
        const polished = normalizePronounAndSentences(item, autoPunctuation);
        const label = autoPunctuation ? capitalizeLine(polished) : polished;
        return preferBullets || /\b(?:tasks|items|checklist|agenda|shopping)\b/i.test(intro)
          ? `• ${label}`
          : `${idx + 1}. ${label}`;
      });
      return `${formatIntroLine(intro)}\n${lines.join('\n')}`;
    }
  }

  return null;
}

function detectEmailParts(text: string): {
  isEmail: boolean;
  hasSignOff: boolean;
  greeting: string;
  body: string;
  signOff: string;
} {
  let remaining = text.trim();
  let greeting = '';
  let signOff = '';

  const greetingMatch = remaining.match(
    /^(?:((?:hi|hello|hey|dear),?\s+(?:team|everyone|all|folks|there))|((?:hi|hello|hey|dear),?\s+[A-Za-z][A-Za-z'-]*(?:\s+[A-Z][a-z'-]+(?=[,.]))?))(?:[,.:;]|\s+)([\s\S]+)$/i
  );
  if (greetingMatch) {
    const rawGreet = (greetingMatch[1] || greetingMatch[2] || '').replace(/,\s+/, ' ').trim();
    const rest = greetingMatch[3].trim();
    if (rest.split(/\s+/).length >= 3) {
      greeting = `${capitalizeLine(rawGreet)},`;
      remaining = rest;
    }
  }

  const signOffMatch = remaining.match(
    /^([\s\S]+?)(?:[.,;!]?\s+)(best\s+regards|warm\s+regards|kind\s+regards|sincerely|cheers|warmly|best|thanks(?:\s+and\s+regards)?)[,.\s]*([A-Z][A-Za-z'-]*(?:\s+[A-Z][A-Za-z'-]*)?)?[.!\s]*$/i
  );
  if (signOffMatch) {
    remaining = signOffMatch[1].trim();
    const closingPhrase = capitalizeLine(signOffMatch[2].trim());
    const sender = signOffMatch[3]?.trim();
    signOff = sender ? `${closingPhrase},\n${sender}` : `${closingPhrase},`;
  }

  const hasSignOff = Boolean(signOff);
  const isEmail = Boolean(greeting || signOff);
  return {
    isEmail,
    hasSignOff,
    greeting: greeting || 'Hi,',
    body: remaining,
    signOff: signOff || 'Best regards,',
  };
}

const MATH_WORD_TO_NUM: Record<string, number> = {
  zero: 0,
  one: 1,
  two: 2,
  three: 3,
  four: 4,
  five: 5,
  six: 6,
  seven: 7,
  eight: 8,
  nine: 9,
  ten: 10,
  eleven: 11,
  twelve: 12,
  thirteen: 13,
  fourteen: 14,
  fifteen: 15,
  sixteen: 16,
  seventeen: 17,
  eighteen: 18,
  nineteen: 19,
  twenty: 20,
};

const BOUNDED_UNIT_RATIOS = new Set(['MPC', 'MPS', 'APC', 'APS']);

function parseMathNumber(token: string): number | null {
  const clean = token.trim().toLowerCase();
  if (/^\d+(?:\.\d+)?$/.test(clean)) return Number(clean);
  if (clean in MATH_WORD_TO_NUM) return MATH_WORD_TO_NUM[clean];
  return null;
}

function evalBinaryMath(a: number, op: string, b: number): number | null {
  if (op === '+') return a + b;
  if (op === '-') return a - b;
  if (op === '×') return a * b;
  if (op === '÷') return b === 0 ? null : a / b;
  return null;
}

function normalizeMathOperator(rawOp: string): string {
  const lower = rawOp.trim().toLowerCase().replace(/\s+/g, ' ');
  if (lower === 'plus' || lower === '+') return '+';
  if (lower === 'minus' || lower === '-') return '-';
  if (
    lower === 'times' ||
    lower === 'multiplied by' ||
    lower === 'multiply by' ||
    lower === 'x' ||
    lower === '*' ||
    lower === '×'
  )
    return '×';
  if (
    lower === 'divided by' ||
    lower === 'divide by' ||
    lower === 'over' ||
    lower === '/' ||
    lower === '÷'
  )
    return '÷';
  return rawOp;
}

const STANDALONE_EQUATION_REGEX =
  /^(?:(?:MPC|MPS|APC|APS|GDP|CPI|[A-Z]|[xyabn])\s*=\s*)?\d+(?:\.\d+)?\s*[+\-×÷]\s*\d+(?:\.\d+)?\s*=\s*-?\d+(?:\.\d+)?$/;

/**
 * Formats spoken arithmetic and variable equations cleanly (e.g. "2 plus 2 equals 4" -> "2 + 2 = 4")
 * and repairs TinyASR's "equals to <num>" -> "equals 2<num>" fusion strictly when the math
 * verifies it (integers and decimals, e.g. "2 + 2 = 24" -> "2 + 2 = 4",
 * "120 ÷ 200 = 20.6" -> "120 ÷ 200 = 0.6", while "12 + 12 = 24" and "206 ÷ 10 = 20.6" stay intact)
 * or on bounded 0–1 economics ratios (MPC, MPS, APC, APS).
 */
export function normalizeMathExpressions(input: string): string {
  if (!input) return input;
  const numTok =
    '(?:\\d+(?:\\.\\d+)?|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty)';
  const opTok =
    '(?:multiplied\\s+by|multiply\\s+by|divided\\s+by|divide\\s+by|plus|minus|times|over|\\+|-|×|÷|\\*|\\/)';
  const eqTok = '(?:is\\s+equal\\s+to|equals\\s+to|equal\\s+to|equals|=)';

  // 1. Full binary equations: "2 plus 2 equals 24" / "120 divide by 200 equals 20.6" / "2 + 2 = 2 4"
  const binaryEqRegex = new RegExp(
    `(^|\\s)(${numTok})\\s+(${opTok})\\s+(${numTok})\\s+${eqTok}\\s+(?:(to|two|2)\\s+)?(${numTok})(?=\\b|[.,!?;:]|$)`,
    'gi'
  );
  let text = input.replace(
    binaryEqRegex,
    (match, lead: string, rawA: string, rawOp: string, rawB: string, _toWord: string | undefined, rawRhs: string) => {
      const a = parseMathNumber(rawA);
      const b = parseMathNumber(rawB);
      let rhs = parseMathNumber(rawRhs);
      if (a === null || b === null || rhs === null) return match;

      const op = normalizeMathOperator(rawOp);
      const expected = evalBinaryMath(a, op, b);
      if (expected !== null && Number.isFinite(expected)) {
        const rhsStr = rawRhs.trim().toLowerCase();
        const isNumericRhs = /^\d+(?:\.\d+)?$/.test(rhsStr);
        // Repair "equals to <expected>" misheard as "equals 2<expected>" (e.g., 2+2=24 -> 2+2=4,
        // 120/200=20.6 -> 120/200=0.6) ONLY when the fused number itself doesn't equal the true result.
        if (
          isNumericRhs &&
          Math.abs(rhs - expected) > 1e-6 &&
          rhsStr.length >= 2 &&
          rhsStr.startsWith('2')
        ) {
          const strippedStr = rhsStr.slice(1);
          const strippedVal = /^\d+(?:\.\d+)?$/.test(strippedStr) ? Number(strippedStr) : NaN;
          if (Number.isFinite(strippedVal) && Math.abs(strippedVal - expected) < 1e-6) {
            rhs = strippedVal;
          }
        }
      }
      return `${lead}${a} ${op} ${b} = ${rhs}`;
    }
  );

  // 2. Variable/ratio equations: "change in S equals to 0", "MPC = 20.9", "MPC = 2 0.9", "MPC equals 21"
  const varEqRegex = new RegExp(
    `\\b(MPC|MPS|APC|APS|GDP|CPI|[A-Z]|[xyabn])\\s+${eqTok}\\s+(?:(to|two|2)\\s+)?(${numTok})\\b`,
    'g'
  );
  text = text.replace(varEqRegex, (match, variable: string, _toWord: string | undefined, rawRhs: string) => {
    const rhsStr = rawRhs.trim().toLowerCase();
    let rhs = parseMathNumber(rhsStr);
    if (rhs === null) return match;
    if (
      BOUNDED_UNIT_RATIOS.has(variable) &&
      /^\d+(?:\.\d+)?$/.test(rhsStr) &&
      rhsStr.startsWith('2') &&
      rhs >= 20 &&
      rhs <= 21
    ) {
      const stripped = Number(rhsStr.slice(1));
      if (Number.isFinite(stripped) && stripped >= 0 && stripped <= 1) {
        rhs = stripped;
      }
    }
    return `${variable} = ${rhs}`;
  });

  // 3. Drop trailing period on standalone pure equations ("MPC = 120 ÷ 200 = 0.6." -> "MPC = 120 ÷ 200 = 0.6")
  const pureEqTrimmed = text.trim().replace(/\.$/, '');
  if (STANDALONE_EQUATION_REGEX.test(pureEqTrimmed)) {
    return pureEqTrimmed;
  }

  return text;
}

function preserveCase(source: string, replacement: string): string {
  if (!source) return replacement;
  if (source[0] === source[0].toUpperCase() && source[0] !== source[0].toLowerCase()) {
    return replacement[0].toUpperCase() + replacement.slice(1);
  }
  return replacement;
}

const DID_PAST_TO_BASE: Record<string, string> = {
  went: 'go',
  came: 'come',
  ate: 'eat',
  saw: 'see',
  took: 'take',
  made: 'make',
  wrote: 'write',
  knew: 'know',
  bought: 'buy',
  gave: 'give',
  told: 'tell',
  got: 'get',
  found: 'find',
};

/**
 * Applies safe, deterministic offline English grammar fixes (subject–verb agreement,
 * "did not + past tense", a/an articles with phonetic exceptions, and missing apostrophes)
 * while preserving capitalization, math expressions, acronyms, and non-English scripts.
 */
export function fixBasicGrammar(input: string): string {
  if (!input) return input;
  let text = input;

  // 1. Common missing apostrophes in spoken English contractions
  const contractions: Array<[RegExp, string]> = [
    [/\bdont\b/gi, "don't"],
    [/\bdoesnt\b/gi, "doesn't"],
    [/\bdidnt\b/gi, "didn't"],
    [/\bwont\b/gi, "won't"],
    [/\bcant\b/gi, "can't"],
    [/\bisnt\b/gi, "isn't"],
    [/\barent\b/gi, "aren't"],
    [/\bwasnt\b/gi, "wasn't"],
    [/\bwerent\b/gi, "weren't"],
    [/\bim\b/gi, "I'm"],
    [/\bive\b/gi, "I've"],
  ];
  for (const [rx, rep] of contractions) {
    text = text.replace(rx, (m) => (rep.startsWith('I') ? rep : preserveCase(m, rep)));
  }

  // 2. Subject–verb agreement (be-verbs)
  text = text
    .replace(/\b(he|she|it)\s+(?:are|am)\b/gi, (_m, subj: string) => `${subj} is`)
    .replace(/\b(we|they|you)\s+(?:is|am)\b/gi, (_m, subj: string) => `${subj} are`)
    .replace(/\b(we|they|you)\s+was\b/gi, (_m, subj: string) => `${subj} were`)
    .replace(/\b(I)\s+(?:is|are)\b/gi, 'I am');

  // 3. Subject–verb agreement (do / have)
  text = text
    .replace(/\b(he|she|it)\s+don't\b/gi, (_m, subj: string) => `${subj} doesn't`)
    .replace(/\b(he|she|it)\s+do\s+not\b/gi, (_m, subj: string) => `${subj} does not`)
    .replace(/\b(I|we|they|you)\s+has\b/gi, (_m, subj: string) => `${subj} have`)
    .replace(
      /(?<!\b(?:to|will|would|could|should|can|may|might|must|does|did|let|help|make)\s+)\b(he|she|it)\s+have\b/gi,
      (_m, subj: string) => `${subj} has`
    );

  // 4. "didn't / did not + past tense" -> base verb (e.g. "didn't went" -> "didn't go")
  text = text.replace(
    /\b(didn't|did\s+not)\s+(went|came|ate|saw|took|made|wrote|knew|bought|gave|told|got|found)\b/gi,
    (_m, aux: string, verb: string) => `${aux} ${DID_PAST_TO_BASE[verb.toLowerCase()] ?? verb}`
  );

  // 5. Indefinite article agreement ("a apple" -> "an apple", "a hour" -> "an hour")
  text = text
    .replace(/\b(a)\s+(hour|honest|honor|honour|heir)\b/gi, (_m, art: string, word: string) =>
      `${preserveCase(art, 'an')} ${word}`
    )
    .replace(
      /\b(a)\s+(?=(?:[aeiou][a-z]+))(?!(?:uni|use|usu|eur|one|once|utop|uk\b|url\b|usb\b))([a-z]+)/gi,
      (_m, art: string, word: string) => `${preserveCase(art, 'an')} ${word}`
    )
    .replace(
      /\b(an)\s+(?![aeiou])(?!(?:hour|honest|honor|honour|heir)\b)([bcdfgjklmnpqrstvwxyz][a-z]{2,})\b/g,
      (_m, art: string, word: string) => `${preserveCase(art, 'a')} ${word}`
    )
    .replace(
      /\b(An)\s+(?![aeiou])(?!(?:hour|honest|honor|honour|heir)\b)([bcdfgjklmnpqrstvwxyz][a-z]{2,})\b/g,
      (_m, _art: string, word: string) => `A ${word}`
    );

  return text;
}

function formatBodyBlock(params: {
  text: string;
  styleLower: string;
  autoPunctuation: boolean;
  smartFormatting: boolean;
  splitParagraphs?: boolean;
}): string {
  let formatted = params.text.trim();
  if (!formatted) return '';

  if (params.smartFormatting) {
    formatted = formatted
      .replace(/\b(?:new|next)\s+paragraph\b[.,:;]?/gi, '\n\n')
      .replace(/\b(?:new|next)\s+line\b[.,:;]?/gi, '\n')
      .replace(/[ \t]*\n[ \t]*/g, '\n')
      .replace(/\n{3,}/g, '\n\n')
      .trim();

    const preferBullets = params.styleLower.includes('bullet');
    const explicitList = tryFormatExplicitList(
      formatted,
      preferBullets,
      params.autoPunctuation
    );
    if (explicitList) {
      return fixBasicGrammar(normalizeMathExpressions(explicitList));
    }

    formatted = fixBasicGrammar(normalizeMathExpressions(formatted));
  }

  formatted = normalizePronounAndSentences(formatted, params.autoPunctuation);

  if (params.autoPunctuation && formatted.length > 0) {
    formatted = formatted
      .split('\n')
      .map((line) => {
        const trimmed = line.trim();
        if (!trimmed) return '';
        if (STANDALONE_EQUATION_REGEX.test(trimmed)) {
          return trimmed;
        }
        const cap = capitalizeLine(trimmed);
        return /[.!?:]$/.test(cap) ? cap : `${cap}.`;
      })
      .join('\n');
  }

  if (params.smartFormatting) {
    const isBulletStyle = params.styleLower.includes('bullet');
    const commaClauses = formatted
      .split(/;\s+|,\s+(?=(?:and\s+then|then|also|next|plus|and)\b)|,\s+/i)
      .map((part) => cleanListItem(part.replace(/\.$/, '')))
      .filter(Boolean);

    const sentenceClauses = formatted
      .split(/(?<=[.!?])\s+|\n+|;\s+|,\s+(?=(?:and\s+then|then|also|next|plus|and)\b)|,\s+/i)
      .map((part) => cleanListItem(part.replace(/\.$/, '')))
      .filter(Boolean);

    const looksLikeCommaList =
      !isBulletStyle &&
      !formatted.includes('\n') &&
      !/[.!?]\s+/.test(formatted) &&
      commaClauses.length >= 3 &&
      commaClauses.every((c) => c.split(/\s+/).length <= 7);

    const activeClauses = isBulletStyle ? sentenceClauses : commaClauses;
    if ((isBulletStyle && activeClauses.length > 1) || looksLikeCommaList) {
      return activeClauses
        .map((c) => {
          const polished = normalizePronounAndSentences(c, params.autoPunctuation);
          return `• ${params.autoPunctuation ? capitalizeLine(polished) : polished}`;
        })
        .join('\n');
    }
  }

  if (
    params.splitParagraphs &&
    !formatted.includes('\n\n') &&
    !params.styleLower.includes('bullet') &&
    !params.styleLower.includes('email')
  ) {
    const sentences = formatted.split(/(?<=[.!?])\s+/).filter(Boolean);
    if (sentences.length >= 3) {
      const midpoint = Math.ceil(sentences.length / 2);
      return `${sentences.slice(0, midpoint).join(' ')}\n\n${sentences.slice(midpoint).join(' ')}`;
    }
  }

  return formatted;
}

export function formatDictationLocally(params: {
  rawText: string;
  styleName: string;
  autoPunctuation: boolean;
  smartFormatting: boolean;
  splitParagraphs?: boolean;
  snippets: LibrarySnippet[];
  vocabulary: VocabularyTerm[];
}): string {
  const substituted = applySnippetsAndVocabulary(
    params.rawText,
    params.snippets,
    params.vocabulary
  );
  if (!substituted) return '';

  const styleLower = params.styleName.toLowerCase();
  if (styleLower.includes('raw')) {
    return substituted;
  }

  let cleaned = substituted
    .replace(/\b(um+|uh+|erm+|like you know)\b/gi, '')
    .replace(/[ \t]+/g, ' ')
    .trim();

  if (params.smartFormatting) {
    cleaned = resolveSpokenSelfCorrections(cleaned);
  }

  const emailParts = params.smartFormatting
    ? detectEmailParts(cleaned)
    : { isEmail: false, hasSignOff: false, greeting: 'Hi,', body: cleaned, signOff: 'Best regards,' };

  const isEmailStyle = styleLower.includes('email');
  if (params.smartFormatting && (isEmailStyle || (emailParts.isEmail && emailParts.hasSignOff))) {
    const formattedBody = formatBodyBlock({
      text: emailParts.body,
      styleLower: styleLower.includes('bullet') ? 'bullet' : 'clean notes',
      autoPunctuation: params.autoPunctuation,
      smartFormatting: params.smartFormatting,
      splitParagraphs: params.splitParagraphs,
    });
    return `${emailParts.greeting}\n\n${formattedBody}\n\n${emailParts.signOff}`;
  }

  return formatBodyBlock({
    text: cleaned,
    styleLower,
    autoPunctuation: params.autoPunctuation,
    smartFormatting: params.smartFormatting,
    splitParagraphs: params.splitParagraphs,
  });
}

export function filterHistoryEntries(
  entries: DictationEntry[],
  query: string,
  styleFilter: string
): DictationEntry[] {
  const normalizedQuery = query.trim().toLowerCase();
  return entries.filter((entry) => {
    const matchesStyle =
      styleFilter === 'All' || entry.styleName.toLowerCase() === styleFilter.toLowerCase();
    if (!matchesStyle) return false;
    if (!normalizedQuery) return true;
    return (
      entry.refinedText.toLowerCase().includes(normalizedQuery) ||
      entry.rawText.toLowerCase().includes(normalizedQuery) ||
      entry.modelName.toLowerCase().includes(normalizedQuery) ||
      entry.styleName.toLowerCase().includes(normalizedQuery)
    );
  });
}

export interface TinyAsrWord {
  text: string;
  start?: number;
  join?: boolean;
}

export const TINYASR_HF_MODELS_BASE =
  'https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/';

export function resolveTinyAsrModelUrl(filename: string): string {
  const clean = filename.trim().replace(/^\/+/, '');
  const withGz = clean.endsWith('.gz') ? clean : `${clean}.gz`;
  return `${TINYASR_HF_MODELS_BASE}${withGz}`;
}

function joinTinyAsrWords(words: TinyAsrWord[]): string {
  let out = '';
  let prevWasBreak = true;
  for (let i = 0; i < words.length; i++) {
    const w = words[i];
    if (!w || !w.text) continue;
    if (w.text === '\n' || w.text === '\n\n') {
      out += w.text;
      prevWasBreak = true;
      continue;
    }
    const needsSpace = out.length > 0 && !prevWasBreak && !w.join;
    out += (needsSpace ? ' ' : '') + w.text;
    prevWasBreak = false;
  }
  return out;
}

/**
 * Mirrors TinyASR's official word/paragraph assembly across frozen commits, open partial words, and tail tokens.
 */
export function assembleTinyAsrTranscript(
  paragraphs: TinyAsrWord[][],
  openWords: TinyAsrWord[] = [],
  tailWords: TinyAsrWord[] = []
): string {
  const committedParts = paragraphs
    .map((para) => joinTinyAsrWords(para))
    .filter((p) => p.length > 0);
  const committedText = committedParts.join('\n\n');

  const liveWords = [...openWords, ...tailWords];
  const liveText = joinTinyAsrWords(liveWords);

  if (!committedText) return liveText.trim();
  if (!liveText) return committedText.trim();

  const firstLive = liveWords.find((w) => w.text && w.text !== '\n' && w.text !== '\n\n');
  const needsGap =
    Boolean(firstLive) &&
    !firstLive?.join &&
    !/[\s\n]$/.test(committedText);

  return `${committedText}${needsGap ? ' ' : ''}${liveText}`.trim();
}

/**
 * Extracts active speech frames for tinylid spoken-language identification (16 kHz mono):
 * 30 ms frames louder than noise floor + 12 dB (minimum -55 dBFS), padded by 200 ms on either side.
 */
export function extractSpeechSamples(audio16k: Float32Array): Float32Array {
  const hop = 480; // 30 ms at 16 kHz
  const numFrames = Math.floor(audio16k.length / hop);
  if (numFrames <= 0) return new Float32Array(0);

  const db = new Float32Array(numFrames);
  for (let f = 0; f < numFrames; f++) {
    let energy = 0;
    const base = f * hop;
    for (let i = base; i < base + hop; i++) {
      const sample = audio16k[i];
      energy += sample * sample;
    }
    db[f] = 10 * Math.log10(energy / hop + 1e-12);
  }

  const sortedDb = Array.from(db).sort((a, b) => a - b);
  const noiseFloor = sortedDb[Math.floor(numFrames * 0.1)] ?? -80;
  const threshold = Math.max(noiseFloor + 12, -55);
  const padFrames = Math.round(0.2 / 0.03);

  const keep = new Uint8Array(numFrames);
  for (let f = 0; f < numFrames; f++) {
    if (db[f] > threshold) {
      const start = Math.max(0, f - padFrames);
      const end = Math.min(numFrames - 1, f + padFrames);
      for (let g = start; g <= end; g++) {
        keep[g] = 1;
      }
    }
  }

  let keptCount = 0;
  for (let f = 0; f < numFrames; f++) {
    keptCount += keep[f];
  }
  const out = new Float32Array(keptCount * hop);
  let offset = 0;
  for (let f = 0; f < numFrames; f++) {
    if (keep[f]) {
      out.set(audio16k.subarray(f * hop, (f + 1) * hop), offset);
      offset += hop;
    }
  }
  return out;
}

export interface LidCandidate {
  lang: string;
  p: number;
}

export interface AutoDetectPackDecision {
  action: 'use_cached' | 'download_and_switch' | 'needs_online_download';
  selectedLang: string;
  packFile: string;
  confidence: number;
}

export function getLanguageDisplayName(tag: string): string {
  const base = tag.split('-')[0].trim().toLowerCase();
  if (!base) return 'Unknown';
  try {
    if (typeof Intl !== 'undefined' && typeof Intl.DisplayNames === 'function') {
      const display = new Intl.DisplayNames(['en'], { type: 'language' }).of(base);
      if (display) return display;
    }
  } catch {
    // fallback below
  }
  return base.toUpperCase();
}

const ENGLISH_CODE_SWITCH_PACKS = new Set([
  'hi-mr-ur.tzf',
  'gu-bn-pa-si-or-as.tzf',
  'ta-te-kn-ml.tzf',
]);

/**
 * Decides which TinyASR pack to use or download based on tinylid predictions,
 * including Hinglish / Indic-English code-switching (preferring packs like hi-mr-ur.tzf
 * when English and Hindi/Marathi/Urdu co-occur so both scripts transcribe in one pass).
 */
export function resolveAutoDetectedPackDecision(params: {
  candidates: LidCandidate[];
  supportedLangToFile: Record<string, string>;
  cachedPackFiles: string[];
  currentPackFile: string | null;
  minConfidence: number;
  allowAutoDownload: boolean;
  isOnline: boolean;
  allowFallbackToTop?: boolean;
}): AutoDetectPackDecision | null {
  const cachedSet = new Set(params.cachedPackFiles.map((f) => f.replace(/\.gz$/i, '')));
  const hasAnyCached = cachedSet.size > 0;
  const supported = params.candidates
    .filter((c) => {
      const base = c.lang.split('-')[0].toLowerCase();
      return c.lang !== 'other' && base in params.supportedLangToFile;
    })
    .sort((a, b) => b.p - a.p);

  if (supported.length === 0) {
    return null;
  }

  // Sum probabilities across languages that share a multilingual TinyASR pack (e.g. hi + mr + ur).
  const packMap = new Map<string, { totalProb: number; topLang: string; topProb: number }>();
  for (const c of supported) {
    const base = c.lang.split('-')[0].toLowerCase();
    const file = params.supportedLangToFile[base];
    const prev = packMap.get(file);
    if (!prev) {
      packMap.set(file, { totalProb: c.p, topLang: base, topProb: c.p });
    } else {
      prev.totalProb += c.p;
      if (c.p > prev.topProb) {
        prev.topLang = base;
        prev.topProb = c.p;
      }
    }
  }

  let best = supported[0];
  let bestBase = best.lang.split('-')[0].toLowerCase();
  let effectiveConfidence = best.p;
  let targetFile = params.supportedLangToFile[bestBase];
  let codeSwitchOverride = false;

  const enCandidate = supported.find((c) => c.lang.split('-')[0].toLowerCase() === 'en');
  const enProb = enCandidate?.p ?? 0;

  // Prefer multilingual Indic code-switching packs (e.g. hi-mr-ur.tzf for Hinglish) only when
  // a single Indic language has a genuine signal alongside non-dominant English. This avoids
  // hijacking Indian-English speech into 6-language packs like gu-bn-pa-si-or-as.tzf when
  // several small noise probabilities sum together.
  let bestCodeSwitchPack: { file: string; totalProb: number; topLang: string; topProb: number } | null =
    null;
  for (const [file, info] of packMap.entries()) {
    if (!ENGLISH_CODE_SWITCH_PACKS.has(file)) continue;
    if (!bestCodeSwitchPack || info.totalProb > bestCodeSwitchPack.totalProb) {
      bestCodeSwitchPack = {
        file,
        totalProb: info.totalProb,
        topLang: info.topLang,
        topProb: info.topProb,
      };
    }
  }

  const minSingleIndicProb =
    bestCodeSwitchPack?.file === 'hi-mr-ur.tzf' ? 0.15 : 0.22;
  const minPackTotalProb =
    bestCodeSwitchPack?.file === 'hi-mr-ur.tzf' ? 0.22 : 0.28;

  if (
    bestCodeSwitchPack &&
    bestBase === 'en' &&
    enProb < 0.72 &&
    bestCodeSwitchPack.topProb >= minSingleIndicProb &&
    bestCodeSwitchPack.totalProb >= minPackTotalProb &&
    enProb + bestCodeSwitchPack.totalProb >= 0.45
  ) {
    bestBase = bestCodeSwitchPack.topLang;
    targetFile = bestCodeSwitchPack.file;
    effectiveConfidence = Math.min(0.99, bestCodeSwitchPack.totalProb + enProb * 0.5);
    codeSwitchOverride = true;
  } else if (
    bestCodeSwitchPack &&
    bestCodeSwitchPack.file === targetFile
  ) {
    // Use summed pack confidence (e.g., hi + ur) when the Indic pack is already winning,
    // and treat Indic-leading Hinglish/mixed speech (e.g. hi=0.31, en=0.12) as a confirmed
    // code-switch so stop-time auto-detect switches off the cached English pack.
    if (bestCodeSwitchPack.totalProb >= best.p) {
      effectiveConfidence = Math.min(0.99, bestCodeSwitchPack.totalProb);
    }
    if (
      bestCodeSwitchPack.topProb >= minSingleIndicProb &&
      enProb >= 0.08 &&
      bestCodeSwitchPack.totalProb + enProb >= 0.4
    ) {
      effectiveConfidence = Math.max(
        effectiveConfidence,
        Math.min(0.99, bestCodeSwitchPack.totalProb + enProb * 0.5)
      );
      codeSwitchOverride = true;
    }
  }

  const isSure = codeSwitchOverride || effectiveConfidence >= params.minConfidence;

  if (!isSure && !(params.allowFallbackToTop && (!hasAnyCached || effectiveConfidence >= 0.4))) {
    return null;
  }

  if (cachedSet.has(targetFile)) {
    return {
      action: 'use_cached',
      selectedLang: bestBase,
      packFile: targetFile,
      confidence: effectiveConfidence,
    };
  }

  if (params.allowAutoDownload && params.isOnline) {
    return {
      action: 'download_and_switch',
      selectedLang: bestBase,
      packFile: targetFile,
      confidence: effectiveConfidence,
    };
  }

  // Offline or auto-download disabled: fall back to a cached pack if one exists,
  // otherwise signal that downloading the detected pack requires internet access.
  if (hasAnyCached && params.currentPackFile && cachedSet.has(params.currentPackFile)) {
    return {
      action: 'use_cached',
      selectedLang: bestBase,
      packFile: params.currentPackFile,
      confidence: effectiveConfidence,
    };
  }

  return {
    action: 'needs_online_download',
    selectedLang: bestBase,
    packFile: targetFile,
    confidence: effectiveConfidence,
  };
}

export type DictationCommitStage = 'recording' | 'transcribing' | 'refining' | 'refined';

/**
 * Ensures text is pasted (or copied to clipboard) strictly once after the
 * full recording finishes transcribing AND local refining is complete.
 */
export function canDeliverDictationText(stage: DictationCommitStage): boolean {
  return stage === 'refined';
}

/**
 * Encodes 16 kHz mono Float32 PCM chunks (including any partial final tail chunk)
 * into a lossless 16-bit PCM WAV byte buffer so zero trailing samples are dropped.
 */
export function encodePcm16kWav(chunks: Float32Array[], sampleRate = 16000): Uint8Array {
  let totalSamples = 0;
  for (let i = 0; i < chunks.length; i++) {
    totalSamples += chunks[i].length;
  }
  const buffer = new ArrayBuffer(44 + totalSamples * 2);
  const view = new DataView(buffer);

  const writeAscii = (offset: number, text: string) => {
    for (let i = 0; i < text.length; i++) {
      view.setUint8(offset + i, text.charCodeAt(i));
    }
  };

  writeAscii(0, 'RIFF');
  view.setUint32(4, 36 + totalSamples * 2, true);
  writeAscii(8, 'WAVEfmt ');
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true); // PCM
  view.setUint16(22, 1, true); // mono
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeAscii(36, 'data');
  view.setUint32(40, totalSamples * 2, true);

  let offset = 44;
  for (let c = 0; c < chunks.length; c++) {
    const chunk = chunks[c];
    for (let i = 0; i < chunk.length; i++) {
      const clamped = Math.max(-1, Math.min(1, chunk[i]));
      view.setInt16(offset, Math.round(clamped * 32767), true);
      offset += 2;
    }
  }

  return new Uint8Array(buffer);
}

/**
 * Gently normalizes quiet microphone recordings (e.g. un-amplified mobile/laptop mics)
 * up toward a 0.5 peak (max 10x gain) before tinylid & Silero VAD so quiet Hindi/other
 * language speech isn't dropped as silence. Leaves silence and loud audio untouched.
 */
export function normalizeQuietPcm16k(
  samples: Float32Array,
  targetPeak = 0.5,
  maxGain = 10
): Float32Array {
  if (samples.length === 0) return samples;
  let peak = 0;
  for (let i = 0; i < samples.length; i++) {
    const abs = Math.abs(samples[i]);
    if (abs > peak) peak = abs;
  }
  if (peak < 0.002 || peak >= 0.25) {
    return samples;
  }
  const gain = Math.min(maxGain, targetPeak / peak);
  const out = new Float32Array(samples.length);
  for (let i = 0; i < samples.length; i++) {
    out[i] = Math.max(-1, Math.min(1, samples[i] * gain));
  }
  return out;
}
