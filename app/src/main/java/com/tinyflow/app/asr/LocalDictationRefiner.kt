package com.tinyflow.app.asr

/**
 * On-device Wispr Flow-grade refiner for offline TinyASR transcripts.
 * Handles filler removal, spoken self-corrections, spoken punctuation & symbols
 * (full stop, comma, question mark, exclamation mark, colon, semicolon, dash, etc.),
 * bracket/quote wrapping ("in bracket ...", "open bracket ... close bracket"),
 * spoken email ID & URL formatting ("john dot doe at gmail dot com" -> john.doe@gmail.com),
 * math expressions, auto-grammar fixes, emails, numbered points, bullet lists, and paragraphs.
 */
object LocalDictationRefiner {

    private val NUMBER_WORDS = mapOf(
        "zero" to "0", "oh" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4",
        "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
        "ten" to "10", "eleven" to "11", "twelve" to "12", "thirteen" to "13", "fourteen" to "14",
        "fifteen" to "15", "sixteen" to "16", "seventeen" to "17", "eighteen" to "18", "nineteen" to "19",
        "twenty" to "20", "thirty" to "30", "forty" to "40", "fifty" to "50", "sixty" to "60",
        "seventy" to "70", "eighty" to "80", "ninety" to "90",
    )

    private const val TLD_PART = "(?:co\\s+dot\\s+in|co\\.in|co\\s+dot\\s+uk|co\\.uk|com\\s+dot\\s+au|com\\.au|ac\\s+dot\\s+in|gov\\s+dot\\s+in|org\\s+dot\\s+in|edu\\s+dot\\s+in|com|org|net|edu|gov|io|ai|dev|app|info|biz|me|in|uk|us|ca|au|de|fr|co|tv|xyz|tech|online|site|store|cloud)"
    private const val TLD_PLAIN = "(?:co\\.in|co\\.uk|com\\.au|ac\\.in|gov\\.in|org\\.in|edu\\.in|com|org|net|edu|gov|io|ai|dev|app|info|biz|me|in|uk|us|ca|au|de|fr|co|tv|xyz|tech|online|site|store|cloud)"

    private val EMAIL_LOCAL_STOP = setOf(
        "is", "was", "are", "be", "to", "at", "on", "in", "of", "for", "from", "with", "by",
        "my", "your", "his", "her", "our", "their", "email", "mail", "id", "address", "send",
        "contact", "reach", "write", "message", "please", "pls", "and", "or", "the", "a", "an",
        "it", "this", "that", "here", "hi", "hello", "hey", "dear", "use", "try", "put", "type",
        "me", "him", "them", "us", "call", "text", "dm", "cc", "bcc",
    )

    private val EMAIL_RX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val URL_RX = Regex("(?:https?://|www\\.)[^\\s]+", RegexOption.IGNORE_CASE)
    private val BARE_DOMAIN_RX = Regex("\\b[A-Za-z0-9\\-]+\\.(?:co\\.in|co\\.uk|com\\.au|ac\\.in|gov\\.in|org\\.in|edu\\.in|com|org|net|edu|gov|io|ai|dev|app|info|biz|in|uk|us)(?:/[^\\s.,!?;:)\\]]*)?(?=\\b|$)", RegexOption.IGNORE_CASE)
    private val STANDALONE_EMAIL_RX = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun refine(
        rawText: String,
        styleId: String,
        autoPunctuation: Boolean = true,
        smartFormatting: Boolean = true,
        splitParagraphs: Boolean = true,
    ): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ""
        val styleLower = styleId.lowercase()
        if (styleLower.contains("raw")) return trimmed

        var cleaned = trimmed
            .replace(Regex("\\b(um+|uh+|erm+|like you know)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[ \\t]+"), " ")
            .trim()

        if (smartFormatting) {
            cleaned = resolveSpokenSelfCorrections(cleaned)
            cleaned = normalizeBrandSplits(cleaned)
            cleaned = convertSpokenEmailsAndUrls(cleaned)
            cleaned = convertSpokenPunctuationAndSymbols(cleaned)
        }

        val emailParts = if (smartFormatting) detectEmailParts(cleaned) else null
        if (
            smartFormatting &&
            (styleLower.contains("email") || (emailParts?.isEmail == true && emailParts.hasSignOff))
        ) {
            val parts = emailParts ?: EmailParts(false, false, "Hi,", cleaned, "Best regards,")
            val bodyStyle = if (styleLower.contains("bullet")) "bullet" else "clean"
            val formattedBody = formatBodyBlock(
                text = parts.body,
                preferBullets = bodyStyle == "bullet",
                autoPunctuation = autoPunctuation,
                smartFormatting = smartFormatting,
                splitParagraphs = splitParagraphs,
            )
            return "${parts.greeting}\n\n$formattedBody\n\n${parts.signOff}"
        }

        return formatBodyBlock(
            text = cleaned,
            preferBullets = styleLower.contains("bullet"),
            autoPunctuation = autoPunctuation,
            smartFormatting = smartFormatting,
            splitParagraphs = splitParagraphs,
        )
    }

    private fun normalizeBrandSplits(text: String): String = text
        .replace(Regex("\\bg\\s+mail\\b", RegexOption.IGNORE_CASE), "gmail")
        .replace(Regex("\\bout\\s+look\\b", RegexOption.IGNORE_CASE), "outlook")
        .replace(Regex("\\bhot\\s+mail\\b", RegexOption.IGNORE_CASE), "hotmail")
        .replace(Regex("\\bi\\s+cloud\\b", RegexOption.IGNORE_CASE), "icloud")
        .replace(Regex("\\bproton\\s+mail\\b", RegexOption.IGNORE_CASE), "protonmail")
        .replace(Regex("\\brediff\\s+mail\\b", RegexOption.IGNORE_CASE), "rediffmail")
        .replace(Regex("\\badd\\s+the\\s+rate(?:\\s+of)?\\b", RegexOption.IGNORE_CASE), "at the rate")
        .replace(Regex("\\bat\\s+the\\s+(?:rate\\s+of|red|wait)\\b", RegexOption.IGNORE_CASE), "at the rate")
        .replace(Regex("\\battherate\\b", RegexOption.IGNORE_CASE), "at the rate")
        .replace(Regex("\\b(?:fullstop|full\\s+stuff|fullstart|full\\s+stock|pull\\s+stop)\\b", RegexOption.IGNORE_CASE), "full stop")
        .replace(Regex("\\b(?:questionmark|quest\\s+mark)\\b", RegexOption.IGNORE_CASE), "question mark")
        .replace(Regex("\\b(?:semi\\s+colon|semi\\s+cologne|sunny\\s+colon)\\b", RegexOption.IGNORE_CASE), "semicolon")
        .replace(Regex("\\bback\\s+slash\\b", RegexOption.IGNORE_CASE), "backslash")
        .replace(Regex("\\b(?:exlamation|exclamation\\s+bark|exclamation\\s+dark)\\b", RegexOption.IGNORE_CASE), "exclamation")
        .replace(Regex("\\b(?:brackette|braket|brackit)\\b", RegexOption.IGNORE_CASE), "bracket")
        .replace(Regex("\\b(?:brackettes|brakets|brackits)\\b", RegexOption.IGNORE_CASE), "brackets")
        .replace(Regex("\\bclothes\\s+bracket\\b", RegexOption.IGNORE_CASE), "close bracket")

    private fun convertEmailLocalTokens(localRaw: String): String {
        val s = localRaw.trim().lowercase()
            .replace(Regex("\\b(?:dot|period)\\b"), ".")
            .replace(Regex("\\bunderscore\\b"), "_")
            .replace(Regex("\\b(?:dash|hyphen|minus)\\b"), "-")
            .replace(Regex("\\bplus\\b"), "+")
        return s.split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString("") { NUMBER_WORDS[it] ?: it }
            .replace(Regex("\\.{2,}"), ".")
            .trim('.')
            .replace(Regex("^[._+-]+"), "")
    }

    private fun convertEmailDomain(domainRaw: String): String = domainRaw
        .trim()
        .lowercase()
        .replace(Regex("\\s*\\bdot\\b\\s*"), ".")
        .replace(Regex("\\s*\\b(?:dash|hyphen)\\b\\s*"), "-")
        .replace(Regex("\\s+"), "")
        .replace(Regex("\\.{2,}"), ".")
        .trim('.')

    fun convertSpokenEmailsAndUrls(text: String): String {
        val emailSpokenRx = Regex(
            "([A-Za-z0-9._%+\\-]+(?:\\s+[A-Za-z0-9._%+\\-]+){0,7})\\s+(?:at\\s+the\\s+rate|at\\s+sign|@|\\bat\\b)\\s+([A-Za-z0-9\\-]+(?:\\s+(?:dot|dash|hyphen|\\.)\\s+[A-Za-z0-9\\-]+|\\s+[A-Za-z0-9\\-]+){0,2}?\\s*(?:dot|\\.)\\s*$TLD_PART)(?=\\b|[,.;:!?)\\]}\"']|$)",
            RegexOption.IGNORE_CASE,
        )
        var out = emailSpokenRx.replace(text) { m ->
            val localPart = m.groupValues[1]
            val domainPart = m.groupValues[2]
            val tokens = localPart.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            var cut = 0
            for (i in tokens.lastIndex downTo 0) {
                val w = tokens[i].lowercase().replace(Regex("^[,.;:!?]+|[,.;:!?]+$"), "")
                if (w in EMAIL_LOCAL_STOP) {
                    cut = i + 1
                    break
                }
                if (i < tokens.lastIndex && Regex("[,.;:!?]$").containsMatchIn(tokens[i])) {
                    cut = i + 1
                    break
                }
            }
            val prefixTokens = tokens.take(cut)
            val userTokens = tokens.drop(cut)
            if (userTokens.isEmpty()) return@replace m.value
            val local = convertEmailLocalTokens(userTokens.joinToString(" "))
            val domain = convertEmailDomain(domainPart)
            if (local.isEmpty() || domain.isEmpty() || !domain.contains('.')) return@replace m.value
            val email = "$local@$domain"
            if (prefixTokens.isNotEmpty()) "${prefixTokens.joinToString(" ")} $email" else email
        }

        // Clean accidental spaces inside existing "@" email addresses
        val existingEmailRx = Regex(
            "\\b([A-Za-z0-9._%+\\-]+)\\s*@\\s*([A-Za-z0-9\\-]+(?:\\s*\\.\\s*[A-Za-z0-9\\-]+)*\\s*\\.\\s*$TLD_PLAIN)\\b",
            RegexOption.IGNORE_CASE,
        )
        out = existingEmailRx.replace(out) { m ->
            "${m.groupValues[1].lowercase()}@${m.groupValues[2].replace(Regex("\\s+"), "").lowercase()}"
        }

        // Spoken www URLs & common bare domains (with optional /path segments)
        val wwwRx = Regex(
            "\\bwww\\s+dot\\s+([A-Za-z0-9\\-]+(?:\\s+dot\\s+[A-Za-z0-9\\-]+)*\\s+dot\\s+$TLD_PART(?:\\s+(?:slash|/)\\s*[A-Za-z0-9._\\-]+)*)\\b",
            RegexOption.IGNORE_CASE,
        )
        out = wwwRx.replace(out) { m ->
            "www." + m.groupValues[1].lowercase()
                .replace(Regex("\\s+dot\\s+"), ".")
                .replace(Regex("\\s*(?:slash|/)\\s*"), "/")
                .replace(Regex("\\s+"), "")
        }

        val domainRx = Regex(
            "\\b([A-Za-z0-9\\-]+)\\s+dot\\s+(com|org|net|edu|gov|io|ai|dev|app|in|co\\s+dot\\s+in|co\\s+dot\\s+uk)((?:\\s+(?:slash|/)\\s*[A-Za-z0-9._\\-]+)*)\\b",
            RegexOption.IGNORE_CASE,
        )
        out = domainRx.replace(out) { m ->
            val offset = m.range.first
            if (offset > 0 && out[offset - 1] == '@') return@replace m.value
            val tld = m.groupValues[2].lowercase().replace(Regex("\\s+dot\\s+"), ".").replace(Regex("\\s+"), "")
            val pathTail = m.groupValues[3].lowercase().replace(Regex("\\s*(?:slash|/)\\s*"), "/").replace(Regex("\\s+"), "")
            "${m.groupValues[1].lowercase()}.$tld$pathTail"
        }

        return out
    }

    private fun convertBracketsAndQuotes(text: String): String {
        var out = text
        val pairs = listOf(
            Triple("(?:round\\s+)?(?:bracket|brackets|parenthesis|parentheses)", "(", ")"),
            Triple("square\\s+(?:bracket|brackets)", "[", "]"),
            Triple("curly\\s+(?:bracket|brackets|brace|braces)|(?:brace|braces)", "{", "}"),
            Triple("angle\\s+(?:bracket|brackets)", "<", ">"),
            Triple("double\\s+(?:quote|quotes|quotation(?:\\s+mark)?)|(?:quote|quotes|quotation\\s+mark)", "\"", "\""),
            Triple("single\\s+(?:quote|quotes|quotation(?:\\s+mark)?)", "'", "'"),
        )
        for ((name, open, close) in pairs) {
            val rx = Regex("\\bopen\\s+(?:$name)\\b[,:\\s]*([\\s\\S]+?)\\s*\\bclose\\s+(?:$name)\\b", RegexOption.IGNORE_CASE)
            out = rx.replace(out) { m -> "$open${m.groupValues[1].trim()}$close" }
        }

        val boundary = "(?=\\s*(?:,|\\.|\\?|!|;|:|\\n|$|\\b(?:full\\s+stop|period|comma|question\\s+mark|exclamation(?:\\s+mark|\\s+point)?|semicolon|colon|new\\s+line|next\\s+line|new\\s+paragraph|next\\s+paragraph|dash|end\\s+bracket|close\\s+(?:bracket|brackets|parenthesis|parentheses|quote|quotes))\\b))"
        val inPairs = listOf(
            Triple("(?:square\\s+brackets?)", "[", "]"),
            Triple("(?:curly\\s+brackets?|curly\\s+braces?|braces?)", "{", "}"),
            Triple("(?:angle\\s+brackets?)", "<", ">"),
            Triple("(?:single\\s+quotes?|single\\s+quotation(?:\\s+marks?)?)", "'", "'"),
            Triple("(?:double\\s+quotes?|double\\s+quotation(?:\\s+marks?)?|quotes?|inverted\\s+commas?)", "\"", "\""),
            Triple("(?:round\\s+brackets?|brackets?|parenthesis|parentheses)", "(", ")"),
        )
        for ((name, open, close) in inPairs) {
            val rx = Regex("\\bin\\s+(?:$name)\\b[.,:\\s]+([^\\n,.?!;:]+?)$boundary", RegexOption.IGNORE_CASE)
            out = rx.replace(out) { m ->
                val inner = m.groupValues[1].trim()
                if (inner.isNotEmpty()) "$open$inner$close" else ""
            }
        }

        val singles = listOf(
            Regex("\\bopen\\s+(?:round\\s+)?(?:bracket|parenthesis|paren)\\b", RegexOption.IGNORE_CASE) to "(",
            Regex("\\b(?:close|end)\\s+(?:round\\s+)?(?:bracket|parenthesis|paren)\\b", RegexOption.IGNORE_CASE) to ")",
            Regex("\\bopen\\s+square\\s+bracket\\b", RegexOption.IGNORE_CASE) to "[",
            Regex("\\b(?:close|end)\\s+square\\s+bracket\\b", RegexOption.IGNORE_CASE) to "]",
            Regex("\\bopen\\s+(?:curly\\s+)?(?:bracket|brace)\\b", RegexOption.IGNORE_CASE) to "{",
            Regex("\\b(?:close|end)\\s+(?:curly\\s+)?(?:bracket|brace)\\b", RegexOption.IGNORE_CASE) to "}",
            Regex("\\bopen\\s+angle\\s+bracket\\b", RegexOption.IGNORE_CASE) to "<",
            Regex("\\b(?:close|end)\\s+angle\\s+bracket\\b", RegexOption.IGNORE_CASE) to ">",
            Regex("\\bopen\\s+(?:double\\s+)?(?:quote|quotes|quotation\\s+mark)\\b", RegexOption.IGNORE_CASE) to "\"",
            Regex("\\b(?:close|end)\\s+(?:double\\s+)?(?:quote|quotes|quotation\\s+mark)\\b", RegexOption.IGNORE_CASE) to "\"",
            Regex("\\bopen\\s+single\\s+(?:quote|quotes)\\b", RegexOption.IGNORE_CASE) to "'",
            Regex("\\b(?:close|end)\\s+single\\s+(?:quote|quotes)\\b", RegexOption.IGNORE_CASE) to "'",
            Regex("\\bopen\\s+brackets\\b", RegexOption.IGNORE_CASE) to "(",
            Regex("\\bclose\\s+brackets\\b", RegexOption.IGNORE_CASE) to ")",
        )
        for ((rx, sym) in singles) {
            out = out.replace(rx, sym)
        }
        return out
    }

    fun convertSpokenPunctuationAndSymbols(text: String): String {
        var out = text
            .replace(Regex("\\b(?:new|next)\\s+paragraph\\b[.,:;]?", RegexOption.IGNORE_CASE), "\n\n")
            .replace(Regex("\\b(?:new|next)\\s+line\\b[.,:;]?", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("\\btab\\s+(?:space|key)\\b", RegexOption.IGNORE_CASE), "\t")

        // Currency & percentage numbers
        out = out
            .replace(Regex("\\b(\\d+(?:\\.\\d+)?)\\s*(?:percent|percentage)(?:\\s+sign)?\\b", RegexOption.IGNORE_CASE), "$1%")
            .replace(Regex("\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)\\s+(?:percent|percentage)\\b", RegexOption.IGNORE_CASE)) { m ->
                "${NUMBER_WORDS[m.groupValues[1].lowercase()] ?: m.groupValues[1]}%"
            }
            .replace(Regex("\\b(?:rupees?|inr)\\s+(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\b", RegexOption.IGNORE_CASE), "₹$1")
            .replace(Regex("\\b(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\s+(?:rupees?|inr)\\b", RegexOption.IGNORE_CASE), "₹$1")
            .replace(Regex("\\b(?:dollars?|usd)\\s+(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\b", RegexOption.IGNORE_CASE)) { m -> "$${m.groupValues[1]}" }
            .replace(Regex("\\b(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\s+(?:dollars?|usd)\\b", RegexOption.IGNORE_CASE)) { m -> "$${m.groupValues[1]}" }
            .replace(Regex("\\b(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\s+euros?\\b", RegexOption.IGNORE_CASE), "€$1")
            .replace(Regex("\\beuros?\\s+(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\b", RegexOption.IGNORE_CASE), "€$1")
            .replace(Regex("\\b(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\s+pounds?(?:\\s+sterling)?\\b", RegexOption.IGNORE_CASE), "£$1")
            .replace(Regex("\\b(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\s+yen\\b", RegexOption.IGNORE_CASE), "¥$1")
            .replace(Regex("\\byen\\s+(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\b", RegexOption.IGNORE_CASE), "¥$1")
            .replace(Regex("\\b(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\s+(?:rubles?|roubles?|rubble)\\b", RegexOption.IGNORE_CASE), "₽$1")
            .replace(Regex("\\b(?:rubles?|roubles?)\\s+(\\d+(?:,\\d+)*(?:\\.\\d+)?)\\b", RegexOption.IGNORE_CASE), "₽$1")

        // Convert spoken numbers right before currency words (e.g. "two hundred ten yen" -> "¥210")
        out = Regex(
            "\\b((?:one|two|three|four|five|six|seven|eight|nine)\\s+hundred(?:\\s+(?:and\\s+)?(?:ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:\\s+(?:one|two|three|four|five|six|seven|eight|nine))?|\\s+(?:and\\s+)?(?:one|two|three|four|five|six|seven|eight|nine))?)\\s+(rupees?|inr|dollars?|usd|euros?|pounds?|yen|rubles?|roubles?|rubble)\\b",
            RegexOption.IGNORE_CASE,
        ).replace(out) { m ->
            val words = m.groupValues[1].lowercase().split(Regex("\\s+")).filter { it != "and" }
            var total = 0
            var idx = 0
            if (idx + 1 < words.size && words[idx + 1] == "hundred") {
                total += (NUMBER_WORDS[words[idx]]?.toIntOrNull() ?: 0) * 100
                idx += 2
            }
            while (idx < words.size) {
                total += NUMBER_WORDS[words[idx]]?.toIntOrNull() ?: 0
                idx++
            }
            if (total == 0) return@replace m.value
            val c = m.groupValues[2].lowercase()
            val sym = when {
                c.startsWith("rupee") || c == "inr" -> "₹"
                c.startsWith("dollar") || c == "usd" -> "$"
                c.startsWith("euro") -> "€"
                c.startsWith("pound") -> "£"
                c == "yen" -> "¥"
                else -> "₽"
            }
            "$sym$total"
        }

        out = convertBracketsAndQuotes(out)

        val symbolRules = listOf(
            Regex("\\b(?:ellipsis|dot\\s+dot\\s+dot|three\\s+dots)\\b", RegexOption.IGNORE_CASE) to "...",
            Regex("\\bexclamation\\s+(?:mark|point)\\b", RegexOption.IGNORE_CASE) to "!",
            Regex("\\bquestion\\s+mark\\b", RegexOption.IGNORE_CASE) to "?",
            Regex("\\bfull\\s+stop\\b", RegexOption.IGNORE_CASE) to ".",
            Regex("\\bsemi\\s*-?\\s*colon\\b", RegexOption.IGNORE_CASE) to ";",
            Regex("\\bem\\s+dash\\b", RegexOption.IGNORE_CASE) to "—",
            Regex("\\ben\\s+dash\\b", RegexOption.IGNORE_CASE) to "–",
            Regex("\\bforward\\s+slash\\b", RegexOption.IGNORE_CASE) to "/",
            Regex("\\bbackslash\\b", RegexOption.IGNORE_CASE) to "\\",
            Regex("\\bvertical\\s+bar\\b", RegexOption.IGNORE_CASE) to "|",
            Regex("\\b(?:hashtag|hash\\s+tag)\\s+([A-Za-z0-9_]+)\\b", RegexOption.IGNORE_CASE) to "#$1",
            Regex("\\b(?:hash\\s+(?:sign|symbol|mark)|pound\\s+sign|number\\s+sign)\\b", RegexOption.IGNORE_CASE) to "#",
            Regex("\\b(?:at\\s+the\\s+rate|at\\s+sign|at\\s+symbol)\\b", RegexOption.IGNORE_CASE) to "@",
            Regex("\\b(?:percent\\s+sign|percentage\\s+sign|percent\\s+symbol)\\b", RegexOption.IGNORE_CASE) to "%",
            Regex("\\bdollar\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "$",
            Regex("\\brupee\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "₹",
            Regex("\\beuro\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "€",
            Regex("\\bpound\\s+sterling\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "£",
            Regex("\\byen\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "¥",
            Regex("\\b(?:and\\s+sign|ampersand)\\b", RegexOption.IGNORE_CASE) to "&",
            Regex("\\b(?:asterisk|star\\s+(?:sign|symbol))\\b", RegexOption.IGNORE_CASE) to "*",
            Regex("\\bplus\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "+",
            Regex("\\bminus\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "-",
            Regex("\\bequals?\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "=",
            Regex("\\bless\\s+than\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "<",
            Regex("\\bgreater\\s+than\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to ">",
            Regex("\\bright\\s+arrow\\b", RegexOption.IGNORE_CASE) to "→",
            Regex("\\bleft\\s+arrow\\b", RegexOption.IGNORE_CASE) to "←",
            Regex("\\bdegree(?:s)?\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "°",
            Regex("\\bcopyright\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "©",
            Regex("\\bregistered\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "®",
            Regex("\\btrademark\\s+(?:sign|symbol)\\b", RegexOption.IGNORE_CASE) to "™",
            Regex("\\bunderscore\\b", RegexOption.IGNORE_CASE) to "_",
            Regex("\\btilde\\b", RegexOption.IGNORE_CASE) to "~",
            Regex("\\bcaret\\b", RegexOption.IGNORE_CASE) to "^",
            Regex("\\bapostrophe\\b", RegexOption.IGNORE_CASE) to "'",
            Regex("\\bcolon\\b", RegexOption.IGNORE_CASE) to ":",
            Regex("\\bcomma\\b", RegexOption.IGNORE_CASE) to ",",
            Regex("\\bhyphen\\b", RegexOption.IGNORE_CASE) to "-",
            Regex("\\bdash\\b", RegexOption.IGNORE_CASE) to " — ",
            Regex("\\bslash\\b", RegexOption.IGNORE_CASE) to "/",
            Regex("\\bpipe\\b", RegexOption.IGNORE_CASE) to "|",
        )
        for ((rx, sym) in symbolRules) {
            out = if (sym == "$" || sym == "\\") {
                rx.replace(out) { sym }
            } else {
                rx.replace(out, sym)
            }
        }

        // Context-guarded "exclamation"
        val exclGuards = setOf("a", "an", "the", "with", "that", "this", "no", "his", "her", "my")
        out = Regex("(^|\\s)exclamation\\b", RegexOption.IGNORE_CASE).replace(out) { m ->
            val before = out.substring(0, m.range.first).trim().split(Regex("\\s+")).lastOrNull()?.lowercase() ?: ""
            if (before in exclGuards) m.value else "!"
        }

        // Context-guarded "period"
        val periodGuards = setOf(
            "a", "an", "the", "this", "that", "time", "grace", "trial", "waiting", "notice",
            "probation", "long", "short", "brief", "same", "entire", "whole", "first", "last",
            "next", "certain", "given", "every", "each", "billing", "pay", "school", "class", "history",
        )
        out = Regex("(^|\\s)period\\b", RegexOption.IGNORE_CASE).replace(out) { m ->
            val before = out.substring(0, m.range.first).trim().split(Regex("\\s+")).lastOrNull()?.lowercase() ?: ""
            val after = out.substring(m.range.last + 1).trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: ""
            if (before in periodGuards || after == "of") m.value else "."
        }

        return out
    }

    private class ProtectedText(
        val text: String,
        private val saved: List<String>,
    ) {
        fun restore(input: String): String =
            Regex("\uE000(\\d+)\uE001").replace(input) { m ->
                saved.getOrNull(m.groupValues[1].toIntOrNull() ?: -1) ?: m.value
            }
    }

    private fun protectTokens(input: String): ProtectedText {
        val saved = mutableListOf<String>()
        var text = input
        val masks = listOf(
            URL_RX,
            EMAIL_RX,
            BARE_DOMAIN_RX,
            Regex("\\b\\d+\\.\\d+\\b"),
            Regex("\\b\\d{1,2}:\\d{2}\\b"),
            Regex("\\b(?:e\\.g\\.|i\\.e\\.|Mr\\.|Mrs\\.|Ms\\.|Dr\\.|Prof\\.|vs\\.|etc\\.|U\\.S\\.|U\\.K\\.)", RegexOption.IGNORE_CASE),
        )
        for (rx in masks) {
            text = rx.replace(text) { m ->
                val key = "\uE000${saved.size}\uE001"
                saved.add(m.value)
                key
            }
        }
        return ProtectedText(text, saved)
    }

    fun cleanupPunctuationSpacing(raw: String): String {
        val pt = protectTokens(raw)
        var text = pt.text
            .replace(Regex("[ \\t]+([.,!?:;)\\]}%>])"), "$1")
            .replace(Regex("([(\\[{<])[ \\t]+"), "$1")
            .replace(Regex("\"[ \\t]+([^\"]+)[ \\t]*\""), "\"$1\"")
            .replace(Regex("\"([^\"]+)[ \\t]+\""), "\"$1\"")
            .replace(Regex("\\.{4,}"), "...")
            .replace(Regex("(?<!\\.)\\.{2}(?!\\.)"), ".")
            .replace(Regex(",\\s*\\."), ".")
            .replace(Regex("\\.\\s*,"), ",")
            .replace(Regex("([?!])\\s*[.,]"), "$1")
            .replace(Regex(",\\s*([?!:;])"), "$1")
            .replace(Regex(":\\s*\\."), ":")
            .replace(Regex(";{2,}"), ";")
            .replace(Regex(",{2,}"), ",")
            .replace(Regex("\\?{2,}"), "?")
            .replace(Regex("!{2,}"), "!")
            .replace(Regex("([,!?:;])([A-Za-z0-9(\\[{])"), "$1 $2")
            .replace(Regex("(?<!\\.)\\.([A-Za-z(\\[{])"), ". $1")
            .replace(Regex("([A-Za-z0-9])([(\\[{])"), "$1 $2")
            .replace(Regex("[ \\t]*—[ \\t]*"), " — ")
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        return pt.restore(text)
    }

    fun resolveSpokenSelfCorrections(raw: String): String {
        var text = raw.replace(Regex("[ \\t]+"), " ").trim()
        if (text.isEmpty()) return ""

        text = text.replace(
            Regex("\\b(i|the|a|an|to|we|you|they|it|is|in|on|at|for|and|but|or|of|that|this|my|your)\\s+\\1\\b", RegexOption.IGNORE_CASE),
            "$1",
        )

        val resetRegex = Regex(
            "(?:^|[.!?\\n]\\s*|,?\\s+)(?:oh\\s+)?(?:wait,?\\s+)?(?:scratch\\s+that|never\\s*mind|cancel\\s+that|start\\s+over)\\b[,:.\\s]*",
            RegexOption.IGNORE_CASE,
        )
        repeat(5) {
            val m = resetRegex.find(text) ?: return@repeat
            val beforeCue = text.substring(0, m.range.first)
            val afterCue = text.substring(m.range.last + 1).trim()
            val lastBoundary = maxOf(
                beforeCue.lastIndexOf('.'),
                beforeCue.lastIndexOf('!'),
                beforeCue.lastIndexOf('?'),
                beforeCue.lastIndexOf('\n'),
            )
            val keptPrefix = if (lastBoundary >= 0) beforeCue.substring(0, lastBoundary + 1).trim() else ""
            text = listOf(keptPrefix, afterCue).filter { it.isNotEmpty() }.joinToString(" ").trim()
        }

        val explicitNegationRegex = Regex(
            ",?\\s*sorry[,]?\\s+not\\s+(this|that|him|her|them|it|[A-Za-z0-9:']+(?:\\s+[A-Za-z0-9:']+){0,2}?)\\s*(?:,\\s*)?(?:but\\s+|instead\\s+|make\\s+(?:it|that)\\s+|use\\s+)?(?=[A-Za-z0-9])",
            RegexOption.IGNORE_CASE,
        )
        repeat(5) {
            val m = explicitNegationRegex.find(text) ?: return@repeat
            val before = text.substring(0, m.range.first).trimEnd()
            val negatedToken = m.groupValues[1].trim()
            val after = text.substring(m.range.last + 1).trimStart()
            if (before.isEmpty() || after.isEmpty()) return@repeat

            val lowerNeg = negatedToken.lowercase()
            var trimmedBefore = if (lowerNeg in setOf("this", "that", "him", "her", "them", "it")) {
                val noTime = before.replace(Regex("\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|a\\.m\\.|p\\.m\\.)\\s*$", RegexOption.IGNORE_CASE), "")
                val noProper = before.replace(Regex("\\s+[A-Z][a-z]+(?:\\s+[A-Z][a-z]+)+\\s*$"), "")
                when {
                    noTime != before -> noTime
                    noProper != before -> noProper
                    else -> before.replace(Regex("\\s+[^\\s,;:.!?]+$"), "")
                }
            } else {
                val tailRegex = Regex("(?:^|\\s)${Regex.escape(negatedToken)}[,;:\\s]*$", RegexOption.IGNORE_CASE)
                if (tailRegex.containsMatchIn(before)) {
                    before.replace(tailRegex, "")
                } else {
                    val wordCount = negatedToken.split(Regex("\\s+")).size
                    val words = before.split(Regex("\\s+"))
                    words.take((words.size - wordCount).coerceAtLeast(0)).joinToString(" ")
                }
            }

            val beforeWords = trimmedBefore.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val afterFirst = after.split(Regex("\\s+")).firstOrNull()?.lowercase()?.replace(Regex("[^a-z0-9]"), "") ?: ""
            val beforeLast = beforeWords.lastOrNull()?.lowercase()?.replace(Regex("[^a-z0-9]"), "") ?: ""
            if (beforeLast.isNotEmpty() && beforeLast == afterFirst) {
                trimmedBefore = beforeWords.dropLast(1).joinToString(" ")
            }

            text = "${trimmedBefore.trim()} $after".trim()
        }

        val inlineCueRegex = Regex(
            "(?:,\\s*|\\s+)(?:sorry\\s+(?:make\\s+that|make\\s+it|I\\s+mean)|sorry\\s*,|wait\\s+no\\b|actually\\s+no\\b|I\\s+mean\\b)[,;:\\s]+|,\\s*make\\s+(?:that|it)\\b[,;:\\s]+",
            RegexOption.IGNORE_CASE,
        )
        repeat(5) {
            val m = inlineCueRegex.find(text) ?: return@repeat
            val before = text.substring(0, m.range.first).trimEnd()
            val after = text.substring(m.range.last + 1).trimStart()
            if (before.isEmpty() || after.isEmpty()) return@repeat

            val beforeWords = before.split(Regex("\\s+"))
            val afterWords = after.split(Regex("\\s+"))
            val firstAfterLower = afterWords.first().lowercase().replace(Regex("[^a-z0-9]"), "")

            var overlapIdx = -1
            val startIdx = (beforeWords.size - 6).coerceAtLeast(0)
            for (i in beforeWords.lastIndex downTo startIdx) {
                if (beforeWords[i].lowercase().replace(Regex("[^a-z0-9]"), "") == firstAfterLower) {
                    overlapIdx = i
                    break
                }
            }

            text = if (overlapIdx >= 0) {
                listOf(beforeWords.take(overlapIdx).joinToString(" "), after)
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
                    .trim()
            } else {
                listOf(beforeWords.dropLast(1).joinToString(" "), after)
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
                    .trim()
            }
        }

        return text.replace(Regex("[ \\t]+"), " ").trim()
    }

    private data class EmailParts(
        val isEmail: Boolean,
        val hasSignOff: Boolean,
        val greeting: String,
        val body: String,
        val signOff: String,
    )

    private fun detectEmailParts(text: String): EmailParts {
        var remaining = text.trim()
        var greeting = ""
        var signOff = ""

        val greetingRegex = Regex(
            "^(?:((?:hi|hello|hey|dear)\\s+(?:team|everyone|all|folks|there))|((?:hi|hello|hey|dear)\\s+[A-Za-z][A-Za-z'-]*(?:\\s+[A-Z][a-z'-]+(?=,))?))(?:[,.:;]|\\s+)([\\s\\S]+)$",
            RegexOption.IGNORE_CASE,
        )
        greetingRegex.find(remaining)?.let { m ->
            val rawGreet = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
            val rest = m.groupValues[3].trim()
            if (rest.split(Regex("\\s+")).size >= 3) {
                greeting = "${capitalizeLine(rawGreet)},"
                remaining = rest
            }
        }

        val signOffRegex = Regex(
            "^([\\s\\S]+?)(?:[.,;!]?\\s+)(best\\s+regards|warm\\s+regards|kind\\s+regards|sincerely|cheers|warmly|best|thanks(?:\\s+and\\s+regards)?)[,.\\s]*([A-Z][A-Za-z'-]*(?:\\s+[A-Z][A-Za-z'-]*)?)?[.!\\s]*$",
            RegexOption.IGNORE_CASE,
        )
        signOffRegex.find(remaining)?.let { m ->
            remaining = m.groupValues[1].trim()
            val closing = capitalizeLine(m.groupValues[2].trim())
            val sender = m.groupValues[3].trim()
            signOff = if (sender.isNotEmpty()) "$closing,\n$sender" else "$closing,"
        }

        val hasSignOff = signOff.isNotEmpty()
        val isEmail = greeting.isNotEmpty() || hasSignOff
        return EmailParts(
            isEmail = isEmail,
            hasSignOff = hasSignOff,
            greeting = greeting.ifEmpty { "Hi," },
            body = remaining,
            signOff = signOff.ifEmpty { "Best regards," },
        )
    }

    private fun normalizePronounAndSentences(text: String, autoPunctuation: Boolean): String {
        val pt = protectTokens(text)
        var out = pt.text
            .replace(Regex("\\bi\\b"), "I")
            .replace(Regex("\\bi('(?:m|ll|ve|d))\\b", RegexOption.IGNORE_CASE)) { m ->
                "I${m.groupValues[1].lowercase()}"
            }
            .replace(Regex("\\b(\\d{1,2}(?::\\d{2})?)\\s*(am|pm)\\b", RegexOption.IGNORE_CASE)) { m ->
                "${m.groupValues[1]} ${m.groupValues[2].uppercase()}"
            }
        if (autoPunctuation) {
            out = out.replace(Regex("(^|[.!?]\\s+)([(\\[{\"']*)([a-z])")) { m ->
                "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3].uppercase()}"
            }
        }
        return pt.restore(out)
    }

    private fun formatBodyBlock(
        text: String,
        preferBullets: Boolean,
        autoPunctuation: Boolean,
        smartFormatting: Boolean,
        splitParagraphs: Boolean,
    ): String {
        var formatted = text.trim()
        if (formatted.isEmpty()) return ""

        if (smartFormatting) {
            formatted = formatted
                .replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()

            tryFormatExplicitList(formatted, preferBullets, autoPunctuation)?.let {
                return cleanupPunctuationSpacing(fixBasicGrammar(normalizeMathExpressions(it)))
            }
            formatted = fixBasicGrammar(normalizeMathExpressions(formatted))
            formatted = cleanupPunctuationSpacing(formatted)
        }

        formatted = normalizePronounAndSentences(formatted, autoPunctuation)

        if (autoPunctuation && formatted.isNotEmpty()) {
            formatted = formatted.split("\n").joinToString("\n") { line ->
                val t = line.trim()
                when {
                    t.isEmpty() -> ""
                    PURE_EQUATION_REGEX.matches(t) -> t
                    STANDALONE_EMAIL_RX.matches(t) || URL_RX.matches(t) -> t.lowercase()
                    else -> {
                        val cap = if (STANDALONE_EMAIL_RX.matches(t.split(Regex("\\s+")).firstOrNull() ?: "")) t else capitalizeLine(t)
                        val lastTok = cap.split(Regex("\\s+")).lastOrNull() ?: ""
                        if (Regex("[.!?:\"')\\]}>%]$").containsMatchIn(cap) || STANDALONE_EMAIL_RX.matches(lastTok) || URL_RX.matches(lastTok)) cap else "$cap."
                    }
                }
            }
        }

        if (smartFormatting) {
            val commaClauses = formatted
                .split(Regex(";\\s+|,\\s+(?=(?:and\\s+then|then|also|next|plus|and)\\b)|,\\s+", RegexOption.IGNORE_CASE))
                .map { cleanListItem(it.removeSuffix(".")) }
                .filter { it.isNotEmpty() }

            val sentenceClauses = formatted
                .split(Regex("(?<=[.!?])\\s+|\\n+|;\\s+|,\\s+(?=(?:and\\s+then|then|also|next|plus|and)\\b)|,\\s+", RegexOption.IGNORE_CASE))
                .map { cleanListItem(it.removeSuffix(".")) }
                .filter { it.isNotEmpty() }

            val looksLikeCommaList = !preferBullets && !formatted.contains("\n") &&
                !Regex("[.!?]\\s+").containsMatchIn(formatted) &&
                commaClauses.size >= 3 && commaClauses.all { it.split(Regex("\\s+")).size <= 7 }

            val activeClauses = if (preferBullets) sentenceClauses else commaClauses
            if ((preferBullets && activeClauses.size > 1) || looksLikeCommaList) {
                return activeClauses.joinToString("\n") {
                    val polished = normalizePronounAndSentences(it, autoPunctuation)
                    "• ${if (autoPunctuation) capitalizeLine(polished) else polished}"
                }
            }
        }

        if (splitParagraphs && !formatted.contains("\n\n") && !preferBullets) {
            val sentences = formatted.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotEmpty() }
            if (sentences.size >= 3) {
                val mid = (sentences.size + 1) / 2
                return "${sentences.take(mid).joinToString(" ")}\n\n${sentences.drop(mid).joinToString(" ")}"
            }
        }

        return formatted
    }

    private fun tryFormatExplicitList(
        input: String,
        preferBullets: Boolean,
        autoPunctuation: Boolean,
    ): String? {
        val bulletRegex = Regex(
            "(?:^|\\s)(?:next\\s+bullet|add\\s+bullet|bullet\\s+point|bullet)(?:\\s+point)?\\b[:,-]?\\s*",
            RegexOption.IGNORE_CASE,
        )
        val bulletMatches = bulletRegex.findAll(input).toList()
        if (bulletMatches.isNotEmpty()) {
            val intro = input.substring(0, bulletMatches.first().range.first).trim()
            val items = bulletMatches.mapIndexedNotNull { idx, m ->
                val start = m.range.last + 1
                val end = if (idx + 1 < bulletMatches.size) bulletMatches[idx + 1].range.first else input.length
                cleanListItem(input.substring(start, end)).takeIf { it.isNotEmpty() }?.let {
                    if (autoPunctuation) capitalizeLine(it) else it
                }
            }
            if (items.isNotEmpty()) {
                val lines = items.joinToString("\n") { "• $it" }
                return if (intro.isNotEmpty()) "${formatIntroLine(intro)}\n$lines" else lines
            }
        }

        val numberedRegex = Regex(
            "(?:^|\\s)(?:(?:point|number|step|item)\\s+(?:one|two|three|four|five|six|seven|eight|nine|ten|\\d+)|\\d{1,2}[.)]|(?:firstly|secondly|thirdly|fourthly|fifthly)|(?:first|second|third|fourth|fifth)(?!\\s+(?:sentence|paragraph|thing|time|day|week|month|year|half|place|round|draft|pass))(?=[,\\s]))[,:.)-]?\\s+",
            RegexOption.IGNORE_CASE,
        )
        val numberedMatches = numberedRegex.findAll(input).toList()
        if (numberedMatches.size >= 2) {
            val intro = input.substring(0, numberedMatches.first().range.first).trim()
            val items = numberedMatches.mapIndexedNotNull { idx, m ->
                val start = m.range.last + 1
                val end = if (idx + 1 < numberedMatches.size) numberedMatches[idx + 1].range.first else input.length
                cleanListItem(input.substring(start, end)).takeIf { it.isNotEmpty() }?.let {
                    if (autoPunctuation) capitalizeLine(it) else it
                }
            }
            if (items.size >= 2) {
                val lines = items.mapIndexed { idx, item ->
                    if (preferBullets) "• $item" else "${idx + 1}. $item"
                }.joinToString("\n")
                return if (intro.isNotEmpty()) "${formatIntroLine(intro)}\n$lines" else lines
            }
        }

        return null
    }

    private fun capitalizeLine(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        val firstTok = t.split(Regex("\\s+")).firstOrNull() ?: ""
        if (STANDALONE_EMAIL_RX.matches(firstTok) || URL_RX.matches(firstTok)) return t
        return Regex("^([(\\[{\"']*)([a-z])").replace(t) { m ->
            "${m.groupValues[1]}${m.groupValues[2].uppercase()}"
        }
    }

    private fun cleanListItem(text: String): String = text
        .trim()
        .replace(Regex("^[,;:\\-•–—.\\s]+"), "")
        .replace(Regex("^(?:and\\s+then|and|then|also|next)\\s+", RegexOption.IGNORE_CASE), "")
        .replace(Regex("[,;.\\s]+(?:and)?$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun formatIntroLine(intro: String): String {
        val cleaned = intro.trim().replace(Regex("[,;\\s]+$"), "")
        if (cleaned.isEmpty()) return ""
        val cap = capitalizeLine(cleaned)
        return if (Regex("[:.!?]$").containsMatchIn(cap)) cap else "$cap:"
    }

    private val PURE_EQUATION_REGEX =
        Regex("^(?:(?:MPC|MPS|APC|APS|GDP|CPI|[A-Z]|[xyabn])\\s*=\\s*)?\\d+(?:\\.\\d+)?\\s*[+\\-×÷]\\s*\\d+(?:\\.\\d+)?\\s*=\\s*-?\\d+(?:\\.\\d+)?$")

    private val BOUNDED_UNIT_RATIOS = setOf("MPC", "MPS", "APC", "APS")

    private val MATH_WORD_TO_NUM = mapOf(
        "zero" to 0.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0,
        "five" to 5.0, "six" to 6.0, "seven" to 7.0, "eight" to 8.0, "nine" to 9.0,
        "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "thirteen" to 13.0,
        "fourteen" to 14.0, "fifteen" to 15.0, "sixteen" to 16.0, "seventeen" to 17.0,
        "eighteen" to 18.0, "nineteen" to 19.0, "twenty" to 20.0,
    )

    private fun parseMathNumber(token: String): Double? {
        val clean = token.trim().lowercase()
        return clean.toDoubleOrNull() ?: MATH_WORD_TO_NUM[clean]
    }

    private fun formatNum(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    fun normalizeMathExpressions(input: String): String {
        if (input.isEmpty()) return input
        val numTok = "(?:\\d+(?:\\.\\d+)?|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty)"
        val opTok = "(?:multiplied\\s+by|multiply\\s+by|divided\\s+by|divide\\s+by|plus|minus|times|over|\\+|-|×|÷|\\*|\\/)"
        val eqTok = "(?:is\\s+equal\\s+to|equals\\s+to|equal\\s+to|equals|=)"

        val binaryRegex = Regex(
            "(^|\\s)($numTok)\\s+($opTok)\\s+($numTok)\\s+$eqTok\\s+(?:(to|two|2)\\s+)?($numTok)(?=\\b|[.,!?;:]|$)",
            RegexOption.IGNORE_CASE,
        )
        var text = binaryRegex.replace(input) { m ->
            val a = parseMathNumber(m.groupValues[2]) ?: return@replace m.value
            val b = parseMathNumber(m.groupValues[4]) ?: return@replace m.value
            val rawRhs = m.groupValues[6].trim().lowercase()
            var rhs = parseMathNumber(rawRhs) ?: return@replace m.value
            val rawOp = m.groupValues[3].trim().lowercase().replace(Regex("\\s+"), " ")
            val op = when (rawOp) {
                "plus", "+" -> "+"
                "minus", "-" -> "-"
                "times", "multiplied by", "multiply by", "x", "*", "×" -> "×"
                "divided by", "divide by", "over", "/", "÷" -> "÷"
                else -> rawOp
            }
            val expected = when (op) {
                "+" -> a + b
                "-" -> a - b
                "×" -> a * b
                "÷" -> if (b == 0.0) null else a / b
                else -> null
            }
            if (expected != null && expected.isFinite()) {
                val isNumericRhs = Regex("^\\d+(?:\\.\\d+)?$").matches(rawRhs)
                if (isNumericRhs && kotlin.math.abs(rhs - expected) > 1e-6 && rawRhs.length >= 2 && rawRhs.startsWith("2")) {
                    val stripped = rawRhs.substring(1).toDoubleOrNull()
                    if (stripped != null && kotlin.math.abs(stripped - expected) < 1e-6) {
                        rhs = stripped
                    }
                }
            }
            "${m.groupValues[1]}${formatNum(a)} $op ${formatNum(b)} = ${formatNum(rhs)}"
        }

        val varRegex = Regex("\\b(MPC|MPS|APC|APS|GDP|CPI|[A-Z]|[xyabn])\\s+$eqTok\\s+(?:(to|two|2)\\s+)?($numTok)\\b")
        text = varRegex.replace(text) { m ->
            val variable = m.groupValues[1]
            val rawRhs = m.groupValues[3].trim().lowercase()
            var rhs = parseMathNumber(rawRhs) ?: return@replace m.value
            if (variable in BOUNDED_UNIT_RATIOS && Regex("^\\d+(?:\\.\\d+)?$").matches(rawRhs) && rawRhs.startsWith("2") && rhs >= 20.0 && rhs <= 21.0) {
                val stripped = rawRhs.substring(1).toDoubleOrNull()
                if (stripped != null && stripped in 0.0..1.0) {
                    rhs = stripped
                }
            }
            "$variable = ${formatNum(rhs)}"
        }

        val trimmed = text.trim().removeSuffix(".")
        if (PURE_EQUATION_REGEX.matches(trimmed)) {
            return trimmed
        }
        return text
    }

    private fun preserveCase(source: String, replacement: String): String =
        if (source.isNotEmpty() && source[0].isUpperCase()) {
            replacement.replaceFirstChar { it.uppercaseChar() }
        } else {
            replacement
        }

    private val DID_PAST_TO_BASE = mapOf(
        "went" to "go", "came" to "come", "ate" to "eat", "saw" to "see",
        "took" to "take", "made" to "make", "wrote" to "write", "knew" to "know",
        "bought" to "buy", "gave" to "give", "told" to "tell", "got" to "get",
        "found" to "find",
    )

    private val HAVE_MODAL_GUARDS = setOf(
        "to", "will", "would", "could", "should", "can", "may", "might", "must", "does", "did", "let", "help", "make",
    )

    private val FIXED_BRANDS = setOf("I'm", "I've", "GitHub", "WhatsApp", "YouTube", "LinkedIn", "iPhone", "TinyFlow", "TinyASR")

    fun fixBasicGrammar(input: String): String {
        if (input.isEmpty()) return input
        val pt = protectTokens(input)
        var text = pt.text

        val contractions = listOf(
            Regex("\\bdont\\b", RegexOption.IGNORE_CASE) to "don't",
            Regex("\\bdoesnt\\b", RegexOption.IGNORE_CASE) to "doesn't",
            Regex("\\bdidnt\\b", RegexOption.IGNORE_CASE) to "didn't",
            Regex("\\bwont\\b", RegexOption.IGNORE_CASE) to "won't",
            Regex("\\bcant\\b", RegexOption.IGNORE_CASE) to "can't",
            Regex("\\bcouldnt\\b", RegexOption.IGNORE_CASE) to "couldn't",
            Regex("\\bshouldnt\\b", RegexOption.IGNORE_CASE) to "shouldn't",
            Regex("\\bwouldnt\\b", RegexOption.IGNORE_CASE) to "wouldn't",
            Regex("\\bisnt\\b", RegexOption.IGNORE_CASE) to "isn't",
            Regex("\\barent\\b", RegexOption.IGNORE_CASE) to "aren't",
            Regex("\\bwasnt\\b", RegexOption.IGNORE_CASE) to "wasn't",
            Regex("\\bwerent\\b", RegexOption.IGNORE_CASE) to "weren't",
            Regex("\\bhavent\\b", RegexOption.IGNORE_CASE) to "haven't",
            Regex("\\bhasnt\\b", RegexOption.IGNORE_CASE) to "hasn't",
            Regex("\\bhadnt\\b", RegexOption.IGNORE_CASE) to "hadn't",
            Regex("\\btheyre\\b", RegexOption.IGNORE_CASE) to "they're",
            Regex("\\byoure\\b", RegexOption.IGNORE_CASE) to "you're",
            Regex("\\bthats\\b", RegexOption.IGNORE_CASE) to "that's",
            Regex("\\bwhats\\b", RegexOption.IGNORE_CASE) to "what's",
            Regex("\\bheres\\b", RegexOption.IGNORE_CASE) to "here's",
            Regex("\\btheres\\b", RegexOption.IGNORE_CASE) to "there's",
            Regex("\\bim\\b", RegexOption.IGNORE_CASE) to "I'm",
            Regex("\\bive\\b", RegexOption.IGNORE_CASE) to "I've",
            Regex("\\bweve\\b", RegexOption.IGNORE_CASE) to "we've",
            Regex("\\btheyve\\b", RegexOption.IGNORE_CASE) to "they've",
            Regex("\\byouve\\b", RegexOption.IGNORE_CASE) to "you've",
            Regex("\\byoull\\b", RegexOption.IGNORE_CASE) to "you'll",
            Regex("\\btheyll\\b", RegexOption.IGNORE_CASE) to "they'll",
            Regex("\\bwouldve\\b", RegexOption.IGNORE_CASE) to "would've",
            Regex("\\bcouldve\\b", RegexOption.IGNORE_CASE) to "could've",
            Regex("\\bshouldve\\b", RegexOption.IGNORE_CASE) to "should've",
            Regex("\\balot\\b", RegexOption.IGNORE_CASE) to "a lot",
            Regex("\\bthankyou\\b", RegexOption.IGNORE_CASE) to "thank you",
            Regex("\\bincase\\b", RegexOption.IGNORE_CASE) to "in case",
            Regex("\\baswell\\b", RegexOption.IGNORE_CASE) to "as well",
            Regex("\\binfact\\b", RegexOption.IGNORE_CASE) to "in fact",
            Regex("\\batleast\\b", RegexOption.IGNORE_CASE) to "at least",
            Regex("\\beverytime\\b", RegexOption.IGNORE_CASE) to "every time",
            Regex("\\bnoone\\b", RegexOption.IGNORE_CASE) to "no one",
            Regex("\\beachother\\b", RegexOption.IGNORE_CASE) to "each other",
            Regex("\\bgithub\\b", RegexOption.IGNORE_CASE) to "GitHub",
            Regex("\\bwhatsapp\\b", RegexOption.IGNORE_CASE) to "WhatsApp",
            Regex("\\byoutube\\b", RegexOption.IGNORE_CASE) to "YouTube",
            Regex("\\blinkedin\\b", RegexOption.IGNORE_CASE) to "LinkedIn",
            Regex("\\biphone\\b", RegexOption.IGNORE_CASE) to "iPhone",
            Regex("\\btinyflow\\b", RegexOption.IGNORE_CASE) to "TinyFlow",
            Regex("\\btinyasr\\b", RegexOption.IGNORE_CASE) to "TinyASR",
        )
        for ((rx, rep) in contractions) {
            text = rx.replace(text) { m -> if (rep in FIXED_BRANDS) rep else preserveCase(m.value, rep) }
        }

        text = text
            .replace(Regex("\\b(could|would|should|might|must)\\s+of\\b", RegexOption.IGNORE_CASE)) {
                "${it.groupValues[1]} have"
            }
            .replace(Regex("\\b(suppose|use)\\s+to\\b", RegexOption.IGNORE_CASE)) {
                "${it.groupValues[1]}d to"
            }
            .replace(Regex("\\bmore\\s+(better|faster|easier|harder|cheaper|closer|simpler)\\b", RegexOption.IGNORE_CASE)) {
                it.groupValues[1]
            }
            .replace(Regex("\\b(he|she|it)\\s+(?:are|am)\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} is" }
            .replace(Regex("\\b(we|they|you)\\s+(?:is|am)\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} are" }
            .replace(Regex("\\b(we|they|you)\\s+was\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} were" }
            .replace(Regex("\\b(I)\\s+(?:is|are)\\b", RegexOption.IGNORE_CASE), "I am")
            .replace(Regex("\\b(he|she|it)\\s+don't\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} doesn't" }
            .replace(Regex("\\b(he|she|it)\\s+do\\s+not\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} does not" }
            .replace(Regex("\\b(I|we|they|you)\\s+has\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} have" }
            .replace(Regex("(?:(\\b[A-Za-z]+)\\s+)?\\b(he|she|it)\\s+have\\b", RegexOption.IGNORE_CASE)) { m ->
                val prev = m.groupValues[1]
                if (prev.lowercase() in HAVE_MODAL_GUARDS) m.value
                else if (prev.isNotEmpty()) "$prev ${m.groupValues[2]} has"
                else "${m.groupValues[2]} has"
            }
            .replace(Regex("\\b(didn't|did\\s+not)\\s+(went|came|ate|saw|took|made|wrote|knew|bought|gave|told|got|found)\\b", RegexOption.IGNORE_CASE)) {
                "${it.groupValues[1]} ${DID_PAST_TO_BASE[it.groupValues[2].lowercase()] ?: it.groupValues[2]}"
            }
            .replace(Regex("\\b(a)\\s+(hour|honest|honor|honour|heir)\\b", RegexOption.IGNORE_CASE)) {
                "${preserveCase(it.groupValues[1], "an")} ${it.groupValues[2]}"
            }
            .replace(Regex("\\b(a)\\s+(?=(?:[aeiou][a-z]+))(?!(?:uni|use|usu|eur|one|once|utop|uk\\b|url\\b|usb\\b))([a-z]+)", RegexOption.IGNORE_CASE)) {
                "${preserveCase(it.groupValues[1], "an")} ${it.groupValues[2]}"
            }
            .replace(Regex("\\b(an)\\s+(?![aeiou])(?!(?:hour|honest|honor|honour|heir)\\b)([bcdfgjklmnpqrstvwxyz][a-z]{2,})\\b")) {
                "${preserveCase(it.groupValues[1], "a")} ${it.groupValues[2]}"
            }
            .replace(Regex("\\b(An)\\s+(?![aeiou])(?!(?:hour|honest|honor|honour|heir)\\b)([bcdfgjklmnpqrstvwxyz][a-z]{2,})\\b")) {
                "A ${it.groupValues[2]}"
            }

        return pt.restore(text)
    }
}
