// Shared fast local dictation refiner, spoken punctuation/brackets/email formatter & auto-grammar fixer for TinyFlow Desktop
(function () {
  const NUMBER_WORDS = {
    zero: "0", oh: "0", one: "1", two: "2", three: "3", four: "4",
    five: "5", six: "6", seven: "7", eight: "8", nine: "9",
    ten: "10", eleven: "11", twelve: "12", thirteen: "13", fourteen: "14",
    fifteen: "15", sixteen: "16", seventeen: "17", eighteen: "18", nineteen: "19",
    twenty: "20", thirty: "30", forty: "40", fifty: "50", sixty: "60",
    seventy: "70", eighty: "80", ninety: "90",
  };

  const TLD_PART = "(?:co\\s+dot\\s+in|co\\.in|co\\s+dot\\s+uk|co\\.uk|com\\s+dot\\s+au|com\\.au|ac\\s+dot\\s+in|gov\\s+dot\\s+in|org\\s+dot\\s+in|edu\\s+dot\\s+in|com|org|net|edu|gov|io|ai|dev|app|info|biz|me|in|uk|us|ca|au|de|fr|co|tv|xyz|tech|online|site|store|cloud)";
  const TLD_PLAIN = "(?:co\\.in|co\\.uk|com\\.au|ac\\.in|gov\\.in|org\\.in|edu\\.in|com|org|net|edu|gov|io|ai|dev|app|info|biz|me|in|uk|us|ca|au|de|fr|co|tv|xyz|tech|online|site|store|cloud)";
  const EMAIL_LOCAL_STOP = new Set([
    "is", "was", "are", "be", "to", "at", "on", "in", "of", "for", "from", "with", "by",
    "my", "your", "his", "her", "our", "their", "email", "mail", "id", "address", "send",
    "contact", "reach", "write", "message", "please", "pls", "and", "or", "the", "a", "an",
    "it", "this", "that", "here", "hi", "hello", "hey", "dear", "use", "try", "put", "type",
    "me", "him", "them", "us", "call", "text", "dm", "cc", "bcc",
  ]);
  const EMAIL_RX_GLOBAL = /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g;
  const URL_RX_GLOBAL = /(?:https?:\/\/|www\.)[^\s]+/gi;
  const BARE_DOMAIN_RX = /\b[A-Za-z0-9\-]+\.(?:co\.in|co\.uk|com\.au|ac\.in|gov\.in|org\.in|edu\.in|com|org|net|edu|gov|io|ai|dev|app|info|biz|in|uk|us)(?:\/[^\s.,!?;:)\]]*)?(?=\b|$)/gi;

  function normalizeBrandSplits(text) {
    return text
      .replace(/\bg\s+mail\b/gi, "gmail")
      .replace(/\bout\s+look\b/gi, "outlook")
      .replace(/\bhot\s+mail\b/gi, "hotmail")
      .replace(/\bi\s+cloud\b/gi, "icloud")
      .replace(/\bproton\s+mail\b/gi, "protonmail")
      .replace(/\brediff\s+mail\b/gi, "rediffmail")
      .replace(/\badd\s+the\s+rate(?:\s+of)?\b/gi, "at the rate")
      .replace(/\bat\s+the\s+(?:rate\s+of|red|wait)\b/gi, "at the rate")
      .replace(/\battherate\b/gi, "at the rate")
      .replace(/\b(?:fullstop|full\s+stuff|fullstart|full\s+stock|pull\s+stop)\b/gi, "full stop")
      .replace(/\b(?:questionmark|quest\s+mark)\b/gi, "question mark")
      .replace(/\b(?:semi\s+colon|semi\s+cologne|sunny\s+colon)\b/gi, "semicolon")
      .replace(/\bback\s+slash\b/gi, "backslash")
      .replace(/\b(?:exlamation|exclamation\s+bark|exclamation\s+dark)\b/gi, "exclamation")
      .replace(/\b(?:brackette|braket|brackit)\b/gi, "bracket")
      .replace(/\b(?:brackettes|brakets|brackits)\b/gi, "brackets")
      .replace(/\bclothes\s+bracket\b/gi, "close bracket");
  }

  function convertEmailLocalTokens(localRaw) {
    let s = localRaw.trim().toLowerCase();
    // Convert spoken separators & digits inside the email username
    s = s
      .replace(/\b(?:dot|period)\b/g, ".")
      .replace(/\bunderscore\b/g, "_")
      .replace(/\b(?:dash|hyphen|minus)\b/g, "-")
      .replace(/\bplus\b/g, "+");

    const tokens = s.split(/\s+/).filter(Boolean);
    const out = [];
    for (let i = 0; i < tokens.length; i++) {
      const t = tokens[i];
      if (Object.prototype.hasOwnProperty.call(NUMBER_WORDS, t)) {
        out.push(NUMBER_WORDS[t]);
      } else {
        out.push(t);
      }
    }
    return out
      .join("")
      .replace(/\.{2,}/g, ".")
      .replace(/^\.+|\.+$/g, "")
      .replace(/^[._+-]+/, "");
  }

  function convertEmailDomain(domainRaw) {
    return domainRaw
      .trim()
      .toLowerCase()
      .replace(/\s*\bdot\b\s*/g, ".")
      .replace(/\s*\b(?:dash|hyphen)\b\s*/g, "-")
      .replace(/\s+/g, "")
      .replace(/\.{2,}/g, ".")
      .replace(/^\.+|\.+$/g, "");
  }

  function convertSpokenEmailsAndUrls(text) {
    // 1. Handle emails: "<local> (at the rate|at sign|at|@) <domain>.<tld>"
    const emailRx = new RegExp(
      `([A-Za-z0-9._%+\\-]+(?:\\s+[A-Za-z0-9._%+\\-]+){0,7})\\s+(?:at\\s+the\\s+rate|at\\s+sign|@|\\bat\\b)\\s+([A-Za-z0-9\\-]+(?:\\s+(?:dot|dash|hyphen|\\.)\\s+[A-Za-z0-9\\-]+|\\s+[A-Za-z0-9\\-]+){0,2}?\\s*(?:dot|\\.)\\s*${TLD_PART})(?=\\b|[,.;:!?)\\]}"']|$)`,
      "gi"
    );

    let out = text.replace(emailRx, (full, localPart, domainPart) => {
      const tokens = localPart.trim().split(/\s+/).filter(Boolean);
      // Strip leading prose words ("my email is john doe" -> keep "my email is " outside, username = "john doe")
      let cut = 0;
      for (let i = tokens.length - 1; i >= 0; i--) {
        const w = tokens[i].toLowerCase().replace(/^[,.;:!?]+|[,.;:!?]+$/g, "");
        if (EMAIL_LOCAL_STOP.has(w)) {
          cut = i + 1;
          break;
        }
        // If previous word ended with sentence punctuation, stop there
        if (i < tokens.length - 1 && /[,.;:!?]$/.test(tokens[i])) {
          cut = i + 1;
          break;
        }
      }
      const prefixTokens = tokens.slice(0, cut);
      const userTokens = tokens.slice(cut);
      if (userTokens.length === 0) return full;

      // Clean punctuation off first user token only if leading
      const local = convertEmailLocalTokens(userTokens.join(" "));
      const domain = convertEmailDomain(domainPart);
      if (!local || !domain || !domain.includes(".")) return full;
      const email = `${local}@${domain}`;
      return prefixTokens.length ? `${prefixTokens.join(" ")} ${email}` : email;
    });

    // 2. Clean accidental spaces around existing @ emails (e.g. "john @ gmail . com")
    out = out.replace(
      new RegExp(`\\b([A-Za-z0-9._%+\\-]+)\\s*@\\s*([A-Za-z0-9\\-]+(?:\\s*\\.\\s*[A-Za-z0-9\\-]+)*\\s*\\.\\s*${TLD_PLAIN})\\b`, "gi"),
      (_, u, d) => `${u.toLowerCase()}@${d.replace(/\s+/g, "").toLowerCase()}`
    );

    // 3. Spoken www URLs & explicit common domains (with optional /path segments)
    out = out.replace(
      new RegExp(`\\bwww\\s+dot\\s+([A-Za-z0-9\\-]+(?:\\s+dot\\s+[A-Za-z0-9\\-]+)*\\s+dot\\s+${TLD_PART}(?:\\s+(?:slash|\\/)\\s*[A-Za-z0-9._\\-]+)*)\\b`, "gi"),
      (_, rest) => "www." + rest.toLowerCase().replace(/\s+dot\s+/g, ".").replace(/\s*(?:slash|\/)\s*/g, "/").replace(/\s+/g, "")
    );
    out = out.replace(
      /\b([A-Za-z0-9\-]+)\s+dot\s+(com|org|net|edu|gov|io|ai|dev|app|in|co\s+dot\s+in|co\s+dot\s+uk)((?:\s+(?:slash|\/)\s*[A-Za-z0-9._\-]+)*)\b/gi,
      (m, host, tld, pathTail, offset, str) => {
        if (offset > 0 && str[offset - 1] === "@") return m;
        const cleanTld = tld.toLowerCase().replace(/\s+dot\s+/g, ".").replace(/\s+/g, "");
        const cleanPath = (pathTail || "").toLowerCase().replace(/\s*(?:slash|\/)\s*/g, "/").replace(/\s+/g, "");
        return `${host.toLowerCase()}.${cleanTld}${cleanPath}`;
      }
    );

    return out;
  }

  function convertBracketsAndQuotes(text) {
    let out = text;

    // 1. Paired explicit "open X ... close X"
    const pairs = [
      ["(?:round\\s+)?(?:bracket|brackets|parenthesis|parentheses)", "(", ")"],
      ["square\\s+(?:bracket|brackets)", "[", "]"],
      ["curly\\s+(?:bracket|brackets|brace|braces)|(?:brace|braces)", "{", "}"],
      ["angle\\s+(?:bracket|brackets)", "<", ">"],
      ["double\\s+(?:quote|quotes|quotation(?:\\s+mark)?)|(?:quote|quotes|quotation\\s+mark)", "\"", "\""],
      ["single\\s+(?:quote|quotes|quotation(?:\\s+mark)?)", "'", "'"],
    ];
    for (const [name, open, close] of pairs) {
      const rx = new RegExp(`\\bopen\\s+(?:${name})\\b[,:\\s]*([\\s\\S]+?)\\s*\\bclose\\s+(?:${name})\\b`, "gi");
      out = out.replace(rx, (_, inner) => `${open}${(inner || "").trim()}${close}`);
    }

    // 2. Natural spoken "in bracket(s) <phrase>" / "in quotes <phrase>" etc.
    // Captures up to the next spoken punctuation cue, real punctuation, or end of line/sentence.
    const boundaryLookahead = "(?=\\s*(?:,|\\.|\\?|!|;|:|\\n|$|\\b(?:full\\s+stop|period|comma|question\\s+mark|exclamation(?:\\s+mark|\\s+point)?|semicolon|colon|new\\s+line|next\\s+line|new\\s+paragraph|next\\s+paragraph|dash|end\\s+bracket|close\\s+(?:bracket|brackets|parenthesis|parentheses|quote|quotes))\\b))";
    const inPairs = [
      ["(?:square\\s+brackets?)", "[", "]"],
      ["(?:curly\\s+brackets?|curly\\s+braces?|braces?)", "{", "}"],
      ["(?:angle\\s+brackets?)", "<", ">"],
      ["(?:single\\s+quotes?|single\\s+quotation(?:\\s+marks?)?)", "'", "'"],
      ["(?:double\\s+quotes?|double\\s+quotation(?:\\s+marks?)?|quotes?|inverted\\s+commas?)", "\"", "\""],
      ["(?:round\\s+brackets?|brackets?|parenthesis|parentheses)", "(", ")"],
    ];
    for (const [name, open, close] of inPairs) {
      const rx = new RegExp(`\\bin\\s+(?:${name})\\b[.,:\\s]+([^\\n,.?!;:]+?)${boundaryLookahead}`, "gi");
      out = out.replace(rx, (_, inner) => {
        const cleanInner = (inner || "").trim();
        return cleanInner ? `${open}${cleanInner}${close}` : "";
      });
    }

    // 3. Standalone open/close symbols
    const singles = [
      [/\bopen\s+(?:round\s+)?(?:bracket|parenthesis|paren)\b/gi, "("],
      [/\b(?:close|end)\s+(?:round\s+)?(?:bracket|parenthesis|paren)\b/gi, ")"],
      [/\bopen\s+square\s+bracket\b/gi, "["],
      [/\b(?:close|end)\s+square\s+bracket\b/gi, "]"],
      [/\bopen\s+(?:curly\s+)?(?:bracket|brace)\b/gi, "{"],
      [/\b(?:close|end)\s+(?:curly\s+)?(?:bracket|brace)\b/gi, "}"],
      [/\bopen\s+angle\s+bracket\b/gi, "<"],
      [/\b(?:close|end)\s+angle\s+bracket\b/gi, ">"],
      [/\bopen\s+(?:double\s+)?(?:quote|quotes|quotation\s+mark)\b/gi, "\""],
      [/\b(?:close|end)\s+(?:double\s+)?(?:quote|quotes|quotation\s+mark)\b/gi, "\""],
      [/\bopen\s+single\s+(?:quote|quotes)\b/gi, "'"],
      [/\b(?:close|end)\s+single\s+(?:quote|quotes)\b/gi, "'"],
      [/\bopen\s+brackets\b/gi, "("],
      [/\bclose\s+brackets\b/gi, ")"],
    ];
    for (const [rx, sym] of singles) {
      out = out.replace(rx, sym);
    }

    return out;
  }

  function convertSpokenPunctuationAndSymbols(text) {
    let out = text;

    // Line / paragraph commands
    out = out
      .replace(/\b(?:new|next)\s+paragraph\b[.,:;]?/gi, "\n\n")
      .replace(/\b(?:new|next)\s+line\b[.,:;]?/gi, "\n")
      .replace(/\btab\s+(?:space|key)\b/gi, "\t");

    // Currency & percentage numbers
    out = out
      .replace(/\b(\d+(?:\.\d+)?)\s*(?:percent|percentage)(?:\s+sign)?\b/gi, "$1%")
      .replace(/\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)\s+(?:percent|percentage)\b/gi, (_, w) => `${NUMBER_WORDS[w.toLowerCase()]}%`)
      .replace(/\b(?:rupees?|inr)\s+(\d+(?:,\d+)*(?:\.\d+)?)\b/gi, "₹$1")
      .replace(/\b(\d+(?:,\d+)*(?:\.\d+)?)\s+(?:rupees?|inr)\b/gi, "₹$1")
      .replace(/\b(?:dollars?|usd)\s+(\d+(?:,\d+)*(?:\.\d+)?)\b/gi, "$$$1")
      .replace(/\b(\d+(?:,\d+)*(?:\.\d+)?)\s+(?:dollars?|usd)\b/gi, "$$$1")
      .replace(/\b(\d+(?:,\d+)*(?:\.\d+)?)\s+euros?\b/gi, "€$1")
      .replace(/\beuros?\s+(\d+(?:,\d+)*(?:\.\d+)?)\b/gi, "€$1")
      .replace(/\b(\d+(?:,\d+)*(?:\.\d+)?)\s+pounds?(?:\s+sterling)?\b/gi, "£$1")
      .replace(/\b(\d+(?:,\d+)*(?:\.\d+)?)\s+yen\b/gi, "¥$1")
      .replace(/\byen\s+(\d+(?:,\d+)*(?:\.\d+)?)\b/gi, "¥$1")
      .replace(/\b(\d+(?:,\d+)*(?:\.\d+)?)\s+(?:rubles?|roubles?|rubble)\b/gi, "₽$1")
      .replace(/\b(?:rubles?|roubles?)\s+(\d+(?:,\d+)*(?:\.\d+)?)\b/gi, "₽$1");

    // Convert spoken numbers right before currency words (e.g. "two hundred ten yen" -> "¥210")
    out = out.replace(
      /\b((?:(?:one|two|three|four|five|six|seven|eight|nine)\s+hundred(?:\s+(?:and\s+)?(?:ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:\s+(?:one|two|three|four|five|six|seven|eight|nine))?|\s+(?:and\s+)?(?:one|two|three|four|five|six|seven|eight|nine))?))\s+(rupees?|inr|dollars?|usd|euros?|pounds?|yen|rubles?|roubles?|rubble)\b/gi,
      (full, numPhrase, curr) => {
        const words = numPhrase.toLowerCase().split(/\s+/).filter((w) => w !== "and");
        let val = 0;
        let i = 0;
        if (i + 1 < words.length && words[i + 1] === "hundred") {
          val += Number(NUMBER_WORDS[words[i]] || 0) * 100;
          i += 2;
        }
        while (i < words.length) {
          val += Number(NUMBER_WORDS[words[i]] || 0);
          i++;
        }
        if (!val) return full;
        const c = curr.toLowerCase();
        const sym = c.startsWith("rupee") || c === "inr" ? "₹"
          : c.startsWith("dollar") || c === "usd" ? "$"
          : c.startsWith("euro") ? "€"
          : c.startsWith("pound") ? "£"
          : c === "yen" ? "¥"
          : "₽";
        return `${sym}${val}`;
      }
    );

    // Brackets & quotes (before single-word punctuation so boundaries still match!)
    out = convertBracketsAndQuotes(out);

    // Multi-word punctuation & symbols (longest first)
    const symbolRules = [
      [/\b(?:ellipsis|dot\s+dot\s+dot|three\s+dots)\b/gi, "..."],
      [/\bexclamation\s+(?:mark|point)\b/gi, "!"],
      [/\bquestion\s+mark\b/gi, "?"],
      [/\bfull\s+stop\b/gi, "."],
      [/\bsemi\s*-?\s*colon\b/gi, ";"],
      [/\bem\s+dash\b/gi, "—"],
      [/\ben\s+dash\b/gi, "–"],
      [/\bforward\s+slash\b/gi, "/"],
      [/\bbackslash\b/gi, "\\"],
      [/\bvertical\s+bar\b/gi, "|"],
      [/\b(?:hashtag|hash\s+tag)\s+([A-Za-z0-9_]+)\b/gi, "#$1"],
      [/\b(?:hash\s+(?:sign|symbol|mark)|pound\s+sign|number\s+sign)\b/gi, "#"],
      [/\b(?:at\s+the\s+rate|at\s+sign|at\s+symbol)\b/gi, "@"],
      [/\b(?:percent\s+sign|percentage\s+sign|percent\s+symbol)\b/gi, "%"],
      [/\b(?:dollar\s+(?:sign|symbol))\b/gi, "$"],
      [/\b(?:rupee\s+(?:sign|symbol))\b/gi, "₹"],
      [/\b(?:euro\s+(?:sign|symbol))\b/gi, "€"],
      [/\b(?:pound\s+sterling\s+(?:sign|symbol))\b/gi, "£"],
      [/\b(?:yen\s+(?:sign|symbol))\b/gi, "¥"],
      [/\b(?:and\s+sign|ampersand)\b/gi, "&"],
      [/\b(?:asterisk|star\s+(?:sign|symbol))\b/gi, "*"],
      [/\b(?:plus\s+(?:sign|symbol))\b/gi, "+"],
      [/\b(?:minus\s+(?:sign|symbol))\b/gi, "-"],
      [/\b(?:equals?\s+(?:sign|symbol))\b/gi, "="],
      [/\bless\s+than\s+(?:sign|symbol)\b/gi, "<"],
      [/\bgreater\s+than\s+(?:sign|symbol)\b/gi, ">"],
      [/\bright\s+arrow\b/gi, "→"],
      [/\bleft\s+arrow\b/gi, "←"],
      [/\bdegree(?:s)?\s+(?:sign|symbol)\b/gi, "°"],
      [/\bcopyright\s+(?:sign|symbol)\b/gi, "©"],
      [/\bregistered\s+(?:sign|symbol)\b/gi, "®"],
      [/\btrademark\s+(?:sign|symbol)\b/gi, "™"],
      [/\bunderscore\b/gi, "_"],
      [/\btilde\b/gi, "~"],
      [/\bcaret\b/gi, "^"],
      [/\bapostrophe\b/gi, "'"],
      [/\bcolon\b/gi, ":"],
      [/\bcomma\b/gi, ","],
      [/\bhyphen\b/gi, "-"],
      [/\b(?:dash)\b/gi, " — "],
      [/\bslash\b/gi, "/"],
      [/\bpipe\b/gi, "|"],
    ];
    for (const [rx, sym] of symbolRules) {
      out = out.replace(rx, sym);
    }

    // Context-guarded "exclamation" (don't rewrite "an exclamation", "the exclamation", "with exclamation")
    out = out.replace(/(^|\s)exclamation\b/gi, (m, lead, offset, str) => {
      const before = str.slice(0, offset).trim().split(/\s+/).pop()?.toLowerCase() || "";
      if (["a", "an", "the", "with", "that", "this", "no", "his", "her", "my"].includes(before)) return m;
      return "!";
    });

    // Context-guarded "period" (don't rewrite "a period of time", "the period", "time period", etc.)
    out = out.replace(/(^|\s)period\b/gi, (m, lead, offset, str) => {
      const before = str.slice(0, offset).trim().split(/\s+/).pop()?.toLowerCase() || "";
      const after = str.slice(offset + m.length).trim().split(/\s+/)[0]?.toLowerCase() || "";
      const nounGuards = ["a", "an", "the", "this", "that", "time", "grace", "trial", "waiting", "notice", "probation", "long", "short", "brief", "same", "entire", "whole", "first", "last", "next", "certain", "given", "every", "each", "billing", "pay", "school", "class", "history"];
      if (nounGuards.includes(before) || after === "of") return m;
      return ".";
    });

    return out;
  }

  function resolveSelfCorrections(raw) {
    let text = raw.replace(/[ \t]+/g, " ").trim();
    if (!text) return "";

    // Remove consecutive duplicate words ("the the", "is is", "I I")
    text = text.replace(/\b(i|the|a|an|to|we|you|they|it|is|in|on|at|for|and|but|or|of|that|this|my|your)\s+\1\b/gi, "$1");

    // "scratch that" / "never mind" / "start over"
    const resetRx = /(?:^|[.!?\n]\s*|,?\s+)(?:oh\s+)?(?:wait,?\s+)?(?:scratch\s+that|never\s*mind|cancel\s+that|start\s+over)\b[,:.\s]*/i;
    for (let i = 0; i < 4; i++) {
      const m = resetRx.exec(text);
      if (!m) break;
      const before = text.slice(0, m.index);
      const after = text.slice(m.index + m[0].length).trim();
      const boundary = Math.max(before.lastIndexOf("."), before.lastIndexOf("!"), before.lastIndexOf("?"), before.lastIndexOf("\n"));
      const prefix = boundary >= 0 ? before.slice(0, boundary + 1).trim() : "";
      text = [prefix, after].filter(Boolean).join(" ").trim();
    }

    // "wait no" / "I mean" / "sorry make that"
    const inlineRx = /(?:,\s*|\s+)(?:sorry\s+(?:make\s+that|make\s+it|I\s+mean)|wait\s+no\b|actually\s+no\b|I\s+mean\b)[,:;\s]+/i;
    for (let i = 0; i < 4; i++) {
      const m = inlineRx.exec(text);
      if (!m) break;
      const before = text.slice(0, m.index).trimEnd();
      const after = text.slice(m.index + m[0].length).trimStart();
      if (!before || !after) break;
      const bWords = before.split(/\s+/);
      const firstAfter = after.split(/\s+/)[0].toLowerCase().replace(/[^a-z0-9]/g, "");
      let overlap = -1;
      for (let j = bWords.length - 1; j >= Math.max(0, bWords.length - 6); j--) {
        if (bWords[j].toLowerCase().replace(/[^a-z0-9]/g, "") === firstAfter) {
          overlap = j;
          break;
        }
      }
      text = (overlap >= 0 ? [...bWords.slice(0, overlap), after] : [...bWords.slice(0, -1), after]).filter(Boolean).join(" ").trim();
    }

    return text;
  }

  function protectTokens(text) {
    const saved = [];
    const mask = (rx) => {
      text = text.replace(rx, (m) => {
        const key = `\uE000${saved.length}\uE001`;
        saved.push(m);
        return key;
      });
    };
    mask(URL_RX_GLOBAL);
    mask(EMAIL_RX_GLOBAL);
    mask(BARE_DOMAIN_RX);
    mask(/\b\d+\.\d+\b/g);
    mask(/\b\d{1,2}:\d{2}\b/g);
    mask(/\b(?:e\.g\.|i\.e\.|Mr\.|Mrs\.|Ms\.|Dr\.|Prof\.|vs\.|etc\.|U\.S\.|U\.K\.)/gi);
    return {
      text,
      restore: (s) => s.replace(/\uE000(\d+)\uE001/g, (_, idx) => saved[Number(idx)] ?? ""),
    };
  }

  function cleanupPunctuationSpacing(raw) {
    const protectedData = protectTokens(raw);
    let text = protectedData.text;

    // Remove spaces before closing punctuation / brackets, and inside opening brackets
    text = text
      .replace(/[ \t]+([.,!?:;)\]}%>])/g, "$1")
      .replace(/([(\[{<])[ \t]+/g, "$1")
      // Remove spaces inside balanced "quoted text"
      .replace(/"[ \t]+([^"]+)[ \t]*"/g, "\"$1\"")
      .replace(/"([^"]+)[ \t]+"/g, "\"$1\"");

    // Deduplicate conflicting punctuation AFTER collapsing whitespace (preserve ...)
    text = text
      .replace(/\.{4,}/g, "...")
      .replace(/(?<!\.)\.{2}(?!\.)/g, ".")
      .replace(/,\s*\./g, ".")
      .replace(/\.\s*,/g, ",")
      .replace(/([?!])\s*[.,]/g, "$1")
      .replace(/,\s*([?!:;])/g, "$1")
      .replace(/:\s*\./g, ":")
      .replace(/;{2,}/g, ";")
      .replace(/,{2,}/g, ",")
      .replace(/\?{2,}/g, "?")
      .replace(/!{2,}/g, "!");

    // Ensure clean spacing after punctuation & around brackets/dashes
    text = text
      .replace(/([,!?:;])([A-Za-z0-9(\[{])/g, "$1 $2")
      .replace(/(?<!\.)\.([A-Za-z(\[{])/g, ". $1")
      .replace(/([A-Za-z0-9])([(\[{])/g, "$1 $2")
      .replace(/[ \t]*—[ \t]*/g, " — ")
      .replace(/[ \t]{2,}/g, " ")
      .replace(/[ \t]*\n[ \t]*/g, "\n")
      .replace(/\n{3,}/g, "\n\n")
      .trim();

    return protectedData.restore(text);
  }

  function applyGrammarFixes(text) {
    const fixes = [
      [/\bdont\b/gi, "don't"], [/\bdoesnt\b/gi, "doesn't"], [/\bdidnt\b/gi, "didn't"],
      [/\bwont\b/gi, "won't"], [/\bcant\b/gi, "can't"], [/\bcouldnt\b/gi, "couldn't"],
      [/\bshouldnt\b/gi, "shouldn't"], [/\bwouldnt\b/gi, "wouldn't"],
      [/\bisnt\b/gi, "isn't"], [/\barent\b/gi, "aren't"], [/\bwasnt\b/gi, "wasn't"],
      [/\bwerent\b/gi, "weren't"], [/\bhavent\b/gi, "haven't"], [/\bhasnt\b/gi, "hasn't"],
      [/\bhadnt\b/gi, "hadn't"], [/\btheyre\b/gi, "they're"], [/\byoure\b/gi, "you're"],
      [/\bthats\b/gi, "that's"], [/\bwhats\b/gi, "what's"], [/\bheres\b/gi, "here's"],
      [/\btheres\b/gi, "there's"], [/\bim\b/gi, "I'm"], [/\bive\b/gi, "I've"],
      [/\bweve\b/gi, "we've"], [/\btheyve\b/gi, "they've"], [/\byouve\b/gi, "you've"],
      [/\byoull\b/gi, "you'll"], [/\btheyll\b/gi, "they'll"],
      [/\bwouldve\b/gi, "would've"], [/\bcouldve\b/gi, "could've"], [/\bshouldve\b/gi, "should've"],
      [/\balot\b/gi, "a lot"], [/\bthankyou\b/gi, "thank you"], [/\bincase\b/gi, "in case"],
      [/\baswell\b/gi, "as well"], [/\binfact\b/gi, "in fact"], [/\batleast\b/gi, "at least"],
      [/\beverytime\b/gi, "every time"], [/\bnoone\b/gi, "no one"], [/\beachother\b/gi, "each other"],
      [/\bgithub\b/gi, "GitHub"], [/\bwhatsapp\b/gi, "WhatsApp"], [/\byoutube\b/gi, "YouTube"],
      [/\blinkedin\b/gi, "LinkedIn"], [/\biphone\b/gi, "iPhone"], [/\btinyflow\b/gi, "TinyFlow"],
      [/\btinyasr\b/gi, "TinyASR"],
    ];

    const protectedData = protectTokens(text);
    let out = protectedData.text;
    for (const [rx, rep] of fixes) {
      out = out.replace(rx, (m) => {
        if (["I'm", "I've", "GitHub", "WhatsApp", "YouTube", "LinkedIn", "iPhone", "TinyFlow", "TinyASR"].includes(rep)) return rep;
        return m[0] === m[0].toUpperCase() ? rep[0].toUpperCase() + rep.slice(1) : rep;
      });
    }
    out = out
      .replace(/\b(could|would|should|might|must)\s+of\b/gi, "$1 have")
      .replace(/\b(suppose|use)\s+to\b/gi, "$1d to")
      .replace(/\bmore\s+(better|faster|easier|harder|cheaper|closer|simpler)\b/gi, "$1")
      .replace(/\b(he|she|it)\s+(?:are|am)\b/gi, "$1 is")
      .replace(/\b(we|they|you)\s+(?:is|am)\b/gi, "$1 are")
      .replace(/\b(we|they|you)\s+was\b/gi, "$1 were")
      .replace(/\b(I)\s+(?:is|are)\b/gi, "I am")
      .replace(/\b(he|she|it)\s+don't\b/gi, "$1 doesn't")
      .replace(/\b(I|we|they|you)\s+has\b/gi, "$1 have")
      .replace(/\b(a)\s+(hour|honest|honor|honour|heir)\b/gi, (_, a, b) => `${a[0] === "A" ? "An" : "an"} ${b}`)
      .replace(/\b(a)\s+(?=(?:[aeiou][a-z]+))(?!(?:uni|use|usu|eur|one|once|utop|uk\b|url\b|usb\b))([a-z]+)/gi, (_, a, b) => `${a[0] === "A" ? "An" : "an"} ${b}`)
      .replace(/\bi\b/g, "I")
      .replace(/\bi('(?:m|ll|ve|d))\b/gi, (_, s) => `I${s.toLowerCase()}`);

    return protectedData.restore(out);
  }

  function capitalizeSentences(text) {
    return text.split("\n").map((line) => {
      const t = line.trim();
      if (!t) return "";
      // Protect standalone email or URL from forced capitalization!
      if (/^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/.test(t) || /^(?:https?:\/\/|www\.)\S+$/i.test(t)) {
        return t.toLowerCase();
      }
      const protectedData = protectTokens(t);
      let c = protectedData.text.replace(/(^|[.!?]\s+)([(\[{"']*)([a-z])/g, (_, a, br, b) => a + br + b.toUpperCase());
      return protectedData.restore(c);
    }).join("\n");
  }

  function ensureTerminalPunctuation(text) {
    return text.split("\n").map((line) => {
      const t = line.trim();
      if (!t) return "";
      if (/[.!?:"')\]}>%]$/.test(t)) return t;
      if (/^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/.test(t)) return t;
      if (/(?:https?:\/\/|www\.)\S+$/i.test(t)) return t;
      if (/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/.test(t.split(/\s+/).pop() || "")) return t;
      return `${t}.`;
    }).join("\n");
  }

  window.TinyFlowRefiner = {
    refine(rawText, style = "clean", autoGrammar = true) {
      let text = (rawText || "").trim();
      if (!text) return "";
      if (style === "raw") return text;

      text = text
        .replace(/\b(um+|uh+|erm+|like you know)\b/gi, "")
        .replace(/[ \t]+/g, " ")
        .trim();

      text = resolveSelfCorrections(text);
      text = normalizeBrandSplits(text);
      text = convertSpokenEmailsAndUrls(text);
      text = convertSpokenPunctuationAndSymbols(text);

      if (autoGrammar) {
        text = applyGrammarFixes(text);
      }

      text = cleanupPunctuationSpacing(text);
      text = capitalizeSentences(text);

      if (style === "email") {
        const body = ensureTerminalPunctuation(text);
        return `Hi,\n\n${body}\n\nBest regards,`;
      }
      if (style === "bullet") {
        const parts = text.split(/(?<=[.!?])\s+|\n+/).map((s) => s.trim().replace(/\.$/, "")).filter(Boolean);
        if (parts.length > 1) return parts.map((p) => `• ${p[0].toUpperCase()}${p.slice(1)}`).join("\n");
      }

      return ensureTerminalPunctuation(text);
    },
  };
})();
