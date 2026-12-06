package io.legado.app.model.localBook

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlin.math.ln
import kotlin.math.min

/**
 * Pure helper for TXT chapter rule scoring, title cleanup, and leading-title stripping.
 */
object TxtTocHelper {

    data class RuleCandidate(
        val name: String,
        val rule: String,
        val id: Long = 0L,
        val serialNumber: Int = 0,
    )

    private val leadingNoiseRegex = Regex("^[\\s　\\t\\r\\n]+")
    private val trailingNoiseRegex = Regex("[\\s　\\t\\r\\n]+$")
    private val markdownHeadingRegex = Regex("^#{1,6}[\\s　\\t]+")
    private val leadingDecorRegex = Regex("^(?:={3,}|-{3,})[\\s　\\t]*")
    private val internalSpacesRegex = Regex("[\\t ]{2,}")
    private val separatorLineRegex = Regex("^[ 　\\t]*(?:[-─━—=~～*]{5,})[ 　\\t]*$")
    private val strongExplicitChapterRegex = Regex(
        "^(?:(?:正文|VIP卷?|公众卷?|免费卷?|最新章节)[ 　\\t:：\\-—]{1,4})?(?:[【\\[〔〖][^】\\]〕〗]{1,8}[】\\]〕〗][ 　\\t]*)?第\\s{0,4}[\\d０-９〇零一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+(?:[.\\-－][\\d０-９]{1,3})?\\s{0,4}[章话話]"
    )
    private val trailingBracketSummaryRegex = Regex("(?:\\([^()]*\\)|（[^（）]*）|【[^【】]*】|\\[[^\\[\\]]*\\])+$")
    private val volumeHeaderRegex = Regex(
        "^(?:第\\s{0,4}[\\d０-９〇零一二两三四五六七八九十百千万]+\\s{0,4}[卷部篇]|卷\\s{0,2}[\\d０-９〇零一二两三四五六七八九十百千万]+|[【〔〖「『〈［\\[]第\\s{0,4}[\\d０-９〇零一二两三四五六七八九十百千万]+\\s{0,4}[章卷部篇])"
    )
    private val chapterPrefixStripRegex = Regex(
        "^(?:(?:正文|VIP卷?|公众卷?|免费卷?|最新章节)[ 　\\t:：\\-—]{1,4})?第\\s{0,4}[\\d０-９〇零一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+(?:[.\\-－][\\d０-９]{1,3})?\\s{0,4}[章节话話回][ 　\\t:：、.·\\-—]*"
    )

    private val unindentedHeadingFallbackPattern =
        "^(?![ 　\\t])(?![「『“\"（(\\-─━—=~～*#\\r\\n])(?!(?:作者|日文原名|原名|书名|收录范围|字数|来源|状态|简介|标签|类别|更新)[:：])[^。！？!?，,；;、\\r\\n]{1,36}(?<![ 　\\t，,、；;：:。！？!?\"”」』])$"
    private val blankFramedHeadingFallbackPattern =
        "(?<=\\n[ 　\\t]{0,4}\\r?\\n)[ 　\\t]{0,4}(?![「『“\"（(\\-─━—=~～*#\\r\\n])(?!(?:作者|日文原名|原名|书名|收录范围|字数|来源|状态|简介|标签|类别|更新)[:：])[^。！？!?，,；;、\\r\\n]{1,36}(?<![ 　\\t，,、；;：:。！？!?\"”」』])(?=\\r?\\n[ 　\\t]{0,4}\\r?\\n)"

    private val dialogueStartChars = setOf('“', '「', '『', '"', '\'', '—', '…', '（', '(')
    private val sentenceEndingNoiseChars = setOf('，', ',', '、', '；', ';', '：', ':')
    private val proseContinuationAfterMarkerRegex = Regex(
        "^(?:第\\s{0,4}[\\d０-９〇零一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+\\s{0,4}[章节卷集部篇回话話幕]|序章|番外|后记|简介|正文|大结局)(?:里|中|的|就|被|把|是|有|说|道|了|着|过|给|让|也|还|又|都|却|已经|还没|刚刚|突然|居然|竟然|起来|轴|车厢|手机|竹简|论文)"
    )

    private val sectionPairOrdinalRegex = Regex("^(\\d{1,3})[-－.](\\d{1,4})(?:\\s|$)")
    private val chapterOrdinalRegex = Regex(
        "^(?:[^ 　\\t\\r\\n]{1,18}[ 　\\t]{1,3}(?=第))?(?:#{1,6}[\\s　\\t]+)?[【〔〖「『〈［\\[◆★☆]?(?:第\\s{0,4}|[Cc]hapter\\s{0,4}|[Ee]pisode\\s{0,4}|[Ee][Pp]\\s{0,4}|[Cc][Hh]\\.?\\s{0,4}|[Pp]art\\s{0,4}|[Ss]ection\\s{0,4}|[卷章话話]\\s{0,2})?([\\d０-９〇零一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+)"
    )

    private val explicitChapterRuleHint = Regex("第|Chapter|Episode|Section|Part|序|终章|后记|番外|#{1,6}|プロローグ")
    private val looseRuleHint = Regex("""\^\\S\.|\\d\{1,5\}\\\.\?|\[一-龥\]""")

    /**
     * Cleans raw matched heading text for display in TOC while preserving meaningful characters.
     */
    fun cleanChapterTitle(rawTitle: String): String {
        val cleaned = rawTitle
            .replace(leadingNoiseRegex, "")
            .replace(trailingNoiseRegex, "")
            .replace(markdownHeadingRegex, "")
            .replace(leadingDecorRegex, "")
            .replace(internalSpacesRegex, " ")
            .trim()
        return cleaned.ifEmpty { rawTitle.trim() }
    }

    /**
     * Strips the chapter heading from the beginning of a raw chapter body without accidentally
     * slicing inside the body text when the heading was cleaned or normalized.
     */
    fun stripLeadingTitle(rawContent: String, cleanedTitle: String): String {
        if (rawContent.isEmpty()) return rawContent
        val firstBreak = rawContent.indexOf('\n')
        val firstLine = if (firstBreak >= 0) rawContent.substring(0, firstBreak) else rawContent
        val normalizedFirstLine = cleanChapterTitle(firstLine)
        if (cleanedTitle.isNotEmpty() && normalizedFirstLine == cleanedTitle) {
            val rest = if (firstBreak >= 0) rawContent.substring(firstBreak + 1) else ""
            return stripLeadingSeparatorLine(rest)
        }
        val trimmedStart = rawContent.trimStart { it == ' ' || it == '\t' || it == '　' || it == '\r' || it == '\n' }
        if (cleanedTitle.isNotEmpty() && trimmedStart.startsWith(cleanedTitle)) {
            return stripLeadingSeparatorLine(trimmedStart.substring(cleanedTitle.length))
        }
        return rawContent
    }

    private fun stripLeadingSeparatorLine(content: String): String {
        if (content.isEmpty()) return content
        val trimmedLeadingBreaks = content.trimStart { it == '\r' || it == '\n' }
        val lineEnd = trimmedLeadingBreaks.indexOf('\n')
        val firstLine = if (lineEnd >= 0) {
            trimmedLeadingBreaks.substring(0, lineEnd).trimEnd('\r')
        } else {
            trimmedLeadingBreaks.trimEnd('\r')
        }
        if (separatorLineRegex.matches(firstLine)) {
            return if (lineEnd >= 0) trimmedLeadingBreaks.substring(lineEnd + 1) else ""
        }
        return content
    }

    /**
     * Scores enabled TXT TOC rules against a content sample and returns the highest-confidence pattern.
     */
    fun selectBestRule(
        content: String,
        rules: List<RuleCandidate>,
        onInvalidRegex: ((RuleCandidate, PatternSyntaxException) -> Unit)? = null
    ): Pattern? {
        if (content.isBlank() || rules.isEmpty()) return null

        var bestPattern: Pattern? = null
        var bestScore = 0.0

        for (candidate in rules) {
            if (candidate.rule.isBlank()) continue
            val pattern = try {
                Pattern.compile(candidate.rule, Pattern.MULTILINE)
            } catch (e: PatternSyntaxException) {
                onInvalidRegex?.invoke(candidate, e)
                continue
            }
            val score = scoreRule(content, candidate, pattern)
            if (score > bestScore) {
                bestScore = score
                bestPattern = pattern
            }
        }
        if (bestPattern != null) {
            return bestPattern
        }
        return selectStructuralFallbackRule(content)
    }

    /**
     * Adaptive layout fallback when no explicit regex rule matches (e.g., unnumbered poetic titles
     * framed by blank lines or unindented titles inside an indented-paragraph Chinese TXT).
     */
    private fun selectStructuralFallbackRule(content: String): Pattern? {
        // 1. Check whether body paragraphs are predominantly indented (e.g. "　　" or "  ")
        var longLineCount = 0
        var indentedLongLineCount = 0
        for (line in content.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.length >= 25) {
                longLineCount++
                if (line.startsWith("　") || line.startsWith("  ") || line.startsWith("\t")) {
                    indentedLongLineCount++
                }
            }
            if (longLineCount >= 200) break
        }
        if (longLineCount >= 20 && indentedLongLineCount.toDouble() / longLineCount >= 0.55) {
            val p = Pattern.compile(unindentedHeadingFallbackPattern, Pattern.MULTILINE)
            val candidate = RuleCandidate("adaptive_unindented", unindentedHeadingFallbackPattern, -901L, 90)
            if (isValidFallbackScore(content, candidate, p)) {
                return p
            }
        }

        // 2. Blank-line-framed short standalone headings
        val blankPattern = Pattern.compile(blankFramedHeadingFallbackPattern, Pattern.MULTILINE)
        val blankCandidate = RuleCandidate("adaptive_blank_framed", blankFramedHeadingFallbackPattern, -902L, 91)
        if (isValidFallbackScore(content, blankCandidate, blankPattern)) {
            return blankPattern
        }
        return null
    }

    private fun isValidFallbackScore(
        content: String,
        candidate: RuleCandidate,
        pattern: Pattern,
    ): Boolean {
        val matcher = pattern.matcher(content)
        var count = 0
        var lastEnd = -1
        var firstStart = -1
        var lastStart = -1
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            val text = matcher.group()
            if (text.isBlank()) continue
            if (!isStandaloneLineMatch(content, start, end)) continue
            if (lastEnd >= 0 && start - lastEnd < 300) continue
            if (firstStart < 0) firstStart = start
            lastStart = start
            lastEnd = end
            count++
            if (count >= 200) break
        }
        if (count < 3) return false
        val avgGap = (lastStart - firstStart).toDouble() / (count - 1)
        if (avgGap < 500.0 || avgGap > 45_000.0) return false
        return scoreRule(content, candidate, pattern) > 0.0
    }

    internal fun scoreRule(content: String, candidate: RuleCandidate, pattern: Pattern): Double {
        val matcher = pattern.matcher(content)
        // Filter out mid-line matches and collapse dense TOC-index blocks inline so a 400+ line
        // inline table of contents at the top of a file never exhausts the match budget.
        val bodyHits = ArrayList<MatchHit>()
        var lastAcceptedEnd = -1
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            val text = matcher.group()
            if (text.isBlank()) continue
            if (!isStandaloneLineMatch(content, start, end)) continue
            if (isLikelyProseFalsePositive(text)) continue
            if (lastAcceptedEnd >= 0 && start - lastAcceptedEnd < 120) {
                continue
            }
            bodyHits.add(MatchHit(start, end, text))
            lastAcceptedEnd = end
            if (bodyHits.size >= 400) break
        }

        val validCount = bodyHits.size
        if (validCount == 0) return 0.0

        val specificityWeight = computeSpecificityWeight(candidate)
        // Require at least 2 spaced chapters for weak/generic rules; allow 1 only for strong explicit rules on short samples
        if (validCount == 1 && (specificityWeight < 1.3 || content.length > 60_000)) {
            return 0.0
        }

        // Evaluate title cleanliness & sentence noise ratio
        var noisyCount = 0
        var totalTitleLen = 0
        val ordinals = ArrayList<Long>()
        for (hit in bodyHits) {
            val clean = cleanChapterTitle(hit.text)
            totalTitleLen += clean.length
            if (isNoisyMatch(clean)) {
                noisyCount++
            }
            extractOrdinal(clean)?.let { ordinals.add(it) }
        }
        val noiseRatio = noisyCount.toDouble() / validCount
        if (noiseRatio > 0.45) {
            return 0.0
        }

        // Monotonic ordinal continuity bonus / penalty (crucial for distinguishing "1、" lists from chapters).
        // Evaluate section-pair ordinals (X-Y, encoded >= 10_000) separately from plain chapter ordinals
        // so interleaved arc headers ("【第2章】") and sub-episodes ("1-6" -> "2-1") don't falsely look like resets.
        val pairOrdinals = ordinals.filter { it >= 10_000L }
        val plainOrdinals = ordinals.filter { it < 10_000L }
        val primaryOrdinals = if (pairOrdinals.size >= 3 && pairOrdinals.size >= plainOrdinals.size) {
            pairOrdinals
        } else {
            plainOrdinals
        }
        var ordinalFactor = 1.0
        if (primaryOrdinals.size >= 3) {
            var monotonicSteps = 0
            var backwardOrResetSteps = 0
            for (i in 1 until primaryOrdinals.size) {
                val prev = primaryOrdinals[i - 1]
                val curr = primaryOrdinals[i]
                val diff = curr - prev
                val isSectionRollover = prev >= 10_000L && curr >= 10_000L
                    && (curr / 10_000L) - (prev / 10_000L) == 1L
                    && (curr % 10_000L) <= 2L
                when {
                    diff in 1..3 || isSectionRollover -> monotonicSteps++
                    diff <= 0 -> backwardOrResetSteps++
                }
            }
            val totalTransitions = primaryOrdinals.size - 1
            val monoRatio = monotonicSteps.toDouble() / totalTransitions
            val resetRatio = backwardOrResetSteps.toDouble() / totalTransitions
            ordinalFactor += monoRatio * 0.65
            if (resetRatio > 0.35) {
                // Strong signal of repeated in-text numbered lists (1, 2, 3, 1, 2...)
                ordinalFactor *= 0.35
            }
        }

        // Spacing sanity: ideal chapters average between ~500 and ~35,000 chars
        val avgGap = if (validCount >= 2) {
            (bodyHits.last().start - bodyHits.first().start).toDouble() / (validCount - 1)
        } else {
            content.length.toDouble()
        }
        val spacingFactor = when {
            avgGap < 300.0 -> 0.4
            avgGap < 800.0 -> 0.85
            avgGap <= 40_000.0 -> 1.15
            else -> 0.9
        }

        val avgTitleLen = totalTitleLen.toDouble() / validCount
        val lengthFactor = when {
            avgTitleLen <= 2.0 -> 0.75
            avgTitleLen <= 45.0 -> 1.0
            avgTitleLen <= 75.0 -> 0.9
            else -> 0.6
        }

        // Diminishing returns on count so an explicit chapter rule with 20 real chapters
        // beats a noisy numeric rule with 35 accidental hits.
        val countScore = min(validCount, 12).toDouble() + ln(1.0 + (validCount - min(validCount, 12)).coerceAtLeast(0)) * 3.0
        val cleanFactor = (1.0 - noiseRatio * 0.9).coerceAtLeast(0.1)

        // Small tie-breaker favoring earlier serialNumber rules
        val orderBonus = 1.0 + (1.0 / (20.0 + candidate.serialNumber.coerceAtLeast(0))) * 0.1

        return countScore * specificityWeight * ordinalFactor * spacingFactor * lengthFactor * cleanFactor * orderBonus
    }

    private fun computeSpecificityWeight(candidate: RuleCandidate): Double {
        val rule = candidate.rule
        return when {
            candidate.id == -1L -> 1.85
            candidate.id == -28L -> 1.80
            candidate.id == -2L -> 1.75
            candidate.id == -27L -> 1.70
            candidate.id == -30L -> 1.65
            candidate.id == -12L -> 1.60
            candidate.id == -26L -> 1.55
            candidate.id == -29L -> 1.25
            explicitChapterRuleHint.containsMatchIn(rule) -> 1.45
            looseRuleHint.containsMatchIn(rule) -> 0.6
            else -> 1.0
        }
    }

    /**
     * Checks whether two consecutive headings with blank content between them are a pirate-site
     * doubled chapter heading (e.g., "第300章麻袍加老" followed by "第三百零二章麻袍加老").
     */
    fun isDuplicateDoubleHeading(prevTitle: String, currTitle: String): Boolean {
        if (prevTitle == currTitle) return true
        // Preserve genuine Volume -> First Chapter hierarchy
        if (volumeHeaderRegex.containsMatchIn(prevTitle)) return false
        val prevMatch = chapterPrefixStripRegex.find(prevTitle) ?: return false
        val currMatch = chapterPrefixStripRegex.find(currTitle) ?: return false
        val prevTail = prevTitle.substring(prevMatch.range.last + 1)
            .replace(trailingBracketSummaryRegex, "")
            .replace(Regex("[\\s　【】\\[\\]()（）!！?？:：，,。]+"), "")
        val currTail = currTitle.substring(currMatch.range.last + 1)
            .replace(trailingBracketSummaryRegex, "")
            .replace(Regex("[\\s　【】\\[\\]()（）!！?？:：，,。]+"), "")
        if (prevTail.isEmpty() && currTail.isEmpty()) return true
        if (prevTail == currTail) return true
        val minLen = min(prevTail.length, currTail.length)
        if (minLen >= 2 && (prevTail.startsWith(currTail) || currTail.startsWith(prevTail)
                || prevTail.contains(currTail) || currTail.contains(prevTail))
        ) {
            return true
        }
        return false
    }

    /**
     * Checks whether a matched line is clearly body prose rather than a genuine chapter heading,
     * preventing false splits on wild Chinese webnovels without harming valid titles.
     */
    fun isLikelyProseFalsePositive(rawLine: String): Boolean {
        val clean = cleanChapterTitle(rawLine)
        if (clean.isEmpty() || clean.length > 90) return true
        val last = clean.last()
        if (last in sentenceEndingNoiseChars) return true
        // Dialogue/narration prefix (allow paired 「...」 or （一） style titles)
        val first = clean.first()
        if (first == '“' || first == '"' || first == '—' || first == '…') return true
        // Prose continuation glued directly to chapter keyword (e.g., "第一章里说", "第一卷竹简")
        if (proseContinuationAfterMarkerRegex.containsMatchIn(clean)) return true

        val isStrongExplicit = strongExplicitChapterRegex.containsMatchIn(clean)
        // Strip trailing parenthesized summaries/notes (e.g., JJWXC "(姜嘯傻了。...)" or Qidian "【三更求票】")
        // before running sentence-punctuation checks on explicit chapter headings.
        val core = if (isStrongExplicit) {
            clean.replace(trailingBracketSummaryRegex, "").trimEnd()
        } else {
            clean
        }
        if (core.isEmpty()) return true

        // Multi-sentence prose (a Chinese full stop followed by more text)
        val periodIdx = core.indexOf('。')
        if (periodIdx in 0 until core.lastIndex) return true
        // Long sentence ending in Chinese full stop (allow short playful titles like "第8章 喜歡麽。")
        if (core.last() == '。' && core.length > 22) return true
        // Too many prose commas inside a single heading (explicit chapter titles may have 2 commas in rare cases)
        val commaLimit = if (isStrongExplicit) 3 else 2
        if (core.count { it == '，' } >= commaLimit) return true
        // Unbalanced quotation marks (typical of wrapped dialogue prose)
        if (core.count { it == '“' } != core.count { it == '”' }) return true
        if (core.count { it == '「' } != core.count { it == '」' }) return true
        return false
    }

    private fun isPrecededByBlankOrStart(content: String, matchStart: Int): Boolean {
        // Walk backwards to start of current line
        var lineStart = matchStart
        while (lineStart > 0 && content[lineStart - 1] != '\n') {
            lineStart--
        }
        if (lineStart == 0) return true
        // Inspect the previous line
        var prevEnd = lineStart - 1
        if (prevEnd > 0 && content[prevEnd - 1] == '\r') prevEnd--
        var prevStart = prevEnd
        while (prevStart > 0 && content[prevStart - 1] != '\n') {
            prevStart--
        }
        val prevLine = content.substring(prevStart, prevEnd).trim()
        return prevLine.isEmpty() || separatorLineRegex.matches(prevLine)
    }

    private fun isStandaloneLineMatch(content: String, start: Int, end: Int): Boolean {
        // Check characters between previous newline and match start are whitespace only
        var i = start - 1
        while (i >= 0 && content[i] != '\n' && content[i] != '\r') {
            val ch = content[i]
            if (ch != ' ' && ch != '\t' && ch != '　') {
                return false
            }
            i--
        }
        // Check characters between match end and next newline are whitespace only
        var j = end
        while (j < content.length && content[j] != '\n' && content[j] != '\r') {
            val ch = content[j]
            if (ch != ' ' && ch != '\t' && ch != '　') {
                return false
            }
            j++
        }
        return true
    }

    private fun isNoisyMatch(cleanTitle: String): Boolean {
        if (cleanTitle.isEmpty()) return true
        val first = cleanTitle.first()
        val last = cleanTitle.last()
        if (first in dialogueStartChars) return true
        if (last in sentenceEndingNoiseChars) return true
        // Dialogue or multi-sentence prose inside a heading
        if (cleanTitle.count { it == '。' || it == '，' } >= 2) return true
        return false
    }

    internal fun extractOrdinal(cleanTitle: String): Long? {
        sectionPairOrdinalRegex.find(cleanTitle)?.let { pairMatch ->
            val major = pairMatch.groupValues[1].toLongOrNull()
            val minor = pairMatch.groupValues[2].toLongOrNull()
            if (major != null && minor != null) {
                return major * 10_000L + minor
            }
        }
        val m = chapterOrdinalRegex.find(cleanTitle) ?: return null
        val token = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return null
        return parseFlexibleNumber(token)
    }

    internal fun parseFlexibleNumber(raw: String): Long? {
        if (raw.isEmpty()) return null
        val normalized = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    in '０'..'９' -> append(('0'.code + (ch.code - '０'.code)).toChar())
                    else -> append(ch)
                }
            }
        }
        normalized.toLongOrNull()?.let { return it }

        val digitMap = mapOf(
            '〇' to 0L, '零' to 0L,
            '一' to 1L, '壹' to 1L,
            '二' to 2L, '两' to 2L, '贰' to 2L,
            '三' to 3L, '叁' to 3L,
            '四' to 4L, '肆' to 4L,
            '五' to 5L, '伍' to 5L,
            '六' to 6L, '陆' to 6L,
            '七' to 7L, '柒' to 7L,
            '八' to 8L, '捌' to 8L,
            '九' to 9L, '玖' to 9L,
        )
        val unitMap = mapOf(
            '十' to 10L, '拾' to 10L,
            '百' to 100L, '佰' to 100L,
            '千' to 1000L, '仟' to 1000L,
            '万' to 10000L,
        )
        var total = 0L
        var section = 0L
        var current = 0L
        var hasValid = false
        for (ch in normalized) {
            val d = digitMap[ch]
            if (d != null) {
                current = d
                hasValid = true
                continue
            }
            val u = unitMap[ch]
            if (u != null) {
                hasValid = true
                if (u == 10000L) {
                    section = (section + current).let { if (it == 0L) 1L else it }
                    total += section * u
                    section = 0L
                    current = 0L
                } else {
                    section += (if (current == 0L) 1L else current) * u
                    current = 0L
                }
                continue
            }
            return null
        }
        return if (hasValid) total + section + current else null
    }

    private data class MatchHit(
        val start: Int,
        val end: Int,
        val text: String,
    )
}
