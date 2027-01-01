package com.tinyflow.app.asr

/**
 * On-device Wispr Flow-grade refiner for offline / local-fallback TinyASR transcripts.
 * Handles filler removal, spoken self-corrections ("sorry not this but that"),
 * automatic email detection, numbered points, bullet lists, and paragraph breaks
 * without requiring manual style switching.
 */
object LocalDictationRefiner {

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

    fun resolveSpokenSelfCorrections(raw: String): String {
        var text = raw.replace(Regex("[ \\t]+"), " ").trim()
        if (text.isEmpty()) return ""

        text = text.replace(
            Regex("\\b(i|the|a|an|to|we|you|they|it|is|in|on|at|for|and|but|or|of)\\s+\\1\\b", RegexOption.IGNORE_CASE),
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
        var out = text
            .replace(Regex("\\bi\\b"), "I")
            .replace(Regex("\\bi('(?:m|ll|ve|d))\\b", RegexOption.IGNORE_CASE)) { m ->
                "I${m.groupValues[1].lowercase()}"
            }
            .replace(Regex("\\b(\\d{1,2}(?::\\d{2})?)\\s*(am|pm)\\b", RegexOption.IGNORE_CASE)) { m ->
                "${m.groupValues[1]} ${m.groupValues[2].uppercase()}"
            }
        if (autoPunctuation) {
            out = out.replace(Regex("(^|[.!?]\\s+)([a-z])")) { m ->
                "${m.groupValues[1]}${m.groupValues[2].uppercase()}"
            }
        }
        return out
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
                .replace(Regex("\\b(?:new|next)\\s+paragraph\\b[.,:;]?", RegexOption.IGNORE_CASE), "\n\n")
                .replace(Regex("\\b(?:new|next)\\s+line\\b[.,:;]?", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()

            tryFormatExplicitList(formatted, preferBullets, autoPunctuation)?.let {
                return fixBasicGrammar(normalizeMathExpressions(it))
            }
            formatted = fixBasicGrammar(normalizeMathExpressions(formatted))
        }

        formatted = normalizePronounAndSentences(formatted, autoPunctuation)

        if (autoPunctuation && formatted.isNotEmpty()) {
            formatted = formatted.split("\n").joinToString("\n") { line ->
                val t = line.trim()
                if (t.isEmpty()) "" else if (PURE_EQUATION_REGEX.matches(t)) t else {
                    val cap = capitalizeLine(t)
                    if (Regex("[.!?:]$").containsMatchIn(cap)) cap else "$cap."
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
        return if (t.isEmpty()) "" else t.replaceFirstChar { it.uppercaseChar() }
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

    fun fixBasicGrammar(input: String): String {
        if (input.isEmpty()) return input
        var text = input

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
            Regex("\\balot\\b", RegexOption.IGNORE_CASE) to "a lot",
        )
        for ((rx, rep) in contractions) {
            text = rx.replace(text) { m -> if (rep.startsWith("I")) rep else preserveCase(m.value, rep) }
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

        return text
    }
}

