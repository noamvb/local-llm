package com.noamv.localllm.orchestrator

import com.noamv.localllm.contract.v2.AggregateQuery
import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.FactEvidence
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.QueryComparison
import com.noamv.localllm.contract.v2.SentenceCitation
import com.noamv.localllm.router.ComparedPeriods
import com.noamv.localllm.router.NamedPeriod
import java.math.BigDecimal
import java.util.Locale

/**
 * Answers a question that compares two periods, such as "Did I smoke more than last week?".
 *
 * A rule writes this answer, not the model. Given the counts of both periods, the model only lists them,
 * and told to compare them, it also made up a difference. The rule says which of two values is larger. It
 * calculates nothing, because the apps own all statistics.
 */
internal class PeriodComparison(question: String, query: AggregateQuery, private val periods: ComparedPeriods) {

    class Answer(val text: String, val citations: List<SentenceCitation>, val facts: List<FactEvidence>)

    private class Sentence(val text: String, val facts: List<FactEvidence>)

    /** One thing that an app counts, such as the entries at night. Null where it reported nothing. */
    private class Line(val metric: MetricId, val noun: String, val first: FactEvidence? = null, val second: FactEvidence? = null) {
        val isInBoth get() = first != null && second != null
        val isZero get() = amount(first).signum() == 0 && amount(second).signum() == 0
    }

    private val question = question.lowercase(Locale.ROOT).replace(PERIOD_WORDS, " ")
    private val bristolType = query.filters.firstOrNull { it.field == "poop.bristol_type" }?.value

    /** "Pain" in "Did I have more pain than last week?" It is rated, and not one of the symptoms that are only noted. */
    private val ratings = if (AppSource.POOP_SCHEDULE in query.sources) RATING.findAll(this.question).map { it.value }.toSet() else emptySet()
    private val askedMetrics = if (ratings.isEmpty()) {
        query.metrics
    } else {
        listOf(MetricId.POOP_RATING_AVERAGES) +
            query.metrics.filter { it != MetricId.POOP_SYMPTOM_COUNTS || NOTED_SYMPTOM.containsMatchIn(this.question) }
    }

    /** The model picks what matters from the facts it gets. A rule states them all, so it asks for fewer. */
    private val metrics = askedMetrics.filterNot {
        when (it) {
            // The spend itself says how many purchases have a cost.
            MetricId.CANNSHEET_RECORDED_SPEND_COVERAGE -> true
            // With this filter, every entry is of that type.
            MetricId.POOP_BRISTOL_TYPE_COUNTS -> bristolType != null
            // "How many times?" does not ask for the time of day.
            MetricId.CANNSHEET_TIME_BAND_COUNTS, MetricId.POOP_TIME_BAND_COUNTS -> !TIME_OF_DAY.containsMatchIn(this.question)
            // "Is the time between entries getting longer?" does not ask how long one takes.
            MetricId.POOP_AVERAGE_DURATION -> MetricId.POOP_AVERAGE_INTERVAL in query.metrics && !DURATION.containsMatchIn(this.question)
            else -> false
        }
    }.plus(askedMetrics.mapNotNull(::totalFor)).distinct()

    /** What to ask the apps about the first and about the second period. */
    val queries: List<AggregateQuery> = listOf(
        query.copy(period = periods.first.period, comparison = QueryComparison.NONE, metrics = metrics),
        // The stash is only counted as it is now.
        query.copy(period = periods.second.period, comparison = QueryComparison.NONE, metrics = metrics - MetricId.CANNSHEET_INVENTORY_REMAINING),
    )

    /** Null if the apps reported nothing about either period. */
    fun answer(first: List<FactEvidence>, second: List<FactEvidence>): Answer? {
        val sources = (first + second).map { it.sourceApp }.distinct()
        val sentences = sources.flatMap { source ->
            val entries = when {
                source == AppSource.CANNSHEET -> "consumption entries"
                bristolType != null -> "Bristol Type $bristolType entries"
                sources.size > 1 -> "Poop Schedule entries"
                else -> "entries"
            }
            compare(source, entries, first.filter { it.sourceApp == source }, second.filter { it.sourceApp == source })
        }
        if (sentences.isEmpty()) return null
        return Answer(
            text = sentences.joinToString(" ") { it.text },
            citations = sentences.filter { it.facts.isNotEmpty() }.map { SentenceCitation(it.text, it.facts.map(FactEvidence::factId)) },
            facts = sentences.flatMap { it.facts }.distinctBy { it.factId },
        )
    }

    private fun compare(source: AppSource, entries: String, first: List<FactEvidence>, second: List<FactEvidence>): List<Sentence> {
        val lines = inOrder(first, second).map { fact ->
            Line(MetricId.fromWireName(fact.metricId), noun(fact, entries), first.find { it.factId == fact.factId }, second.find { it.factId == fact.factId })
        }
        // What the question asks for comes first, whatever the order of the app.
        val (parts, main) = lines.filter { it.metric != MetricId.POOP_RATING_AVERAGES || ratings.any(it.noun::contains) }
            .sortedBy { metrics.indexOf(it.metric) }
            .partition { it.metric in PARTS }
        // The parts that the question names come first, also if there are none in either period.
        val asked = metrics.filter { it.wireName.startsWith(prefix(source)) }.flatMap { metric ->
            PARTS[metric]?.findAll(question).orEmpty().map { noun(metric, it.groupValues[1], entries) }.distinct().map { noun ->
                parts.find { it.metric == metric && it.noun == noun } ?: Line(metric, noun)
            }
        } + parts.filter { it.metric == MetricId.CANNSHEET_PRODUCT_LOG_COUNTS }
        val others = parts.filter { part -> asked.none { it.metric == part.metric } }

        if (first.isEmpty() || second.isEmpty()) {
            val (known, missing) = if (first.isEmpty()) periods.second to periods.first else periods.first to periods.second
            // The app has no records, or could not read them.
            return listOf(Sentence("There are no numbers from ${missing.name} to compare with.", emptyList())) +
                (asked + main + others).mapIndexed { index, line -> alone(if (index > 0) line.overall() else line, known.takeIf { index == 0 }) }
        }
        val compared = (asked + main.filter { it.isInBoth && !it.isSingleDay })
            // Without entries, there were no active days either.
            .filterIndexed { index, line -> index == 0 || !line.isZero }
            .mapIndexed { index, line -> compared(if (index > 0) line.overall() else line, withPeriods = index == 0) }
        val onlyOne = main.filter { !it.isInBoth && it.metric != MetricId.POOP_FREQUENCY_PER_WEEK }
            .map { alone(it, if (it.first != null) periods.first else periods.second) }
        return compared + onlyOne + others.mapIndexed { index, line -> listed(line, withPeriods = compared.isEmpty() && index == 0) }
    }

    /** "You recorded fewer entries so far this week than last week: 4, compared with 23." */
    private fun compared(line: Line, withPeriods: Boolean): Sentence {
        val relation = amount(line.first).compareTo(amount(line.second))
        fun word(less: String, more: String, same: String) = if (relation < 0) less else if (relation > 0) more else same
        // "2 of 2" active days are fewer than "4 of 7", but that says little.
        if (line.metric in ACTIVE_DAYS && line.first?.denominator != line.second?.denominator) return listed(line, withPeriods)
        val statement = when (line.metric) {
            MetricId.CANNSHEET_PRODUCT_LOG_COUNTS, MetricId.UNKNOWN -> return listed(line, withPeriods)
            MetricId.CANNSHEET_RECORDED_SPEND, MetricId.POOP_RATING_AVERAGES ->
                "Your ${line.noun} was ${word("lower", "higher", "the same")}"
            MetricId.POOP_AVERAGE_DURATION, MetricId.POOP_AVERAGE_INTERVAL ->
                "Your ${line.noun} was ${word("shorter", "longer", "the same")}"
            else -> {
                val verb = if (line.metric in ACTIVE_DAYS) "had" else "recorded"
                if (line.isZero) {
                    val time = if (withPeriods) " ${periods.first.phrase} or ${periods.second.phrase}" else ""
                    return Sentence("You $verb no ${line.noun}$time.", facts(line))
                }
                "You $verb ${word("fewer", "more", "the same number of")} ${line.noun}"
            }
        }
        val time = if (withPeriods) " ${periods.first.phrase} ${if (relation == 0) "as" else "than"} ${periods.second.phrase}" else ""
        val (first, second) = value(line.first) to value(line.second)
        return Sentence("$statement$time: $first" + if (first == second) "." else ", compared with $second.", facts(line))
    }

    /** "Entries in the morning: 5, compared with 2." */
    private fun listed(line: Line, withPeriods: Boolean): Sentence {
        val (first, second) = value(line.first) to value(line.second)
        val text = when {
            withPeriods -> " ${periods.first.phrase}: $first, compared with $second ${periods.second.phrase}."
            first == second -> ": $first in both periods."
            else -> ": $first, compared with $second."
        }
        return Sentence(line.noun.replaceFirstChar(Char::uppercaseChar) + text, facts(line))
    }

    /** "Average duration last week: 8 minutes." */
    private fun alone(line: Line, period: NamedPeriod?): Sentence {
        val time = if (period == null || line.metric == MetricId.CANNSHEET_INVENTORY_REMAINING) "" else " ${period.phrase}"
        return Sentence("${line.noun.replaceFirstChar(Char::uppercaseChar)}$time: ${value(line.first ?: line.second)}.", facts(line))
    }

    /** The facts as they are saved with the answer, where only their names tell the two periods apart. */
    private fun facts(line: Line): List<FactEvidence> =
        listOfNotNull(line.first?.named(periods.first, line.metric), line.second?.named(periods.second, line.metric)?.let { it.copy(factId = "${it.factId}_2") })

    private fun FactEvidence.named(period: NamedPeriod, metric: MetricId): FactEvidence = when {
        metric == MetricId.CANNSHEET_INVENTORY_REMAINING -> this
        // An app leaves out a unit that the label has already, as in "Average interval, in the last 30 days".
        unit in SECONDS -> copy(displayLabel = "$displayLabel, ${period.phrase}", displayValue = value(this), unit = null)
        else -> copy(displayLabel = "$displayLabel, ${period.phrase}")
    }

    /** In the order of the app, also where only one period has a part of the entries. */
    private fun inOrder(first: List<FactEvidence>, second: List<FactEvidence>): List<FactEvidence> {
        val all = first.toMutableList()
        var next = all.size
        for (fact in second.asReversed()) {
            val place = all.indexOfFirst { it.factId == fact.factId }
            if (place >= 0) next = place else all.add(next, fact)
        }
        return all
    }

    /** After "fewer entries at night", the total is not just "fewer entries". */
    private fun Line.overall(): Line = if (metric in TOTALS) Line(metric, "$noun overall", first, second) else this

    /** A single day is active or not. "1 of 1" says nothing more. */
    private val Line.isSingleDay: Boolean get() = metric in ACTIVE_DAYS && (first?.denominator == 1L || second?.denominator == 1L)

    private fun noun(fact: FactEvidence, entries: String): String {
        val metric = MetricId.fromWireName(fact.metricId)
        val part = PARTS[metric]?.find(fact.displayLabel.lowercase(Locale.ROOT))?.groupValues?.get(1)
        return when (metric) {
            MetricId.CANNSHEET_CONSUMPTION_COUNT, MetricId.POOP_ENTRY_COUNT -> entries
            MetricId.CANNSHEET_PURCHASE_COUNT -> "purchases"
            MetricId.CANNSHEET_RECORDED_SPEND -> "recorded spend"
            in ACTIVE_DAYS -> if (bristolType == null) "active days" else "days with $entries"
            MetricId.POOP_FREQUENCY_PER_WEEK -> "$entries per week"
            MetricId.POOP_AVERAGE_INTERVAL -> "average time between entries"
            else -> if (part != null) noun(metric, part, entries) else fact.displayLabel.replaceFirstChar(Char::lowercaseChar)
        }
    }

    private fun noun(metric: MetricId, part: String, entries: String): String = when (metric) {
        MetricId.CANNSHEET_TIME_BAND_COUNTS, MetricId.POOP_TIME_BAND_COUNTS -> if (part == "night") "$entries at night" else "$entries in the $part"
        MetricId.CANNSHEET_WEEKDAY_COUNTS, MetricId.POOP_WEEKDAY_COUNTS -> "$entries on ${part.replaceFirstChar(Char::uppercaseChar)}"
        MetricId.POOP_BRISTOL_TYPE_COUNTS -> "Bristol Type $part entries"
        MetricId.POOP_SIZE_COUNTS -> "size $part $entries"
        MetricId.POOP_SYMPTOM_COUNTS -> "$entries with $part"
        else -> "$part $entries"
    }

    private companion object {
        private const val PART_OF_DAY = "(?:morning|afternoon|evening|night)"
        private const val WEEKDAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)day"

        /** "Last night" names a period. It does not ask for the entries at night. */
        val PERIOD_WORDS = Regex("\\b(?:(?:last|this) $PART_OF_DAY|the $PART_OF_DAY before|$WEEKDAY)\\b")
        val RATING = Regex("\\b(?:pain|urgency|straining)\\b")
        val NOTED_SYMPTOM = Regex("\\b(?:symptoms?|blood|mucus|incomplete)\\b")
        val DURATION = Regex("\\b(?:durations?|minutes?|how long (?:do|does|did|am|was|it))\\b")
        val TIME_OF_DAY = Regex("\\b(?:${PART_OF_DAY}s?|(?:what|which) times?|times? of (?:the )?day|when|hours?)\\b")

        /** What splits the entries up, and how an app or a question names its parts. */
        val PARTS: Map<MetricId, Regex?> = mapOf(
            MetricId.CANNSHEET_TIME_BAND_COUNTS to Regex("\\b($PART_OF_DAY)s?\\b"),
            MetricId.CANNSHEET_WEEKDAY_COUNTS to Regex("\\b($WEEKDAY)\\b"),
            MetricId.CANNSHEET_PRODUCT_LOG_COUNTS to null,
            MetricId.POOP_TIME_BAND_COUNTS to Regex("\\b($PART_OF_DAY)s?\\b"),
            MetricId.POOP_WEEKDAY_COUNTS to Regex("\\b($WEEKDAY)\\b"),
            MetricId.POOP_BRISTOL_TYPE_COUNTS to Regex("\\btype ([1-7])\\b"),
            MetricId.POOP_COLOUR_COUNTS to Regex("\\b((?:dark|regular|light) brown|black|green|yellow)\\b"),
            MetricId.POOP_SIZE_COUNTS to Regex("\\bsize ([1-6])\\b"),
            MetricId.POOP_SYMPTOM_COUNTS to Regex("\\b(blood|mucus|incomplete evacuation)\\b"),
        )
        val TOTALS = setOf(MetricId.CANNSHEET_CONSUMPTION_COUNT, MetricId.POOP_ENTRY_COUNT)
        val ACTIVE_DAYS = setOf(MetricId.CANNSHEET_ACTIVE_DAYS, MetricId.POOP_ACTIVE_DAYS)
        val SECONDS = mapOf("seconds" to 1, "minutes" to 60, "hours" to 60 * 60, "days" to 24 * 60 * 60)
        val NUMBER = Regex("\\d[\\d,]*(?:\\.\\d+)?")

        fun prefix(source: AppSource) = if (source == AppSource.CANNSHEET) "cannsheet." else "poop."

        /** Without the total, a part that is missing can be zero or not counted at all. A single day has no weekly rate. */
        fun totalFor(metric: MetricId): MetricId? = when {
            metric !in PARTS && metric != MetricId.POOP_FREQUENCY_PER_WEEK -> null
            metric.wireName.startsWith(prefix(AppSource.CANNSHEET)) -> MetricId.CANNSHEET_CONSUMPTION_COUNT
            else -> MetricId.POOP_ENTRY_COUNT
        }

        fun amount(fact: FactEvidence?): BigDecimal {
            val number = fact?.displayValue?.let(NUMBER::find)?.value ?: return BigDecimal.ZERO
            return BigDecimal(number.replace(",", "")) * BigDecimal(SECONDS[fact.unit] ?: 1)
        }

        fun value(fact: FactEvidence?): String = when {
            fact == null -> "none"
            fact.metricId == MetricId.POOP_ACTIVE_DAYS.wireName && fact.denominator != null -> "${fact.displayValue} of ${fact.denominator}"
            fact.displayValue == "0" -> "none"
            fact.unit in SECONDS -> "${fact.displayValue} ${if (fact.displayValue == "1") fact.unit?.removeSuffix("s") else fact.unit}"
            // "(across 5 of 5 purchases with recorded costs)" only matters if some have none.
            fact.metricId == MetricId.CANNSHEET_RECORDED_SPEND.wireName && fact.coveragePercent == 100 -> fact.displayValue.substringBefore(" (")
            else -> fact.displayValue
        }
    }
}
