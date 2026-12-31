import 'dotenv/config';
import express from 'express';
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';
import { GoogleGenAI } from '@google/genai';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.PORT || 3000);

function getGeminiClient(): GoogleGenAI | null {
  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey || apiKey === 'MY_GEMINI_API_KEY') {
    return null;
  }
  return new GoogleGenAI({
    apiKey,
    httpOptions: { headers: { 'User-Agent': 'aistudio-build' } },
  });
}

function getAudioGeminiClient(): GoogleGenAI | null {
  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey || apiKey === 'MY_GEMINI_API_KEY') {
    return null;
  }
  // Audio transcription requires v1beta endpoint per SDK guidelines
  return new GoogleGenAI({
    apiKey,
    apiVersion: 'v1beta',
    httpOptions: { headers: { 'User-Agent': 'aistudio-build' } },
  });
}

const aiClient = getGeminiClient();
const audioAiClient = getAudioGeminiClient();
let transcribeCooldownUntil = 0;

async function createServer() {
  const app = express();
  app.use(express.json({ limit: '15mb' }));

  app.post('/api/transcribe', async (req, res) => {
    try {
      const { audioBase64, mimeType } = req.body as {
        audioBase64?: string;
        mimeType?: string;
      };

      if (!audioBase64 || typeof audioBase64 !== 'string' || audioBase64.length < 16) {
        res.status(400).json({ error: 'Recorded audio payload is required.' });
        return;
      }

      const audioClient = audioAiClient ?? getAudioGeminiClient();
      const fastClient = aiClient ?? getGeminiClient();
      if (!audioClient && !fastClient) {
        res.status(503).json({
          error: 'GEMINI_API_KEY is not configured in environment secrets.',
        });
        return;
      }

      const cleanMime =
        typeof mimeType === 'string' && mimeType.startsWith('audio/')
          ? mimeType.split(';')[0].trim().toLowerCase()
          : 'audio/webm';

      const transcribePrompt =
        'Transcribe all spoken words verbatim in the exact language spoken (auto-detect the language, do not translate). ' +
        'Return ONLY the spoken words. If there is only silence or no intelligible speech, return an empty string.';

      if (audioClient && Date.now() >= transcribeCooldownUntil) {
        try {
          const interaction = await audioClient.interactions.create(
            {
              model: 'gemini-3.5-transcribe',
              input: [
                {
                  type: 'audio',
                  data: audioBase64,
                  mime_type: cleanMime,
                },
                {
                  type: 'text',
                  text: transcribePrompt,
                },
              ],
              store: false,
            },
            { maxRetries: 0, signal: AbortSignal.timeout(8000) }
          );

          const rawText = (interaction.output_text ?? '').trim();
          res.json({ rawText, modelUsed: 'gemini-3.5-transcribe' });
          return;
        } catch (err) {
          const status =
            typeof err === 'object' && err !== null && 'status' in err
              ? Number((err as { status?: number }).status)
              : 0;
          const msg = err instanceof Error ? err.message : '';
          if (status === 429 || msg.includes('429') || msg.toLowerCase().includes('rate limit')) {
            // Avoid hitting rate-limited quota repeatedly; fall back immediately for 15 minutes
            transcribeCooldownUntil = Date.now() + 15 * 60_000;
          }
          if (!fastClient) throw err;
        }
      }

      // Fast low-latency multimodal transcription fallback (~1s)
      const fallbackInteraction = await (fastClient ?? audioClient)!.interactions.create(
        {
          model: 'gemini-3.5-flash-lite',
          input: [
            {
              type: 'audio',
              data: audioBase64,
              mime_type: cleanMime,
            },
            {
              type: 'text',
              text: transcribePrompt,
            },
          ],
          store: false,
        },
        { maxRetries: 1, signal: AbortSignal.timeout(10000) }
      );

      const rawText = (fallbackInteraction.output_text ?? '').trim();
      res.json({ rawText, modelUsed: 'gemini-3.5-flash-lite' });
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Failed to transcribe voice audio.';
      res.status(500).json({ error: message });
    }
  });

  app.post('/api/refine', async (req, res) => {
    try {
      const { rawText, styleName, styleInstruction, modelId, autoPunctuation, smartFormatting } =
        req.body as {
          rawText?: string;
          styleName?: string;
          styleInstruction?: string;
          modelId?: string;
          autoPunctuation?: boolean;
          smartFormatting?: boolean;
        };

      if (!rawText || typeof rawText !== 'string' || !rawText.trim()) {
        res.status(400).json({ error: 'rawText is required' });
        return;
      }

      const ai = aiClient ?? getGeminiClient();
      if (!ai) {
        res.status(503).json({
          error: 'GEMINI_API_KEY is not configured in environment secrets.',
        });
        return;
      }

      const targetModel =
        modelId === 'gemini-2.5-flash-lite' ? 'gemini-3.5-flash-lite' : 'gemini-helium';

      const systemInstruction = [
        'You are an expert Wispr Flow-grade voice dictation editor and structural formatter.',
        'Keep the exact spoken language of the input (never translate to another language).',
        'Remove spoken filler hesitations (such as um, uh, er, like you know) unless Target style is Raw Transcript.',
        'CRITICAL WISPR FLOW RULES (apply whenever Target style is not Raw Transcript):',
        '1. Self-Correction & Backtracking: When the speaker corrects themselves mid-sentence (e.g. "meet on Tuesday sorry not Tuesday but Wednesday", "send to John, sorry not this, Sarah", "at 2pm wait no 3pm", "actually no...", "I mean...", "make that...", "scratch that..."), cleanly replace the retracted words with the corrected version so NO retracted phrasing or correction cues ("sorry", "not this", "wait no", "scratch that") remain.',
        '2. Auto-Detect Intent Without Style Switching: Do NOT wait for the user to pick a specific style button. Automatically detect the natural structure of what was spoken:',
        '   - Email intent (greeting like "Hi/Hey/Dear [Name]" or closing like "Best regards/Thanks/Sincerely"): Format with greeting on line 1, blank line, structured body (keeping any numbered points or bullets inside the email body!), blank line, and sign-off.',
        '   - Numbered points & steps ("point one / point two", "number one / number two", "step one / step two", "first / second / third"): Format as "1. ...\n2. ...\n3. ..." with any intro line above ending in ":".',
        '   - Bullet lists ("bullet", "bullet point", tasks/items/checklists, or 3+ comma/conjunction-separated tasks): Format each item on its own line starting with "• ".',
        '   - Longer notes / sections: Add short standalone headings (no markdown #) or clean blank-line paragraphs.',
        '3. Spoken Layout Cues: Honor "new line" and "new paragraph".',
        `Target style hint: ${styleName || 'Clean Notes'}.`,
        styleInstruction ? `Style guidance: ${styleInstruction}` : '',
        autoPunctuation !== false ? 'Apply accurate punctuation, dates, times, numbers, and sentence casing.' : '',
        smartFormatting !== false ? 'Actively structure points, bullets, emails, headings, and paragraphs automatically.' : '',
        'Return ONLY the final formatted plain text (use "• " for bullets and "1. " for numbered points; do NOT output markdown symbols like **, ##, or ```).',
      ]
        .filter(Boolean)
        .join('\n');

      const interaction = await ai.interactions.create(
        {
          model: targetModel,
          input: rawText.trim(),
          system_instruction: systemInstruction,
          generation_config: {
            thinking_level: targetModel === 'gemini-helium' ? 'low' : undefined,
          },
          store: false,
        },
        { maxRetries: 0, signal: AbortSignal.timeout(5500) }
      );

      const refinedText = interaction.output_text?.trim();
      if (!refinedText) {
        res.status(502).json({ error: 'Empty output from Gemini refinement model.' });
        return;
      }

      res.json({ refinedText, modelUsed: targetModel });
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Failed to refine dictation.';
      res.status(500).json({ error: message });
    }
  });

  if (process.env.NODE_ENV === 'production') {
    const distPath = path.resolve(__dirname, 'dist');
    app.use(express.static(distPath));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distPath, 'index.html'));
    });
  } else {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  }

  app.listen(PORT, '0.0.0.0', () => {
    const distExists = fs.existsSync(path.resolve(__dirname, 'dist'));
    console.log(`TinyFlow server listening on http://localhost:${PORT} (dist=${distExists})`);
  });
}

createServer();
