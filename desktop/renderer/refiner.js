// Shared fast local dictation refiner & auto-grammar fixer for TinyFlow Desktop
window.TinyFlowRefiner = {
  refine(rawText, style = "clean", autoGrammar = true) {
    let text = (rawText || "").trim();
    if (!text) return "";
    if (style === "raw") return text;

    // Remove fillers
    text = text
      .replace(/\b(um+|uh+|erm+|like you know)\b/gi, "")
      .replace(/[ \t]+/g, " ")
      .trim();

    if (autoGrammar) {
      const fixes = [
        [/\bdont\b/gi, "don't"],
        [/\bdoesnt\b/gi, "doesn't"],
        [/\bdidnt\b/gi, "didn't"],
        [/\bwont\b/gi, "won't"],
        [/\bcant\b/gi, "can't"],
        [/\bcouldnt\b/gi, "couldn't"],
        [/\bshouldnt\b/gi, "shouldn't"],
        [/\bwouldnt\b/gi, "wouldn't"],
        [/\bisnt\b/gi, "isn't"],
        [/\barent\b/gi, "aren't"],
        [/\bwasnt\b/gi, "wasn't"],
        [/\bwerent\b/gi, "weren't"],
        [/\bhavent\b/gi, "haven't"],
        [/\bhasnt\b/gi, "hasn't"],
        [/\bhadnt\b/gi, "hadn't"],
        [/\btheyre\b/gi, "they're"],
        [/\byoure\b/gi, "you're"],
        [/\bthats\b/gi, "that's"],
        [/\bwhats\b/gi, "what's"],
        [/\bheres\b/gi, "here's"],
        [/\btheres\b/gi, "there's"],
        [/\bim\b/gi, "I'm"],
        [/\bive\b/gi, "I've"],
        [/\balot\b/gi, "a lot"],
      ];
      for (const [rx, rep] of fixes) {
        text = text.replace(rx, (m) => {
          if (rep.startsWith("I")) return rep;
          return m[0] === m[0].toUpperCase() ? rep[0].toUpperCase() + rep.slice(1) : rep;
        });
      }
      text = text
        .replace(/\b(could|would|should|might|must)\s+of\b/gi, "$1 have")
        .replace(/\b(suppose|use)\s+to\b/gi, "$1d to")
        .replace(/\bmore\s+(better|faster|easier|harder|cheaper|closer|simpler)\b/gi, "$1")
        .replace(/\b(he|she|it)\s+(?:are|am)\b/gi, "$1 is")
        .replace(/\b(we|they|you)\s+(?:is|am)\b/gi, "$1 are")
        .replace(/\b(we|they|you)\s+was\b/gi, "$1 were")
        .replace(/\b(he|she|it)\s+don't\b/gi, "$1 doesn't")
        .replace(/\b(I|we|they|you)\s+has\b/gi, "$1 have")
        .replace(/\bi\b/g, "I")
        .replace(/(^|[.!?]\s+)([a-z])/g, (_, a, b) => a + b.toUpperCase());
    }

    if (style === "email") {
      return `Hi,\n\n${text}\n\nBest regards,`;
    }
    if (style === "bullet") {
      const parts = text.split(/(?<=[.!?])\s+|,\s+/).map((s) => s.trim().replace(/\.$/, "")).filter(Boolean);
      if (parts.length > 1) return parts.map((p) => `• ${p[0].toUpperCase()}${p.slice(1)}`).join("\n");
    }
    if (!/[.!?:]$/.test(text)) text += ".";
    return text[0].toUpperCase() + text.slice(1);
  },
};
