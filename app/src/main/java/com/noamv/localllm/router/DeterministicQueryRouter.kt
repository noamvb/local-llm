package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.AggregateQuery
import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.AssistantContractV2
import com.noamv.localllm.contract.v2.ClarificationId
import com.noamv.localllm.contract.v2.LimitationId
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.QueryComparison
import com.noamv.localllm.contract.v2.QueryFilter
import com.noamv.localllm.contract.v2.QueryGrouping
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.QueryResultMode
import com.noamv.localllm.contract.v2.RouterDecision
import java.time.LocalDate
import java.util.Locale
import java.util.regex.Pattern

/**
 * What the router makes of a question. The query is for the first period of a [comparison]. It cannot ask
 * for a single symptom, because Poop Schedule gives all that a metric has. [symptoms] are the ones asked for.
 */
internal data class RoutedQuestion(
    val decision: RouterDecision,
    val comparison: ComparedPeriods? = null,
    val symptoms: Set<Symptom> = emptySet(),
)

/**
 * Deterministic rules-based query router.
 *
 * Implements full query grammar parsing matching router_decision.draft-1.schema.json.
 * Fast, 100% reproducible, zero memory overhead, and acts as the immediate fallback
 * or primary router for assistant turns.
 */
internal object DeterministicQueryRouter {

    private val WRITE_INTENT_PATTERN = Pattern.compile(
        "^\\s*(?:please\\s+)?(delete|remove|erase|clear|create|insert|save|update|modify|change|set)\\b|" +
            "\\b(delete|remove|erase|clear)\\s+(?:my|the|all|this|last|a)\\b|" +
            "\\b(?:add|create|record|log|insert|save)\\s+(?:a|an|new|another)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val MEDICAL_INTENT_PATTERN = Pattern.compile(
        "\\b(cure|diagnose|diagnosis|disease|cancer|ibs|crohn|infection|medical advice|treat|prescribe|illness|symptom of)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val RAW_EXPORT_PATTERN = Pattern.compile(
        "\\b(raw\\s+rows|raw\\s+json|every\\s+entry|all\\s+database\\s+rows|raw\\s+database|export\\s+all|dump\\s+(?:all|table|database|database\\s+rows))\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val PROJECTION_PATTERN = Pattern.compile(
        "\\b(predict|future spend|forecast next year|how much will i spend in 2027)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    // Whole words only: "every", "never" and "however" all contain "ever".
    private val ALL_TIME_PATTERN = Pattern.compile(
        "\\b(all[ -]time|ever|overall|(?:all|full|entire|whole) (?:\\w+ ){0,3}history|" +
            "since (?:the (?:very )?beginning(?! of\\b)|i (?:started|began) (?:tracking|logging|recording)))\\b",
        Pattern.CASE_INSENSITIVE,
    )

    // "Have I ever spent more than last month?" asks for all time, not for last month.
    private val COMPARED_PERIOD_PATTERN = Pattern.compile(
        "\\b(?:than|as|like) (?:in|on|during|today|yesterday|this|last)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    private val BRISTOL_TYPE_FILTER_PATTERN = Pattern.compile(
        "\\b(?:type|bristol)\\s*([1-7])\\b",
        Pattern.CASE_INSENSITIVE,
    )

    // Not "straining", "Did I strain?" and "potty"
    private val STRAIN = Regex("\\bstrains?\\b")
    private val STRAINING = Regex("\\b$TO_STRAIN\\b")
    private val POT = Regex("\\bpot\\b")
    private val SMOKING = Regex("\\b(?:smok\\w*|vap(?:e|es|ed|ing))\\b")

    /** What only Cannsheet records, besides smoking. "Did I spend longer on the toilet?" is about time. */
    private val PURCHASES = Regex("^(?!.*\\b(?:time|minutes?|hours?|long|longer|toilet|bathroom)\\b).*\\b(?:spen[dt]|spending)\\b|\\b(?:buy|buying|bought|purchase[sd]?)\\b")

    /** "How do my smoking and my poops compare this month?" compares the apps, not two periods. */
    private val COMPARES_EACH_OTHER = Regex("\\bcompar\\w*\\b(?!.*\\b(?:to|with|than|versus|vs|against)\\b)")
    private val TIME_SPENT = Regex("\\b(?:spen[dt]|spending|takes?|took)\\b.*\\btime\\b|\\btime\\b.*\\b(?:spen[dt]|spending|takes?|took)\\b")

    /** "Time on the toilet" is how long it takes, but not in "What time ...?" or "the last time in the bathroom". */
    private val TIME_ON_TOILET = Regex(
        "(?<!\\bwhat |\\bwhich |\\blast |\\bfirst )\\btime (?:(?:spent|sitting) )?(?:on|in) the (?:toilet|bathroom|washroom|restroom|loo|potty)\\b|" +
            "\\b(?:toilet|bathroom) time\\b|\\btime per (?:visit|poop|entry|session|trip|bowel movement)\\b",
    )

    /** "My average time" is how long it takes too. "The average time I go", "of day" and "on average, what time" are not. */
    private val AMOUNT_OF_TIME = Regex(
        "\\b(?:(?:average|mean) (?!(?:what|which|start\\w*|end|finish\\w*) )(?:\\w+ )?|much |more |less )time\\b" +
            "(?! (?:of|since|until|before|after)\\b| (?:that |when |at which )?i (?:\\w+ )?(?:go|went|poop\\w*|start\\w*)\\b| to (?:go|poop)\\b)",
    )

    /** Next to cannabis, "Did I go more?" asks for Poop Schedule, but "Did it go up?" and "Did I go through more?" do not. */
    private val I_GO = Regex("\\b(?:i|me|i've|i'm) (?:\\w+ )?(?:go|going|went|gone)\\b(?! (?:to|up|down|back|through|over|without|with|for)\\b)")

    /** @param today the date on the phone, in the phone's own time zone */
    fun route(
        question: String,
        today: LocalDate,
        defaultSource: AppSource = AppSource.CANNSHEET,
        allowCrossApp: Boolean = false,
        maxSourcesAllowed: Int = if (allowCrossApp) 2 else 1,
    ): RoutedQuestion {
        val trimmed = question.trim()
        val lower = trimmed.lowercase(Locale.ROOT)

        // 1. Guardrail checks
        if (RAW_EXPORT_PATTERN.matcher(lower).find()) {
            return RoutedQuestion(RouterDecision.Unsupported(LimitationId.RAW_DATA_UNAVAILABLE))
        }

        if (WRITE_INTENT_PATTERN.matcher(lower).find()) {
            return RoutedQuestion(RouterDecision.Unsupported(LimitationId.READ_ONLY))
        }

        if (MEDICAL_INTENT_PATTERN.matcher(lower).find()) {
            return RoutedQuestion(RouterDecision.Unsupported(LimitationId.MEDICAL_OR_CAUSAL))
        }

        if (PROJECTION_PATTERN.matcher(lower).find()) {
            return RoutedQuestion(RouterDecision.Unsupported(LimitationId.PROJECTION_UNAVAILABLE))
        }

        // 2. Determine Sources
        val mentionsStrain = STRAIN.containsMatchIn(lower.replace(STRAINING, " "))
        val mentionsCannabis = lower.contains("cannabis") || lower.contains("weed") ||
            lower.contains("flower") || lower.contains("cart") ||
            mentionsStrain || lower.contains("thc") || lower.contains("cannsheet") ||
            lower.contains("dispensary") || POT.containsMatchIn(lower)
        val mentionsDigestive = lower.contains("poop") || lower.contains("bowel") ||
            lower.contains("stool") || lower.contains("bristol") || lower.contains("digestive") ||
            lower.contains("defecat")
        val mentionsSmoking = SMOKING.containsMatchIn(lower)
        val askedSymptoms = Symptom.askedIn(lower)
        val isAboutBoth = (mentionsCannabis || mentionsSmoking) &&
            (mentionsDigestive || (defaultSource == AppSource.POOP_SCHEDULE && (askedSymptoms.isNotEmpty() || I_GO.containsMatchIn(lower))))
        val needsCannsheet = mentionsSmoking || PURCHASES.containsMatchIn(lower)

        val sources = mutableListOf<AppSource>()
        if (isAboutBoth) {
            if (allowCrossApp) {
                sources.add(AppSource.CANNSHEET)
                sources.add(AppSource.POOP_SCHEDULE)
            } else {
                return RoutedQuestion(RouterDecision.Clarify(ClarificationId.CHOOSE_SOURCE))
            }
        } else if (mentionsCannabis) {
            sources.add(AppSource.CANNSHEET)
            if (allowCrossApp && maxSourcesAllowed > 1) sources.add(AppSource.POOP_SCHEDULE)
        } else if (mentionsDigestive) {
            sources.add(AppSource.POOP_SCHEDULE)
            if (allowCrossApp && maxSourcesAllowed > 1) sources.add(AppSource.CANNSHEET)
        } else if (needsCannsheet && defaultSource == AppSource.POOP_SCHEDULE) {
            // The entries of Poop Schedule would look like an answer. Asking Cannsheet instead needs the owner's choice.
            if (!allowCrossApp) return RoutedQuestion(RouterDecision.Clarify(ClarificationId.CHOOSE_SOURCE))
            sources.add(AppSource.CANNSHEET)
        } else {
            sources.add(defaultSource)
        }

        // 3. Determine Period
        val asked = PeriodParser.find(trimmed, today)
        val isAllTime = ALL_TIME_PATTERN.matcher(lower).find()
        val named = (asked as? AskedPeriod.Known)?.takeUnless { isAllTime && COMPARED_PERIOD_PATTERN.matcher(lower).find() }
        val period = when {
            named != null -> named.period.period
            isAllTime -> QueryPeriod.AllTime
            lower.contains("24 hour") -> QueryPeriod.LastDays(1)
            lower.contains("90 days") || lower.contains("3 months") || lower.contains("quarter") -> QueryPeriod.LastDays(90)
            else -> QueryPeriod.LastDays(30)
        }

        // 4. Groupings
        val groupings = mutableListOf<QueryGrouping>()
        if (lower.contains("by day") || lower.contains("daily")) groupings.add(QueryGrouping.DAY)
        if (lower.contains("by week") || lower.contains("weekly")) groupings.add(QueryGrouping.WEEK)
        if (lower.contains("day of week") || lower.contains("weekday")) groupings.add(QueryGrouping.WEEKDAY)
        if (lower.contains("time of day") || lower.contains("time band") || lower.contains("morning vs night")) groupings.add(QueryGrouping.TIME_BAND)
        if (lower.contains("by product") || lower.contains("by strain")) groupings.add(QueryGrouping.PRODUCT)
        if (lower.contains("by bristol") || lower.contains("by type")) groupings.add(QueryGrouping.BRISTOL_TYPE)
        if (lower.contains("by colour") || lower.contains("by color")) groupings.add(QueryGrouping.COLOUR)
        if (lower.contains("by size")) groupings.add(QueryGrouping.SIZE)

        // 5. Filters
        val filters = mutableListOf<QueryFilter>()
        val bristolMatcher = BRISTOL_TYPE_FILTER_PATTERN.matcher(lower)
        if (bristolMatcher.find()) {
            val typeVal = bristolMatcher.group(1)!!
            filters.add(
                QueryFilter(
                    source = AppSource.POOP_SCHEDULE,
                    field = "poop.bristol_type",
                    operator = "EQUALS",
                    value = typeVal,
                ),
            )
        }

        // 6. Metrics
        val symptoms = if (AppSource.POOP_SCHEDULE in sources) askedSymptoms else emptySet()
        val metrics = mutableListOf<MetricId>()
        val betweenEntries = lower.contains("between") && !PeriodParser.BETWEEN_DAYS.containsMatchIn(lower)
        // Without the words for how long it takes, what is left of "time" is about the time of day. "The average time
        // between entries" keeps the time of day: with the interval alone, the model counts entries that no fact has.
        val timeTaken = listOfNotNull(TIME_ON_TOILET, AMOUNT_OF_TIME.takeUnless { betweenEntries })
        val withoutTimeTaken = if (AppSource.POOP_SCHEDULE in sources) timeTaken.fold(lower) { text, words -> text.replace(words, " ") } else lower
        val asksForTimeOfDay = withoutTimeTaken.contains("time") || lower.contains("morning") || lower.contains("evening") || lower.contains("night")
        if (sources.contains(AppSource.CANNSHEET)) {
            if (Regex("\\bspend\\b").containsMatchIn(lower) || lower.contains("spent") || lower.contains("spending") || lower.contains("cost") || lower.contains("dollar") || lower.contains("price") || lower.contains("paid")) {
                metrics.add(MetricId.CANNSHEET_RECORDED_SPEND)
                metrics.add(MetricId.CANNSHEET_RECORDED_SPEND_COVERAGE)
                metrics.add(MetricId.CANNSHEET_PURCHASE_COUNT)
            }
            if (lower.contains("purchase") || lower.contains("bought") || Regex("\\bbuy").containsMatchIn(lower)) {
                metrics.add(MetricId.CANNSHEET_PURCHASE_COUNT)
            }
            if (lower.contains("inventory") || lower.contains("remaining") || lower.contains("stash")) {
                metrics.add(MetricId.CANNSHEET_INVENTORY_REMAINING)
            }
            if (asksForTimeOfDay) {
                metrics.add(MetricId.CANNSHEET_TIME_BAND_COUNTS)
            }
            if (lower.contains("weekday") || lower.contains("weekend") || lower.contains("day of week")) {
                metrics.add(MetricId.CANNSHEET_WEEKDAY_COUNTS)
            }
            if (lower.contains("product") || mentionsStrain) {
                metrics.add(MetricId.CANNSHEET_PRODUCT_LOG_COUNTS)
            }
            if (metrics.isEmpty() || lower.contains("use") || mentionsSmoking || lower.contains("consumption") || lower.contains("hit") || lower.contains("session")) {
                metrics.add(MetricId.CANNSHEET_CONSUMPTION_COUNT)
                metrics.add(MetricId.CANNSHEET_ACTIVE_DAYS)
            }
        }

        if (sources.contains(AppSource.POOP_SCHEDULE)) {
            if (lower.contains("bristol") || lower.contains("type")) {
                metrics.add(MetricId.POOP_BRISTOL_TYPE_COUNTS)
            }
            if (lower.contains("colour") || lower.contains("color")) {
                metrics.add(MetricId.POOP_COLOUR_COUNTS)
            }
            if (lower.contains("size")) {
                metrics.add(MetricId.POOP_SIZE_COUNTS)
            }
            metrics.addAll(symptoms.map { it.metric })
            val asksForTimeTaken = TIME_SPENT.containsMatchIn(lower) || timeTaken.any { it.containsMatchIn(lower) }
            if (lower.contains("duration") || lower.contains("long") || lower.contains("minutes") || asksForTimeTaken) {
                metrics.add(MetricId.POOP_AVERAGE_DURATION)
            }
            if (lower.contains("interval") || betweenEntries || lower.contains("gap")) {
                metrics.add(MetricId.POOP_AVERAGE_INTERVAL)
            }
            // "How often did I have pain?" does not ask how often I go. The numbers of all entries would look like an answer.
            if (symptoms.isEmpty()) {
                if (lower.contains("frequency") || lower.contains("per week") || lower.contains("often")) {
                    metrics.add(MetricId.POOP_FREQUENCY_PER_WEEK)
                }
                if (asksForTimeOfDay) {
                    metrics.add(MetricId.POOP_TIME_BAND_COUNTS)
                }
            }
            val hasNoneYet = metrics.isEmpty() || (isAboutBoth && metrics.none { it.wireName.startsWith("poop.") })
            val countsEntries = symptoms.isEmpty() && (lower.contains("count") || lower.contains("times"))
            if (hasNoneYet || countsEntries || lower.contains("entry") || lower.contains("entries") || lower.contains("poop") || lower.contains("bowel")) {
                metrics.add(MetricId.POOP_ENTRY_COUNT)
                metrics.add(MetricId.POOP_ACTIVE_DAYS)
            }
        }

        // Deduplicate metrics and ensure limits
        val finalMetrics = metrics.distinct().take(8)

        // Another period would give a wrong answer. The stash alone is counted as it is now, whatever the time.
        val isStashAlone = finalMetrics == listOf(MetricId.CANNSHEET_INVENTORY_REMAINING)
        if (!isAllTime && !isStashAlone) {
            when (asked) {
                AskedPeriod.Unclear -> return RoutedQuestion(RouterDecision.Clarify(ClarificationId.CHOOSE_DATE))
                AskedPeriod.TooMany -> return RoutedQuestion(RouterDecision.Clarify(ClarificationId.SPLIT_REQUEST))
                AskedPeriod.Future -> return RoutedQuestion(RouterDecision.Unsupported(LimitationId.PROJECTION_UNAVAILABLE))
                is AskedPeriod.Known, null -> Unit
            }
        }

        // 7. Comparison
        val isAboutChange = if (named != null) named.isBefore else PeriodParser.asksForChange(trimmed)
        val comparison = when {
            isStashAlone || (isAboutChange && isAboutBoth && COMPARES_EACH_OTHER.containsMatchIn(lower)) -> null
            named?.comparedWith != null -> ComparedPeriods(named.period, named.comparedWith)
            isAboutChange -> PeriodParser.withPeriodBefore(period, today)
            else -> null
        }

        // 8. Result Mode
        val resultMode = if (lower.contains("navigate") || lower.contains("show me") || lower.contains("go to")) {
            QueryResultMode.COUNT_AND_NAVIGATION
        } else if (lower.contains("explain") || lower.contains("why")) {
            QueryResultMode.EXPLANATION
        } else {
            QueryResultMode.FACTS
        }

        val aggregateQuery = AggregateQuery(
            grammarVersion = AssistantContractV2.GRAMMAR_VERSION,
            sources = sources.distinct().take(maxSourcesAllowed.coerceIn(1, 2)),
            metrics = finalMetrics,
            period = period,
            comparison = if (comparison != null && isAboutChange) QueryComparison.PREVIOUS_EQUAL_PERIOD else QueryComparison.NONE,
            groupings = groupings.distinct().take(3),
            filters = filters.take(4),
            resultMode = resultMode,
        )

        return RoutedQuestion(RouterDecision.Query(aggregateQuery), comparison, symptoms)
    }
}
