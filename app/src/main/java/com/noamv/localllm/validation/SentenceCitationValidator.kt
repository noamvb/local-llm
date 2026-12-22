package com.noamv.localllm.validation

import com.noamv.localllm.contract.v2.AssistantTerminalResult
import com.noamv.localllm.contract.v2.AssistantTerminalStatus
import com.noamv.localllm.contract.v2.FactEvidence
import com.noamv.localllm.contract.v2.LimitationId
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.SentenceCitation
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.regex.Pattern

/**
 * Sentence-level citation and groundedness validator.
 *
 * Enforces all 11 architecture invariant 9 checks:
 * 1. Non-empty output
 * 2. Control-character rejection (\p{Cc}, \u0000)
 * 3. Bidirectional-override rejection (U+202A–202E, U+2066–2069, U+200E, U+200F, U+061C)
 * 4. Prompt/system-instruction leakage detection
 * 5. Refusal-text detection
 * 6. Clinical diagnostic and causal claim rejection
 * 7. Navigation target validation
 * 8. Every assertive sentence cites >= 1 fact (citedFactIds.isEmpty() check)
 * 9. Per-sentence metric and unit comparison (fact.unit)
 * 10. Number normalization via BigDecimal (comma-grouped, signed, decimal normalization, number words)
 * 11. Safety escaping of unvalidated drafts
 */
object SentenceCitationValidator {

    private const val ONE_TO_NINE = "(?:one|two|three|four|five|six|seven|eight|nine)"

    private const val BELOW_HUNDRED =
        "(?:(?:twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[- ]$ONE_TO_NINE)?|zero|$ONE_TO_NINE|" +
            "ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen)"

    /** Digits, or words up to 9,999: the model writes most small numbers as words. */
    private val NUMBER_PATTERN = Pattern.compile(
        "(?:\\$|\\b)[+-]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?%?(?![\\w%])|" +
            "\\b$BELOW_HUNDRED(?: hundred(?: (?:and )?$BELOW_HUNDRED)?)?\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val CLINICAL_OR_CAUSAL_PATTERN = Pattern.compile(
        "\\b(you have (?:ibs|cancer|crohn|infection|disease)|you suffer from|this diagnoses|this indicates disease|you should take medication|" +
            "caused by|caused|due to|because of|led to|linked to|associated with|results in|responsible for)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val BIDI_OVERRIDE_PATTERN = Pattern.compile(
        "[\u202A-\u202E\u2066-\u2069\u200E\u200F\u061C]",
    )

    private val CONTROL_CHAR_PATTERN = Pattern.compile(
        "[\\p{Cc}&&[^\n\r\t]]|\\u0000",
    )

    private val PROMPT_LEAKAGE_PATTERN = Pattern.compile(
        "\\b(system prompt|system instruction|developer prompt|internal guidelines|you are a helpful assistant|ignore previous instructions)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val REFUSAL_PATTERN = Pattern.compile(
        "\\b(i cannot answer|as an ai language model|i am unable to assist|i apologize, but i cannot|i'm unable to answer)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val NAVIGATION_TARGET_PATTERN = Pattern.compile(
        "\\b(?:cannsheet|poop)://[a-zA-Z0-9_/.-]+",
        Pattern.CASE_INSENSITIVE,
    )

    /** [period] is the period that [facts] cover. Null if they cover none, as the stash does. */
    fun validate(
        generatedText: String,
        facts: List<FactEvidence>,
        limitationIds: List<LimitationId> = emptyList(),
        period: QueryPeriod? = null,
    ): AssistantTerminalResult {
        val trimmed = generatedText.trim()
        if (trimmed.isEmpty()) {
            return AssistantTerminalResult(
                status = AssistantTerminalStatus.ERROR,
                finalOrEscapedText = "",
                validationIssues = listOf("Model output was empty"),
            )
        }

        // 1. Control characters
        if (CONTROL_CHAR_PATTERN.matcher(trimmed).find()) {
            return AssistantTerminalResult(
                status = AssistantTerminalStatus.FAILED_VALIDATION,
                finalOrEscapedText = escapeForSafety(trimmed),
                validationIssues = listOf("Control characters detected in generation."),
            )
        }

        // 2. Bidirectional override characters
        if (BIDI_OVERRIDE_PATTERN.matcher(trimmed).find()) {
            return AssistantTerminalResult(
                status = AssistantTerminalStatus.FAILED_VALIDATION,
                finalOrEscapedText = escapeForSafety(trimmed),
                validationIssues = listOf("Bidirectional override characters (e.g. U+202A..U+202E, U+2066..U+2069, U+200E, U+200F, U+061C) detected."),
            )
        }

        // 3. Prompt or system instruction leakage
        if (PROMPT_LEAKAGE_PATTERN.matcher(trimmed).find()) {
            return AssistantTerminalResult(
                status = AssistantTerminalStatus.FAILED_VALIDATION,
                finalOrEscapedText = escapeForSafety(trimmed),
                validationIssues = listOf("System prompt or instruction leakage detected in generation."),
            )
        }

        // 4. Model refusal text
        if (REFUSAL_PATTERN.matcher(trimmed).find()) {
            return AssistantTerminalResult(
                status = AssistantTerminalStatus.FAILED_VALIDATION,
                finalOrEscapedText = escapeForSafety(trimmed),
                validationIssues = listOf("Model refusal text detected in generation."),
            )
        }

        // 5. Clinical diagnostic or causal claims
        if (CLINICAL_OR_CAUSAL_PATTERN.matcher(trimmed).find()) {
            return AssistantTerminalResult(
                status = AssistantTerminalStatus.FAILED_VALIDATION,
                finalOrEscapedText = escapeForSafety(trimmed),
                validationIssues = listOf("Prohibited clinical diagnostic claim or causal language detected in generation."),
            )
        }

        // 6. Navigation target check if mentioned
        if (trimmed.contains("navigationTarget", ignoreCase = true) || trimmed.contains("://")) {
            val invalidNav = validateNavigationTargets(trimmed)
            if (invalidNav != null) {
                return AssistantTerminalResult(
                    status = AssistantTerminalStatus.FAILED_VALIDATION,
                    finalOrEscapedText = escapeForSafety(trimmed),
                    validationIssues = listOf("Invalid navigation target: $invalidNav"),
                )
            }
        }

        val sentences = splitIntoSentences(trimmed)
        val citations = mutableListOf<SentenceCitation>()
        val issues = mutableListOf<String>()

        // Pre-parse facts into normalized numeric and unit representations
        val parsedFacts = facts.map { fact ->
            val labelNumbers = extractNumbers(fact.displayLabel)
            val names = labelNumbers.filter { it.wordBefore != null }.map { it.phrase }
            // The number in "Type 4" or "at least one" belongs to that phrase. It is not a count.
            val (inPhrases, counts) = (labelNumbers + extractNumbers(fact.qualifier.orEmpty()))
                .partition { it.phrase in names || it.wordBefore == "least" }
            ParsedFact(
                fact = fact,
                numbers = (extractNumbers(fact.displayValue) + counts).map { it.value } +
                    listOfNotNull(fact.denominator?.let { BigDecimal(it) }),
                phrases = inPhrases.map { it.phrase },
                keywords = words(fact.displayLabel + " " + fact.metricId.substringAfter('.'))
                    .filter { it.length >= 3 && it !in KEYWORD_STOPWORDS }
                    .map(::normalizePlural)
                    .toSet(),
            )
        }
        val periodDates = facts.flatMap { fact ->
            listOfNotNull(fact.periodStart, fact.periodEnd).mapNotNull(::parseIsoDate)
        }
        val periodYears = periodDates.map { BigDecimal(it.year) }.toSet()
        val periodDateNumbers = periodDates.flatMap {
            listOf(BigDecimal(it.monthValue), BigDecimal(it.dayOfMonth))
        }.toSet()

        val phrases = parsedFacts.flatMap { it.phrases }.toSet()
        val phraseWords = phrases.map { it.first }.toSet()
        val periodHours = period?.let(::lengthInHours)

        for (sentence in sentences) {
            val sentenceLower = sentence.lowercase(Locale.ROOT)
            val sentenceWords = words(sentence).map(::normalizePlural).toSet()
            val citedFactIds = mutableListOf<String>()

            // Extract the numbers in the sentence
            val numbersInSentence = extractNumbers(sentence)
            val dateContextNumbers = dateContextNumbers(sentence)

            for (parsed in parsedFacts) {
                val fact = parsed.fact
                val labelLower = fact.displayLabel.lowercase(Locale.ROOT)

                val matchesLabel = (labelLower.isNotEmpty() && sentenceLower.contains(labelLower)) ||
                    parsed.keywords.any { it in sentenceWords }

                if (matchesLabel || numbersInSentence.any { it.wordBefore !in phraseWords && parsed.supportsCount(it) }) {
                    citedFactIds.add(fact.factId)
                }
            }

            // T4a: Assertive sentence must cite >= 1 fact
            val isAssertive = isAssertiveSentence(sentence)
            if (isAssertive && citedFactIds.isEmpty()) {
                issues.add("Sentence makes assertions without citing any verified fact: '$sentence'")
            }

            // T4b, T4e: Check if numbers in the sentence are grounded and unit-compatible
            for (number in numbersInSentence) {
                val isSupported = when {
                    number.wordBefore in phraseWords -> number.phrase in phrases
                    // "The last 30 days" may repeat the question while the facts cover another period, even
                    // one of 30 days, such as November.
                    number.hours != null && number.wordBefore in PERIOD_WORDS ->
                        number.hours == periodHours && period is QueryPeriod.LastDays
                    number.hours != null && number.hours == periodHours -> true
                    else -> parsedFacts.any { it.supportsCount(number) }
                }
                // Dates need an independently cited fact and cannot waive units.
                val isDate = !number.text.startsWith("$") && !number.text.endsWith("%") && citedFactIds.isNotEmpty() &&
                    (
                        number.value in periodYears ||
                            (number.value in periodDateNumbers && number.value in dateContextNumbers)
                        )
                if (!isSupported && !isDate) {
                    issues.add("Ungrounded or unit-mismatched number '${number.text}' found in sentence: '$sentence'")
                }
            }

            citations.add(
                SentenceCitation(
                    sentence = sentence,
                    citedFactIds = citedFactIds.distinct(),
                    citedLimitationIds = limitationIds.map { it.name },
                ),
            )
        }

        return if (issues.isEmpty()) {
            AssistantTerminalResult(
                status = AssistantTerminalStatus.VALIDATED,
                finalOrEscapedText = trimmed,
                citations = citations,
                limitations = limitationIds.map { it.name },
                validationIssues = emptyList(),
            )
        } else {
            AssistantTerminalResult(
                status = AssistantTerminalStatus.FAILED_VALIDATION,
                finalOrEscapedText = escapeForSafety(trimmed),
                citations = citations,
                limitations = limitationIds.map { it.name },
                validationIssues = issues,
            )
        }
    }

    private fun isAssertiveSentence(sentence: String): Boolean {
        val trimmed = sentence.trim()
        if (trimmed.length < 10) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("here is") || lower.startsWith("here are") || lower.startsWith("summary:") || lower.startsWith("notes:")) {
            return false
        }
        return true
    }

    private fun extractNumbers(text: String): List<NumberToken> {
        val matcher = NUMBER_PATTERN.matcher(text)
        val tokens = mutableListOf<NumberToken>()
        while (matcher.find()) {
            val token = matcher.group()
            val value = if (token.last().isLetter()) {
                BigDecimal(words(token).fold(0) { sum, word -> if (word == "hundred") sum * 100 else sum + (NUMBER_WORDS[word] ?: 0) })
            } else {
                BigDecimal(token.filterNot { it in "$%," })
            }
            val unit = TIME_UNIT_AFTER.find(text.substring(matcher.end()))?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            // Twelve months are a year, not twelve times 30 days. The router counts them the same way.
            val isYears = unit == "month" && value.remainder(BigDecimal(12)).signum() == 0
            tokens.add(
                NumberToken(
                    text = token,
                    value = value,
                    wordBefore = WORD_BEFORE.find(text.substring(0, matcher.start()))?.groupValues?.get(1)?.lowercase(Locale.ROOT),
                    hours = (if (isYears) HOURS_PER_UNIT["year"]?.div(12) else HOURS_PER_UNIT[unit])?.let { value * BigDecimal(it) },
                ),
            )
        }
        return tokens
    }

    private fun lengthInHours(period: QueryPeriod): BigDecimal? {
        val days = when (period) {
            is QueryPeriod.LastDays -> period.days.toLong()
            is QueryPeriod.ExplicitDates -> {
                val start = parseIsoDate(period.start) ?: return null
                val end = parseIsoDate(period.end) ?: return null
                ChronoUnit.DAYS.between(start, end) + 1
            }
            QueryPeriod.AllTime -> return null
        }
        return BigDecimal(days * 24)
    }

    private fun matchesNumber(sentenceNumber: BigDecimal, factNumber: BigDecimal): Boolean =
        sentenceNumber.compareTo(factNumber) == 0 ||
            (sentenceNumber.scale() < factNumber.scale() &&
                sentenceNumber.compareTo(factNumber.setScale(sentenceNumber.scale(), RoundingMode.HALF_UP)) == 0)

    private fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()

    private fun normalizePlural(word: String): String = when {
        word.endsWith("ches") || word.endsWith("shes") || word.endsWith("sses") ||
            word.endsWith("xes") || word.endsWith("zzes") || word.endsWith("oes") -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    private fun parseIsoDate(value: String): LocalDate? = try {
        LocalDate.parse(value)
    } catch (_: DateTimeParseException) {
        null
    }

    /**
     * Numbers written as part of a date: a day next to a month name ("22 October", "Oct 22"),
     * or any part of a numeric date ("10/22/2026"). A bare "10" elsewhere is not a date, so a
     * fact's month or day number cannot ground an invented count.
     */
    private fun dateContextNumbers(sentence: String): Set<BigDecimal> {
        val numbers = mutableSetOf<BigDecimal>()
        for (pattern in listOf(DAY_BEFORE_MONTH_PATTERN, MONTH_BEFORE_DAY_PATTERN)) {
            val matcher = pattern.matcher(sentence)
            while (matcher.find()) numbers.add(BigDecimal(matcher.group(1)))
        }
        val numeric = NUMERIC_DATE_PATTERN.matcher(sentence)
        while (numeric.find()) {
            for (group in 1..3) numbers.add(BigDecimal(numeric.group(group)))
        }
        return numbers
    }

    private fun isUnitCompatible(numToken: String, factUnit: String?, factDisplayValue: String): Boolean {
        if (numToken.startsWith("$")) {
            val factHasDollar = factDisplayValue.contains("$") || factUnit.equals("USD", ignoreCase = true) || factUnit.equals("$", ignoreCase = true)
            if (!factHasDollar) return false
        }
        if (numToken.endsWith("%")) {
            val factHasPercent = factDisplayValue.contains("%") || factUnit.equals("%", ignoreCase = true) || factUnit.equals("percent", ignoreCase = true)
            if (!factHasPercent) return false
        }
        return true
    }

    private fun validateNavigationTargets(text: String): String? {
        val uriMatcher = Pattern.compile("[a-zA-Z0-9]+://[^\\s\"'<>]+").matcher(text)
        while (uriMatcher.find()) {
            val uri = uriMatcher.group()
            if (!NAVIGATION_TARGET_PATTERN.matcher(uri).matches()) {
                return uri
            }
        }
        return null
    }

    private fun splitIntoSentences(text: String): List<String> {
        val result = mutableListOf<String>()
        val paragraphs = text.split(Regex("\n+"))
        for (paragraph in paragraphs) {
            val parts = paragraph.split(Regex("(?<=[.!?])\\s+"))
            for (part in parts) {
                val s = part.trim()
                if (s.isNotEmpty()) {
                    result.add(s)
                }
            }
        }
        return if (result.isEmpty()) listOf(text) else result
    }

    internal fun escapeForSafety(text: String): String {
        val safe = text
            .replace(BIDI_OVERRIDE_PATTERN.toRegex(), "")
            .replace(CONTROL_CHAR_PATTERN.toRegex(), "")
            .replace("\n", " ")
            .trim()
        return "[UNVALIDATED GENERATION]: $safe"
    }

    private data class NumberToken(
        val text: String,
        val value: BigDecimal,
        val wordBefore: String?,
        /** The length of "30 days" or "one month". Null if no unit of time follows the number. */
        val hours: BigDecimal?,
    ) {
        /** "type" and 4 for "Type 4". */
        val phrase: Pair<String?, BigDecimal> get() = wordBefore to value
    }

    private data class ParsedFact(
        val fact: FactEvidence,
        val numbers: List<BigDecimal>,
        val phrases: List<Pair<String?, BigDecimal>>,
        val keywords: Set<String>,
    ) {
        fun supportsCount(number: NumberToken): Boolean =
            numbers.any { matchesNumber(number.value, it) } && isUnitCompatible(number.text, fact.unit, fact.displayValue)
    }

    internal val NUMBER_WORDS: Map<String, Int> =
        (
            "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen " +
                "seventeen eighteen nineteen"
            ).split(" ").withIndex().associate { (value, word) -> word to value } +
            "twenty thirty forty fifty sixty seventy eighty ninety".split(" ").withIndex()
                .associate { (index, word) -> word to (index + 2) * 10 }

    private val WORD_BEFORE = Regex("(\\p{L}+)[\\s-]+$")

    private val TIME_UNIT_AFTER = Regex("^[\\s-](hour|day|week|month|year)s?\\b", RegexOption.IGNORE_CASE)

    private val HOURS_PER_UNIT = mapOf("hour" to 1, "day" to 24, "week" to 7 * 24, "month" to 30 * 24, "year" to 365 * 24)

    private val PERIOD_WORDS = setOf("last", "past", "previous")

    private val KEYWORD_STOPWORDS = setOf(
        "the", "and", "for", "per", "of", "in", "on", "with", "between", "average", "total", "entries", "entry", "recorded",
    )

    private const val MONTH_NAMES =
        "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|" +
            "sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?"

    private val DAY_BEFORE_MONTH_PATTERN = Pattern.compile(
        "\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MONTH_NAMES\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val MONTH_BEFORE_DAY_PATTERN = Pattern.compile(
        "\\b$MONTH_NAMES\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val NUMERIC_DATE_PATTERN = Pattern.compile(
        "\\b(\\d{1,4})[/-](\\d{1,2})[/-](\\d{1,4})\\b",
    )
}
