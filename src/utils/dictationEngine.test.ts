import test from 'node:test';
import assert from 'node:assert/strict';
import {
  applySnippetsAndVocabulary,
  assembleTinyAsrTranscript,
  canDeliverDictationText,
  clampTransparency,
  cleanTranscriptResponse,
  computeBubbleAnchor,
  computeBubbleGlassTokens,
  computeSnapEdge,
  countWords,
  encodePcm16kWav,
  extractSpeechSamples,
  filterHistoryEntries,
  formatDictationLocally,
  getLanguageDisplayName,
  isEditableInputDescriptor,
  normalizeAudioMimeType,
  normalizeQuietPcm16k,
  resolveAutoDetectedPackDecision,
  resolveDictationDeliveryAction,
  resolveTinyAsrModelUrl,
  shouldShowFloatingBubble,
} from './dictationEngine';
import type { DictationEntry, LibrarySnippet, VocabularyTerm } from '../types/tinyflow';

test('normalizeAudioMimeType strips codec params and normalizes aliases', () => {
  assert.equal(normalizeAudioMimeType('audio/webm;codecs=opus'), 'audio/webm');
  assert.equal(normalizeAudioMimeType('audio/ogg; codecs=opus'), 'audio/ogg');
  assert.equal(normalizeAudioMimeType('audio/x-wav'), 'audio/wav');
  assert.equal(normalizeAudioMimeType('audio/m4a'), 'audio/mp4');
  assert.equal(normalizeAudioMimeType(''), 'audio/webm');
});

test('cleanTranscriptResponse filters silence placeholders and keeps real speech', () => {
  assert.equal(cleanTranscriptResponse('[silence]'), '');
  assert.equal(cleanTranscriptResponse('  (No speech)  '), '');
  assert.equal(cleanTranscriptResponse('  "Hello TinyFlow team"  '), 'Hello TinyFlow team');
});

test('isEditableInputDescriptor detects text inputs and ignores sliders/buttons', () => {
  assert.equal(isEditableInputDescriptor({ tagName: 'TEXTAREA' }), true);
  assert.equal(isEditableInputDescriptor({ tagName: 'INPUT', inputType: 'text' }), true);
  assert.equal(isEditableInputDescriptor({ tagName: 'INPUT', inputType: 'search' }), true);
  assert.equal(isEditableInputDescriptor({ tagName: 'INPUT', inputType: 'range' }), false);
  assert.equal(isEditableInputDescriptor({ tagName: 'BUTTON' }), false);
  assert.equal(isEditableInputDescriptor({ tagName: 'TEXTAREA', readOnly: true }), false);
  assert.equal(isEditableInputDescriptor({ tagName: 'DIV', isContentEditable: true }), true);
});

test('shouldShowFloatingBubble shows only when cursor is active when cursor-only mode is on', () => {
  assert.equal(
    shouldShowFloatingBubble({
      overlayEnabled: true,
      onlyShowOnTextCursor: true,
      isCursorActive: false,
      bubblePhase: 'collapsed',
    }),
    false
  );
  assert.equal(
    shouldShowFloatingBubble({
      overlayEnabled: true,
      onlyShowOnTextCursor: true,
      isCursorActive: true,
      bubblePhase: 'collapsed',
    }),
    true
  );
  assert.equal(
    shouldShowFloatingBubble({
      overlayEnabled: true,
      onlyShowOnTextCursor: true,
      isCursorActive: false,
      bubblePhase: 'listening',
    }),
    true
  );
  assert.equal(
    shouldShowFloatingBubble({
      overlayEnabled: false,
      onlyShowOnTextCursor: false,
      isCursorActive: true,
      bubblePhase: 'collapsed',
    }),
    false
  );
});

test('resolveDictationDeliveryAction inserts when writing target is active and copies when gone', () => {
  assert.equal(
    resolveDictationDeliveryAction({ hasActiveWritingTarget: true }),
    'insert_at_cursor'
  );
  assert.equal(
    resolveDictationDeliveryAction({ hasActiveWritingTarget: false }),
    'copy_to_clipboard'
  );
});

test('clampTransparency enforces 0..75 range and default fallback', () => {
  assert.equal(clampTransparency(-10), 0);
  assert.equal(clampTransparency(20), 20);
  assert.equal(clampTransparency(75), 75);
  assert.equal(clampTransparency(120), 75);
  assert.equal(clampTransparency(Number.NaN), 20);
});

test('computeBubbleGlassTokens lowers opacity as transparency increases', () => {
  const opaque = computeBubbleGlassTokens(0);
  const defaultGlass = computeBubbleGlassTokens(20);
  const sheer = computeBubbleGlassTokens(75);
  assert.ok(opaque.topAlpha > defaultGlass.topAlpha);
  assert.ok(defaultGlass.topAlpha > sheer.topAlpha);
  assert.ok(sheer.bottomAlpha >= 0.2);
});

test('computeSnapEdge docks strictly to left or right edge', () => {
  assert.equal(computeSnapEdge(120, 400), 'left');
  assert.equal(computeSnapEdge(250, 400), 'right');
  assert.equal(computeSnapEdge(199, 400), 'left');
  assert.equal(computeSnapEdge(200, 400), 'right');
});

test('computeBubbleAnchor expands right-docked pills leftward without right-edge clipping', () => {
  const containerWidth = 390;
  const collapsed = computeBubbleAnchor({
    dockEdge: 'right',
    isExpanded: false,
    containerWidth,
  });
  const expanded = computeBubbleAnchor({
    dockEdge: 'right',
    isExpanded: true,
    containerWidth,
  });

  // Right edge of both collapsed orb and expanded pill must stay aligned at containerWidth - inset
  assert.equal(collapsed.left + collapsed.width, containerWidth - 14);
  assert.equal(expanded.left + expanded.width, containerWidth - 14);
  assert.ok(expanded.left < collapsed.left);
  assert.equal(expanded.anchorOrigin, 'right center');
});

test('computeBubbleAnchor expands left-docked pills rightward', () => {
  const leftExpanded = computeBubbleAnchor({
    dockEdge: 'left',
    isExpanded: true,
    containerWidth: 390,
  });
  assert.equal(leftExpanded.left, 14);
  assert.equal(leftExpanded.anchorOrigin, 'left center');
});

test('applySnippetsAndVocabulary expands enabled triggers and normalizes terms', () => {
  const snippets: LibrarySnippet[] = [
    { id: '1', trigger: 'insert calendar link', expansion: 'https://cal.tinyflow.app/alex', enabled: true },
    { id: '2', trigger: 'disabled trigger', expansion: 'SKIP', enabled: false },
  ];
  const vocab: VocabularyTerm[] = [
    { id: 'v1', term: 'TinyFlow', phoneticHint: 'tiny flow' },
  ];
  const out = applySnippetsAndVocabulary(
    'welcome to tiny flow please insert calendar link and disabled trigger',
    snippets,
    vocab
  );
  assert.equal(
    out,
    'welcome to TinyFlow please https://cal.tinyflow.app/alex and disabled trigger'
  );
});

test('formatDictationLocally strips filler words and punctuates', () => {
  const out = formatDictationLocally({
    rawText: 'um let us ship the tiny flow release tomorrow morning',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [{ id: '1', term: 'TinyFlow', phoneticHint: 'tiny flow' }],
  });
  assert.equal(out, 'Let us ship the TinyFlow release tomorrow morning.');
  assert.equal(countWords(out), 8);
});

test('formatDictationLocally splits multi-sentence notes when tinypar is enabled', () => {
  const out = formatDictationLocally({
    rawText: 'First sentence. Second sentence. Third sentence. Fourth sentence.',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    splitParagraphs: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(out, 'First sentence. Second sentence.\n\nThird sentence. Fourth sentence.');
});

test('formatDictationLocally formats numbered points and ordinals cleanly', () => {
  const pointsOut = formatDictationLocally({
    rawText: 'Here is the plan point one check auth point two run tests point three deploy app',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(pointsOut, 'Here is the plan:\n1. Check auth\n2. Run tests\n3. Deploy app');

  const ordinalOut = formatDictationLocally({
    rawText: 'first open the app second click the mic third speak clearly',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(ordinalOut, '1. Open the app\n2. Click the mic\n3. Speak clearly');
});

test('formatDictationLocally formats explicit bullet cues, comma action items, and paragraph breaks', () => {
  const bulletCueOut = formatDictationLocally({
    rawText: 'agenda bullet review roadmap bullet assign owners bullet ship release',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(bulletCueOut, 'Agenda:\n• Review roadmap\n• Assign owners\n• Ship release');

  const commaBullets = formatDictationLocally({
    rawText: 'buy oat milk, call Maya, and book the flight',
    styleName: 'Bullet Action Items',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(commaBullets, '• Buy oat milk\n• Call Maya\n• Book the flight');

  const paraCueOut = formatDictationLocally({
    rawText: 'first line summary new paragraph second paragraph details',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(paraCueOut, 'First line summary.\n\nSecond paragraph details.');
});

test('formatDictationLocally resolves Wispr Flow-style self-corrections ("sorry not this but that")', () => {
  assert.equal(
    formatDictationLocally({
      rawText: 'meet on Tuesday sorry not Tuesday but Wednesday at 3 PM',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'Meet on Wednesday at 3 PM.'
  );

  assert.equal(
    formatDictationLocally({
      rawText: 'send the deck to John sorry not this but Sarah',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'Send the deck to Sarah.'
  );

  assert.equal(
    formatDictationLocally({
      rawText: 'push launch to Friday, scratch that, keep it on Thursday',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'Keep it on Thursday.'
  );

  assert.equal(
    formatDictationLocally({
      rawText: 'let us grab lunch, actually no, let us grab coffee',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'Let us grab coffee.'
  );

  assert.equal(
    formatDictationLocally({
      rawText: 'call John, sorry not John, call David and i will join at 4 pm',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'Call David and I will join at 4 PM.'
  );

  assert.equal(
    formatDictationLocally({
      rawText: 'the the team flew to New York sorry not this but San Francisco. i am ready',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'The team flew to San Francisco. I am ready.'
  );
});

test('formatDictationLocally preserves every word in normal sentences containing "not" and "make it"', () => {
  assert.equal(
    formatDictationLocally({
      rawText: 'I did not go to the office yesterday and we need to make it fast so it is not missing words',
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    }),
    'I did not go to the office yesterday and we need to make it fast so it is not missing words.'
  );
});

test('formatDictationLocally auto-formats emails with nested points and comma lists without style switching', () => {
  const emailWithPoints = formatDictationLocally({
    rawText:
      'hi Maya here is the update point one design is done point two API is ready point three deploy tomorrow best regards Alex',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(
    emailWithPoints,
    'Hi Maya,\n\nHere is the update:\n1. Design is done\n2. API is ready\n3. Deploy tomorrow\n\nBest regards,\nAlex'
  );

  const punctuatedEmailPoints = formatDictationLocally({
    rawText:
      'Hi Maya, let us meet on Tuesday. Sorry, not this, but Wednesday. Point one, review design. Point two, ship release. Best regards, Alex.',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(
    punctuatedEmailPoints,
    'Hi Maya,\n\nLet us meet on Wednesday.\n1. Review design\n2. Ship release\n\nBest regards,\nAlex'
  );

  const tinyAsrCommaGreeting = formatDictationLocally({
    rawText: 'Hi, Maya. Let us meet on Wednesday. Best regards, Alex.',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(
    tinyAsrCommaGreeting,
    'Hi Maya,\n\nLet us meet on Wednesday.\n\nBest regards,\nAlex'
  );

  const autoCommaList = formatDictationLocally({
    rawText: 'buy oat milk, call Maya, and book the flight',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(autoCommaList, '• Buy oat milk\n• Call Maya\n• Book the flight');
});

test('filterHistoryEntries filters by query and style', () => {
  const entries: DictationEntry[] = [
    {
      id: '1',
      createdAt: '2026-12-30T09:10:00Z',
      durationSec: 12,
      rawText: 'meet at noon',
      refinedText: 'Meet at noon near the studio.',
      styleName: 'Clean Notes',
      modelName: 'Gemini 2.5 Flash',
      wordCount: 6,
    },
    {
      id: '2',
      createdAt: '2026-12-30T08:00:00Z',
      durationSec: 8,
      rawText: 'send quarterly report',
      refinedText: 'Hi,\n\nSend quarterly report.\n\nBest regards,',
      styleName: 'Email Draft',
      modelName: 'Gemini 2.5 Flash',
      wordCount: 6,
    },
  ];

  assert.equal(filterHistoryEntries(entries, '', 'All').length, 2);
  assert.equal(filterHistoryEntries(entries, 'quarterly', 'All').length, 1);
  assert.equal(filterHistoryEntries(entries, '', 'Clean Notes').length, 1);
  assert.equal(filterHistoryEntries(entries, 'nonexistent', 'All').length, 0);
});

test('resolveTinyAsrModelUrl targets official HuggingFace models/ directory with .gz suffix', () => {
  assert.equal(
    resolveTinyAsrModelUrl('en-ru-uk.tzf'),
    'https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-ru-uk.tzf.gz'
  );
  assert.equal(
    resolveTinyAsrModelUrl('/silero_vad.onnx.gz'),
    'https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz'
  );
});

test('assembleTinyAsrTranscript joins committed paragraphs, joined tokens, and open/tail words accurately', () => {
  const full = assembleTinyAsrTranscript(
    [
      [
        { text: 'Hello' },
        { text: 'world.' },
        { text: '\n\n' },
        { text: 'Point' },
        { text: 'one,' },
      ],
    ],
    [{ text: 'sub' }, { text: 'word', join: true }],
    [{ text: 'next' }]
  );
  assert.equal(full, 'Hello world.\n\nPoint one, subword next');
});

test('extractSpeechSamples retains louder speech frames and filters silent regions', () => {
  const sampleRate = 16000;
  const totalSamples = sampleRate * 2; // 2 seconds
  const pcm = new Float32Array(totalSamples);
  // First 1s: silence; Second 1s: 440Hz tone at 0.2 amplitude
  for (let i = sampleRate; i < totalSamples; i++) {
    pcm[i] = 0.2 * Math.sin((2 * Math.PI * 440 * i) / sampleRate);
  }
  const speech = extractSpeechSamples(pcm);
  assert.ok(speech.length >= sampleRate * 0.9, 'Expected speech portion kept');
  assert.ok(speech.length < totalSamples * 0.75, 'Expected leading silence trimmed');
});

test('resolveAutoDetectedPackDecision downloads detected language when user has zero cached packs', () => {
  const langMap = {
    en: 'en-ru-uk.tzf',
    hi: 'hi-mr-ur.tzf',
    es: 'en-es-it-pt.tzf',
    fr: 'fr-de.tzf',
  };

  // Zero packs downloaded + sure Hindi detection -> downloads hi-mr-ur.tzf instead of English
  const zeroPackSure = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'hi', p: 0.93 },
      { lang: 'en', p: 0.04 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: [],
    currentPackFile: null,
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.deepEqual(zeroPackSure, {
    action: 'download_and_switch',
    selectedLang: 'hi',
    packFile: 'hi-mr-ur.tzf',
    confidence: 0.93,
  });

  // Zero packs downloaded + unsure short clip on Stop -> picks likeliest supported language
  const zeroPackFallback = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'other', p: 0.5 },
      { lang: 'es', p: 0.34 },
      { lang: 'en', p: 0.16 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: [],
    currentPackFile: null,
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
    allowFallbackToTop: true,
  });
  assert.deepEqual(zeroPackFallback, {
    action: 'download_and_switch',
    selectedLang: 'es',
    packFile: 'en-es-it-pt.tzf',
    confidence: 0.34,
  });

  // Zero packs downloaded + offline -> surfaces needs_online_download cleanly
  const zeroPackOffline = resolveAutoDetectedPackDecision({
    candidates: [{ lang: 'fr', p: 0.9 }],
    supportedLangToFile: langMap,
    cachedPackFiles: [],
    currentPackFile: null,
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: false,
  });
  assert.equal(zeroPackOffline?.action, 'needs_online_download');
  assert.equal(zeroPackOffline?.packFile, 'fr-de.tzf');

  // Cached English pack + sure French detection while online -> downloads fr-de.tzf
  const switchPack = resolveAutoDetectedPackDecision({
    candidates: [{ lang: 'fr', p: 0.88 }],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(switchPack?.action, 'download_and_switch');
  assert.equal(switchPack?.packFile, 'fr-de.tzf');

  // Cached English pack + moderate-confidence Hindi with allowFallbackToTop -> still downloads hi-mr-ur.tzf
  const switchHindi = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'hi', p: 0.52 },
      { lang: 'en', p: 0.25 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
    allowFallbackToTop: true,
  });
  assert.equal(switchHindi?.action, 'download_and_switch');
  assert.equal(switchHindi?.packFile, 'hi-mr-ur.tzf');

  // Cached English pack + English speech -> reuses cached pack without downloading
  const keepCachedEnglish = resolveAutoDetectedPackDecision({
    candidates: [{ lang: 'en', p: 0.91 }],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(keepCachedEnglish?.action, 'use_cached');
  assert.equal(keepCachedEnglish?.packFile, 'en-ru-uk.tzf');

  assert.equal(getLanguageDisplayName('hi'), 'Hindi');
  assert.equal(getLanguageDisplayName('en-US'), 'English');
});

test('canDeliverDictationText allows paste/copy strictly after refining completes', () => {
  assert.equal(canDeliverDictationText('recording'), false);
  assert.equal(canDeliverDictationText('transcribing'), false);
  assert.equal(canDeliverDictationText('refining'), false);
  assert.equal(canDeliverDictationText('refined'), true);
});

test('encodePcm16kWav preserves every sample including partial final tail chunks', () => {
  const chunkA = new Float32Array([0, 0.5, -0.5]);
  const tailChunk = new Float32Array([1, -1, 0.25, 0]);
  const wav = encodePcm16kWav([chunkA, tailChunk], 16000);
  const view = new DataView(wav.buffer, wav.byteOffset, wav.byteLength);

  // 44-byte RIFF header + 7 * 2-byte PCM samples
  assert.equal(wav.byteLength, 44 + 7 * 2);
  assert.equal(String.fromCharCode(...wav.slice(0, 4)), 'RIFF');
  assert.equal(String.fromCharCode(...wav.slice(8, 12)), 'WAVE');
  assert.equal(view.getUint32(24, true), 16000);
  assert.equal(view.getUint32(40, true), 14);
  // Check tail sample amplitudes were preserved without truncation
  assert.equal(view.getInt16(44 + 3 * 2, true), 32767);
  assert.equal(view.getInt16(44 + 4 * 2, true), -32767);
});

test('normalizeQuietPcm16k boosts quiet speech safely without amplifying silence or loud clips', () => {
  const quiet = new Float32Array([0, 0.02, -0.04, 0.01]);
  const boosted = normalizeQuietPcm16k(quiet);
  const boostedPeak = Math.max(...Array.from(boosted, (v) => Math.abs(v)));
  assert.ok(boostedPeak > 0.35 && boostedPeak <= 0.51, `expected boosted peak near 0.4-0.5, got ${boostedPeak}`);

  const silence = new Float32Array([0, 0.0005, -0.0005]);
  assert.deepEqual(normalizeQuietPcm16k(silence), silence);

  const loud = new Float32Array([0, 0.6, -0.4]);
  assert.deepEqual(normalizeQuietPcm16k(loud), loud);
});

test('resolveAutoDetectedPackDecision prefers hi-mr-ur.tzf for Hindi-English (Hinglish) code-switching', () => {
  const langMap = {
    en: 'en-ru-uk.tzf',
    hi: 'hi-mr-ur.tzf',
    mr: 'hi-mr-ur.tzf',
    ur: 'hi-mr-ur.tzf',
  };

  // English-opening Hinglish: en=0.58, hi=0.24, ur=0.014 -> routes to hi-mr-ur.tzf so both scripts transcribe!
  const enStartHinglish = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.581 },
      { lang: 'hi', p: 0.237 },
      { lang: 'ur', p: 0.014 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(enStartHinglish?.action, 'download_and_switch');
  assert.equal(enStartHinglish?.packFile, 'hi-mr-ur.tzf');
  assert.equal(enStartHinglish?.selectedLang, 'hi');

  // Split 50/50 Hinglish where en alone leads (0.274) but hi+ur=0.271 -> routes to hi-mr-ur.tzf
  const splitHinglish = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.274 },
      { lang: 'hi', p: 0.185 },
      { lang: 'ur', p: 0.086 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(splitHinglish?.action, 'download_and_switch');
  assert.equal(splitHinglish?.packFile, 'hi-mr-ur.tzf');

  // Pure English stays on en-ru-uk.tzf
  const pureEnglish = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.93 },
      { lang: 'hi', p: 0.01 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(pureEnglish?.action, 'use_cached');
  assert.equal(pureEnglish?.packFile, 'en-ru-uk.tzf');

  // Casual Hinglish greeting without a spoken sign-off should not invent "Best regards,"
  const casualHinglish = formatDictationLocally({
    rawText: 'Hello guys, मैं अभी office जा रहा हूँ, we will finish the final update tomorrow morning.',
    styleName: 'Clean Notes',
    autoPunctuation: true,
    smartFormatting: true,
    snippets: [],
    vocabulary: [],
  });
  assert.equal(
    casualHinglish,
    'Hello guys, मैं अभी office जा रहा हूँ, we will finish the final update tomorrow morning.'
  );
});

test('Indian-English residual Indic noise stays on en-ru-uk.tzf instead of switching to Gujarati/Assamese', () => {
  const langMap = {
    en: 'en-ru-uk.tzf',
    hi: 'hi-mr-ur.tzf',
    mr: 'hi-mr-ur.tzf',
    ur: 'hi-mr-ur.tzf',
    gu: 'gu-bn-pa-si-or-as.tzf',
    bn: 'gu-bn-pa-si-or-as.tzf',
    pa: 'gu-bn-pa-si-or-as.tzf',
    si: 'gu-bn-pa-si-or-as.tzf',
    or: 'gu-bn-pa-si-or-as.tzf',
    as: 'gu-bn-pa-si-or-as.tzf',
    ta: 'ta-te-kn-ml.tzf',
    te: 'ta-te-kn-ml.tzf',
    kn: 'ta-te-kn-ml.tzf',
    ml: 'ta-te-kn-ml.tzf',
  };

  // Observed real tinylid probabilities on Indian-English economics audio (MPC passage)
  const mpcIndianEnglish = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.434 },
      { lang: 'as', p: 0.124 },
      { lang: 'gu', p: 0.066 },
      { lang: 'hi', p: 0.032 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
    allowFallbackToTop: true,
  });
  assert.equal(mpcIndianEnglish?.packFile, 'en-ru-uk.tzf');
  assert.equal(mpcIndianEnglish?.selectedLang, 'en');

  // Subtle Hinglish where Hindi is 0.16 + Urdu 0.06 alongside English 0.55 still routes to hi-mr-ur.tzf
  const subtleHinglish = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.55 },
      { lang: 'hi', p: 0.16 },
      { lang: 'ur', p: 0.06 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(subtleHinglish?.action, 'download_and_switch');
  assert.equal(subtleHinglish?.packFile, 'hi-mr-ur.tzf');

  // Hindi-leading mixed English+Hindi observed on live mic switch (en->hi without long pause)
  const hiLeadingMix = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'hi', p: 0.308 },
      { lang: 'en', p: 0.119 },
      { lang: 'sv', p: 0.098 },
      { lang: 'fi', p: 0.08 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.55,
    allowAutoDownload: true,
    isOnline: true,
    allowFallbackToTop: true,
  });
  assert.equal(hiLeadingMix?.action, 'download_and_switch');
  assert.equal(hiLeadingMix?.packFile, 'hi-mr-ur.tzf');
  assert.equal(hiLeadingMix?.selectedLang, 'hi');

  // Spread noise across multiple Indic languages must not hijack English
  const spreadNoise = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.62 },
      { lang: 'gu', p: 0.12 },
      { lang: 'hi', p: 0.08 },
      { lang: 'bn', p: 0.05 },
      { lang: 'ta', p: 0.04 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(spreadNoise?.packFile, 'en-ru-uk.tzf');
  assert.equal(spreadNoise?.selectedLang, 'en');

  // Genuine Gujarati-English code-switch still routes to gu-bn-pa-si-or-as.tzf
  const realGujlish = resolveAutoDetectedPackDecision({
    candidates: [
      { lang: 'en', p: 0.52 },
      { lang: 'gu', p: 0.28 },
      { lang: 'hi', p: 0.02 },
    ],
    supportedLangToFile: langMap,
    cachedPackFiles: ['en-ru-uk.tzf'],
    currentPackFile: 'en-ru-uk.tzf',
    minConfidence: 0.6,
    allowAutoDownload: true,
    isOnline: true,
  });
  assert.equal(realGujlish?.action, 'download_and_switch');
  assert.equal(realGujlish?.packFile, 'gu-bn-pa-si-or-as.tzf');
  assert.equal(realGujlish?.selectedLang, 'gu');
});

test('formatDictationLocally formats math expressions and repairs "equals 2X" fusion safely', () => {
  const fmt = (rawText: string) =>
    formatDictationLocally({
      rawText,
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    });

  // Exact user repro: "2 plus 2 equals 24." -> "2 + 2 = 4"
  assert.equal(fmt('2 plus 2 equals 24.'), '2 + 2 = 4');
  assert.equal(fmt('two plus two equals to four'), '2 + 2 = 4');
  assert.equal(fmt('5 minus 5 equals 20'), '5 - 5 = 0');
  assert.equal(fmt('3 times 3 equals 29'), '3 × 3 = 9');
  assert.equal(fmt('8 divided by 2 equals 24'), '8 ÷ 2 = 4');

  // True 24 and true 20.6 / 20 must NEVER be altered!
  assert.equal(fmt('12 plus 12 equals 24'), '12 + 12 = 24');
  assert.equal(fmt('206 divided by 10 equals 20.6'), '206 ÷ 10 = 20.6');
  assert.equal(fmt('100 divided by 5 equals 20'), '100 ÷ 5 = 20');

  // Exact user decimal repros: "MPC = 120 ÷ 200 = 20.6." & "MPC = 120 divide by 200 equals 20.6."
  assert.equal(fmt('MPC = 120 ÷ 200 = 20.6.'), 'MPC = 120 ÷ 200 = 0.6');
  assert.equal(fmt('MPC = 120 divide by 200 equals 20.6.'), 'MPC = 120 ÷ 200 = 0.6');
  assert.equal(fmt('MPC equals to 120 divided by 200 equals 20.6'), 'MPC = 120 ÷ 200 = 0.6');

  // Economics ratios repair "equals 20 / 20.9 / 21" and separated "= 2 0.9", while general variables keep 20 / 20.9
  assert.equal(
    fmt('If change in S equals to 0, then MPC equals 21.'),
    'If change in S = 0, then MPC = 1.'
  );
  assert.equal(fmt('MPC = 20.9'), 'MPC = 0.9.');
  assert.equal(fmt('MPC = 2 0.9'), 'MPC = 0.9.');
  assert.equal(fmt('2 + 2 = 2 4'), '2 + 2 = 4');
  assert.equal(fmt('Let x equals 20.'), 'Let x = 20.');
  assert.equal(fmt('Let x equals 20.9.'), 'Let x = 20.9.');

  // Normal English prose must remain completely untouched
  assert.equal(
    fmt('We finished the launch plus we updated the roadmap.'),
    'We finished the launch plus we updated the roadmap.'
  );
});

test('formatDictationLocally fixes common grammar errors offline without harming valid English', () => {
  const fmt = (rawText: string) =>
    formatDictationLocally({
      rawText,
      styleName: 'Clean Notes',
      autoPunctuation: true,
      smartFormatting: true,
      snippets: [],
      vocabulary: [],
    });

  // Exact user example + core subject-verb agreement
  assert.equal(fmt('he are good'), 'He is good.');
  assert.equal(fmt('she am ready to go'), 'She is ready to go.');
  assert.equal(fmt('they is coming tomorrow'), 'They are coming tomorrow.');
  assert.equal(fmt('we was at the office'), 'We were at the office.');
  assert.equal(fmt('I is happy today'), 'I am happy today.');
  assert.equal(fmt('he dont like it'), "He doesn't like it.");
  assert.equal(fmt('she have a meeting'), 'She has a meeting.');
  assert.equal(fmt('they has finished'), 'They have finished.');
  assert.equal(fmt("he didn't went there"), "He didn't go there.");

  // Indefinite articles with phonetic exceptions preserved
  assert.equal(fmt('this is a apple and a hour ago'), 'This is an apple and an hour ago.');
  assert.equal(fmt('she is a university student and a user'), 'She is a university student and a user.');
  assert.equal(fmt('we bought an book'), 'We bought a book.');

  // Valid English modals/subjunctive/acronyms stay untouched
  assert.equal(fmt('he will have the report soon'), 'He will have the report soon.');
  assert.equal(fmt('we built an LLM prototype'), 'We built an LLM prototype.');
  assert.equal(fmt('if he were here we would start'), 'If he were here we would start.');
});
