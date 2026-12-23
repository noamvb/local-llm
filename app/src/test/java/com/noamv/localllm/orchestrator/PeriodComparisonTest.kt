package com.noamv.localllm.orchestrator

import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.FactEvidence
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.RouterDecision
import com.noamv.localllm.router.DeterministicQueryRouter
import com.noamv.localllm.router.Symptom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * What LocalLLM answers when a question compares two periods. The facts are worded as both apps send them.
 * Every question is asked on Tuesday 22 December 2026.
 */
class PeriodComparisonTest {

    @Test
    fun testSaysWhichPeriodHasMore() {
        assertEquals(
            "You recorded fewer consumption entries so far this week than last week: 6, compared with 13. Active days: 2 of 2, compared with 4 of 7.",
            answer("Did I smoke more than last week?", CANNSHEET_THIS_WEEK, CANNSHEET_LAST_WEEK),
        )
        assertEquals(
            "You recorded more consumption entries last week than so far this week: 13, compared with 6. Active days: 4 of 7, compared with 2 of 2.",
            answer("Was my smoking higher last week or this week?", CANNSHEET_LAST_WEEK, CANNSHEET_THIS_WEEK),
        )
        assertEquals(
            "You recorded fewer entries so far this week than last week: 2, compared with 6. Active days: 1 of 2, compared with 5 of 7.",
            answer("Did I go more this week than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
        )
        // Periods of the same length can have fewer active days.
        assertEquals(
            "You recorded more consumption entries in the last 7 days than in the 7 days before: 13, compared with 9. You had fewer active days: 4 of 7, compared with 5 of 7.",
            answer(
                "Did I smoke more in the last 7 days than in the 7 days before?",
                CANNSHEET_LAST_WEEK,
                listOf(cannsheet(MetricId.CANNSHEET_CONSUMPTION_COUNT, "Consumption entries recorded", "9"), activeDays(5, 7)),
            ),
        )
    }

    @Test
    fun testTheSameNumberAndNone() {
        fun entries(first: String, second: String) = answer(
            "Did I smoke more yesterday than the day before?",
            listOf(cannsheet(MetricId.CANNSHEET_CONSUMPTION_COUNT, "Consumption entries recorded", first), activeDays(1, 1)),
            listOf(cannsheet(MetricId.CANNSHEET_CONSUMPTION_COUNT, "Consumption entries recorded", second), activeDays(1, 1)),
        )

        assertEquals("You recorded the same number of consumption entries yesterday as the day before: 3.", entries("3", "3"))
        assertEquals("You recorded more consumption entries yesterday than the day before: 3, compared with none.", entries("3", "0"))
        assertEquals("You recorded no consumption entries yesterday or the day before.", entries("0", "0"))
        // As text, "9" is more than "1,012".
        assertEquals("You recorded fewer consumption entries yesterday than the day before: 9, compared with 1,012.", entries("9", "1,012"))
    }

    @Test
    fun testThePartThatTheQuestionNamesComesFirst() {
        assertEquals(
            "You recorded fewer consumption entries at night so far this week than last week: none, compared with 4. " +
                "You recorded fewer consumption entries overall: 6, compared with 13. Active days: 2 of 2, compared with 4 of 7.",
            answer("Did I smoke more at night than last week?", CANNSHEET_THIS_WEEK, CANNSHEET_LAST_WEEK),
        )
        assertEquals(
            "You recorded more entries with blood so far this week than last week: 2, compared with 1. You recorded fewer entries overall: 2, compared with 6.",
            answer("Did I have more blood this week than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
        )
        assertEquals(
            "You recorded no size 1 entries so far this week or last week. You recorded fewer entries overall: 2, compared with 6.",
            answer("Did I have more of size 1 this week than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
        )
        assertEquals(
            "Most frequently logged product type so far this week: Joint (5 entries), compared with Joint and Pen (tied at 4 entries each) last week. " +
                "You recorded fewer consumption entries overall: 6, compared with 13. Active days: 2 of 2, compared with 4 of 7.",
            answer("Which product did I use most this week compared to last week?", CANNSHEET_THIS_WEEK, CANNSHEET_LAST_WEEK),
        )
    }

    @Test
    fun testPartsAreListedIfTheQuestionNamesNone() = assertEquals(
        "You recorded fewer entries so far this week than last week: 2, compared with 6. " +
            "Bristol Type 2 entries: 1 in both periods. Bristol Type 3 entries: 1, compared with none. Bristol Type 4 entries: none, compared with 2. " +
            "Bristol Type 6 entries: none, compared with 3.",
        answer("Compare my Bristol types this week with last week", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
    )

    @Test
    fun testMoney() {
        assertEquals(
            "Your recorded spend was higher so far this week than last week: $120.00, compared with $36.34 (across 1 of 2 purchases with recorded costs). " +
                "You recorded the same number of purchases: 2.",
            answer("Did I spend more than last week?", CANNSHEET_THIS_WEEK, CANNSHEET_LAST_WEEK),
        )
        // Without a cost there is no spend to compare. It is not zero.
        assertEquals(
            "You recorded more purchases last week than so far this week: 2, compared with none. " +
                "Recorded spend last week: $36.34 (across 1 of 2 purchases with recorded costs).",
            answer(
                "Did I spend more last week than this week?",
                CANNSHEET_LAST_WEEK,
                listOf(cannsheet(MetricId.CANNSHEET_PURCHASE_COUNT, "Purchases recorded", "0")),
            ),
        )
    }

    @Test
    fun testDurationsAreComparedAcrossUnits() {
        fun interval(value: String, unit: String) = poop(MetricId.POOP_AVERAGE_INTERVAL, "Average interval between entries", value, unit)

        assertEquals(
            "Your average time between entries was longer in the last 30 days than in the 30 days before: 1.5 days, compared with 22.2 hours.",
            answer("Is the average gap getting longer?", listOf(interval("1.5", "days")), listOf(interval("22.2", "hours")), AppSource.POOP_SCHEDULE),
        )
        assertEquals(
            "Your average duration was shorter so far this week than last week: 1 minute, compared with 11 minutes.",
            answer("Did it take longer than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
        )
    }

    @Test
    fun testPainIsComparedByItsRating() {
        for (question in listOf("Did I have more pain than last week?", "Did it hurt more than last week?")) {
            assertEquals(
                question,
                "Your average pain rating was higher so far this week than last week: 2.4, compared with 1.5.",
                answer(question, POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
            )
        }
        assertNull(answer("Did I strain more than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE))
    }

    @Test
    fun testSymptomsInGeneralAreAllCompared() = assertEquals(
        "Your average urgency rating was lower so far this week than last week: 2.0, compared with 2.2. Your average pain rating was higher: 2.4, compared with 1.5. " +
            "You recorded fewer entries overall: 2, compared with 6. Entries with blood: 2, compared with 1.",
        answer("Did I have more symptoms than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
    )

    @Test
    fun testEverySymptomThatTheQuestionNamesIsCompared() {
        fun week(entries: String, blood: String, mucus: String, pain: String) = listOf(
            poop(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", entries, "entries"),
            poop(MetricId.POOP_SYMPTOM_COUNTS, "blood symptom", blood, "entries"),
            poop(MetricId.POOP_SYMPTOM_COUNTS, "mucus symptom", mucus, "entries"),
            poop(MetricId.POOP_RATING_AVERAGES, "Average pain rating", pain, "rating"),
            poop(MetricId.POOP_RATING_AVERAGES, "Average straining rating", "0.0", "rating"),
        )

        assertEquals(
            "You recorded more entries with blood so far this week than last week: 2, compared with 1. You recorded fewer entries overall: 2, compared with 6.",
            answer("Did I bleed more than last week?", POOP_THIS_WEEK, POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
        )
        // Also if there was none in either week.
        assertEquals(
            "You recorded no entries with blood so far this week or last week. You recorded no entries with mucus. You recorded fewer entries overall: 2, compared with 7.",
            answer("Did I have more blood and mucus than last week?", week("2", "0", "0", "1.0"), week("7", "0", "0", "1.0"), AppSource.POOP_SCHEDULE),
        )
        assertEquals(
            "Your average pain rating was higher so far this week than last week: 1.5, compared with 1.0. Your average straining rating was the same: 0.0.",
            answer("Did I have more pain and straining than last week?", week("2", "0", "0", "1.5"), week("7", "0", "0", "1.0"), AppSource.POOP_SCHEDULE),
        )
    }

    @Test
    fun testAPeriodWithoutNumbers() {
        assertEquals(
            "There are no numbers from last week to compare with. Consumption entries so far this week: 6. Active days: 2 of 2.",
            answer("Did I smoke more than last week?", CANNSHEET_THIS_WEEK, emptyList()),
        )
        assertEquals(
            "There are no numbers from this week to compare with. Average duration last week: 11 minutes.",
            answer("Did it take longer than last week?", emptyList(), POOP_LAST_WEEK, AppSource.POOP_SCHEDULE),
        )
        assertNull(answer("Did I smoke more than last week?", emptyList(), emptyList()))
    }

    /** Last week, no symptom was filled in. Cannsheet has numbers for both weeks. */
    @Test
    fun testAMissingSymptomDoesNotHideTheOtherApp() = assertEquals(
        "You recorded fewer consumption entries so far this week than last week: 6, compared with 13. Active days: 2 of 2, compared with 4 of 7. " +
            "There are no numbers from last week to compare with. Average pain rating so far this week: 2.4.",
        answer(
            "Did I smoke more and have more pain than last week?",
            CANNSHEET_THIS_WEEK + POOP_THIS_WEEK,
            CANNSHEET_LAST_WEEK + poop(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", "6", "entries"),
            AppSource.POOP_SCHEDULE,
        ),
    )

    @Test
    fun testTwoAppsStayApart() = assertEquals(
        "You recorded fewer consumption entries so far this week than last week: 6, compared with 13. Active days: 2 of 2, compared with 4 of 7. " +
            "You recorded fewer Poop Schedule entries so far this week than last week: 2, compared with 6. Active days: 1 of 2, compared with 5 of 7.",
        answer("Did I smoke and poop more this week than last week?", CANNSHEET_THIS_WEEK + POOP_THIS_WEEK, CANNSHEET_LAST_WEEK + POOP_LAST_WEEK),
    )

    @Test
    fun testTheAppsAreAskedForBothPeriods() {
        val queries = compare("Did I spend more on weed than last week, and what is left in my stash?").queries

        assertEquals(
            listOf(QueryPeriod.ExplicitDates("2026-12-21", "2026-12-22"), QueryPeriod.ExplicitDates("2026-12-14", "2026-12-20")),
            queries.map { it.period },
        )
        // The stash is only known as it is now.
        assertEquals(listOf(true, false), queries.map { MetricId.CANNSHEET_INVENTORY_REMAINING in it.metrics })
        assertEquals(
            "Your recorded spend was higher so far this week than last week: $120.00, compared with $36.34 (across 1 of 2 purchases with recorded costs). " +
                "You recorded the same number of purchases: 2. Products currently open: 5 (2 unopened).",
            answer("Did I spend more on weed than last week, and what is left in my stash?", CANNSHEET_THIS_WEEK, CANNSHEET_LAST_WEEK),
        )
    }

    @Test
    fun testAFilterIsPartOfEveryCount() {
        val question = "Did I have more type 4 this week than last week?"

        assertEquals(listOf("4", "4"), compare(question, AppSource.POOP_SCHEDULE).queries.map { it.filters.single().value })
        assertEquals(
            "You recorded fewer Bristol Type 4 entries so far this week than last week: none, compared with 2.",
            answer(
                question,
                listOf(poop(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", "0", "entries")),
                listOf(poop(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", "2", "entries")),
                AppSource.POOP_SCHEDULE,
            ),
        )
    }

    /** The apps show the saved facts next to the answer, and only their names tell the two periods apart. */
    @Test
    fun testEachSavedFactNamesItsPeriod() {
        val answer = checkNotNull(ask("Did I smoke more than last week?", CANNSHEET_THIS_WEEK, CANNSHEET_LAST_WEEK))

        assertEquals(
            listOf(
                "Consumption entries recorded, so far this week" to "6",
                "Consumption entries recorded, last week" to "13",
                "Days with activity, so far this week" to "2 of 2",
                "Days with activity, last week" to "4 of 7",
            ),
            answer.facts.map { it.displayLabel to it.displayValue },
        )
        assertEquals(answer.facts.map { it.factId }, answer.citations.flatMap { it.citedFactIds })
        assertEquals(4, answer.facts.distinctBy { it.factId }.size)
        assertEquals(answer.text, answer.citations.joinToString(" ") { it.sentence })
    }

    /** The apps own all statistics, so LocalLLM must not calculate a difference or a percentage. */
    @Test
    fun testNoNumberIsLocalLlmsOwn() {
        val number = Regex("\\d[\\d.,]*\\d|\\d")
        val questions = listOf(
            "Did I smoke more than last week?" to AppSource.CANNSHEET,
            "How much more did I spend this week than last week?" to AppSource.CANNSHEET,
            "Compare the time of day I smoke this week and last week" to AppSource.CANNSHEET,
            "How much did my frequency change since last week?" to AppSource.POOP_SCHEDULE,
            "Compare my colours, sizes, symptoms and pain this week with last week" to AppSource.POOP_SCHEDULE,
            "Did it take longer this week than last week?" to AppSource.POOP_SCHEDULE,
        )

        for ((question, source) in questions) {
            val (first, second) = if (source == AppSource.CANNSHEET) CANNSHEET_THIS_WEEK to CANNSHEET_LAST_WEEK else POOP_THIS_WEEK to POOP_LAST_WEEK
            val answer = checkNotNull(ask(question, first, second, source))
            for (citation in answer.citations) {
                val known = answer.facts.filter { it.factId in citation.citedFactIds }
                    .flatMap { number.findAll("${it.displayLabel} ${it.displayValue} ${it.denominator}").map(MatchResult::value) }
                val unknown = number.findAll(citation.sentence).map { it.value }.filter { it !in known }.toList()
                assertTrue("$unknown in \"${citation.sentence}\"", unknown.isEmpty())
            }
        }
    }

    private fun answer(question: String, first: List<FactEvidence>, second: List<FactEvidence>, source: AppSource = AppSource.CANNSHEET): String? =
        ask(question, first, second, source)?.text

    /** Only the facts that are asked for arrive here. */
    private fun ask(question: String, first: List<FactEvidence>, second: List<FactEvidence>, source: AppSource = AppSource.CANNSHEET): PeriodComparison.Answer? {
        val comparison = compare(question, source)
        val (one, two) = listOf(first, second).zip(comparison.queries) { facts, query ->
            Symptom.select(facts.filter { MetricId.fromWireName(it.metricId) in query.metrics }, route(question, source).symptoms)
        }
        return comparison.answer(one, two)
    }

    private fun compare(question: String, source: AppSource = AppSource.CANNSHEET): PeriodComparison {
        val routed = route(question, source)
        val periods = checkNotNull(routed.comparison) { "\"$question\" compares nothing" }
        return PeriodComparison(question, (routed.decision as RouterDecision.Query).query, periods, routed.symptoms)
    }

    private fun route(question: String, source: AppSource) =
        DeterministicQueryRouter.route(question, LocalDate.of(2026, 12, 22), source, allowCrossApp = true)

    private companion object {
        fun cannsheet(metric: MetricId, label: String, value: String, denominator: Long? = null, coveragePercent: Int? = null) =
            fact(AppSource.CANNSHEET, metric, label, value, null, denominator, coveragePercent)

        fun poop(metric: MetricId, label: String, value: String, unit: String, denominator: Long? = null) =
            fact(AppSource.POOP_SCHEDULE, metric, label, value, unit, denominator, 100)

        fun activeDays(count: Int, days: Long) = cannsheet(MetricId.CANNSHEET_ACTIVE_DAYS, "Days with activity", "$count of $days", days)

        fun fact(source: AppSource, metric: MetricId, label: String, value: String, unit: String?, denominator: Long?, coveragePercent: Int?) = FactEvidence(
            factId = "fact ${metric.wireName} $label",
            sourceApp = source,
            sourceContractVersion = 2,
            metricId = metric.wireName,
            displayLabel = label,
            displayValue = value,
            unit = unit,
            denominator = denominator,
            coveragePercent = coveragePercent,
            timezone = "America/Toronto",
            asOfTime = 1L,
            sourceRevision = "1",
        )

        val CANNSHEET_THIS_WEEK = listOf(
            cannsheet(MetricId.CANNSHEET_PURCHASE_COUNT, "Purchases recorded", "2", 2),
            cannsheet(MetricId.CANNSHEET_RECORDED_SPEND, "Recorded spend in range", "$120.00 (across 2 of 2 purchases with recorded costs)", 2, 100),
            cannsheet(MetricId.CANNSHEET_RECORDED_SPEND_COVERAGE, "Recorded spend coverage", "100% (2 of 2 purchases have recorded costs)", 2, 100),
            cannsheet(MetricId.CANNSHEET_INVENTORY_REMAINING, "Products currently open", "5 (2 unopened)"),
            cannsheet(MetricId.CANNSHEET_CONSUMPTION_COUNT, "Consumption entries recorded", "6", 6),
            activeDays(2, 2),
            cannsheet(MetricId.CANNSHEET_TIME_BAND_COUNTS, "Entries logged in evening", "6", 6),
            cannsheet(MetricId.CANNSHEET_PRODUCT_LOG_COUNTS, "Most frequently logged product type", "Joint (5 entries)", 6),
        )
        val CANNSHEET_LAST_WEEK = listOf(
            cannsheet(MetricId.CANNSHEET_PURCHASE_COUNT, "Purchases recorded", "2", 2),
            cannsheet(MetricId.CANNSHEET_RECORDED_SPEND, "Recorded spend in range", "$36.34 (across 1 of 2 purchases with recorded costs)", 2, 50),
            cannsheet(MetricId.CANNSHEET_RECORDED_SPEND_COVERAGE, "Recorded spend coverage", "50% (1 of 2 purchases have recorded costs)", 2, 50),
            cannsheet(MetricId.CANNSHEET_INVENTORY_REMAINING, "Products currently open", "5 (2 unopened)"),
            cannsheet(MetricId.CANNSHEET_CONSUMPTION_COUNT, "Consumption entries recorded", "13", 13),
            activeDays(4, 7),
            cannsheet(MetricId.CANNSHEET_TIME_BAND_COUNTS, "Entries logged in night", "4", 13),
            cannsheet(MetricId.CANNSHEET_TIME_BAND_COUNTS, "Entries logged in evening", "9", 13),
            cannsheet(MetricId.CANNSHEET_PRODUCT_LOG_COUNTS, "Most frequently logged product type", "Joint and Pen (tied at 4 entries each)", 13),
        )
        val POOP_THIS_WEEK = listOf(
            poop(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", "2", "entries", 2),
            poop(MetricId.POOP_ACTIVE_DAYS, "Active logging days", "1", "days", 2),
            poop(MetricId.POOP_FREQUENCY_PER_WEEK, "Entries per week", "7.0", "entries/week", 7),
            poop(MetricId.POOP_AVERAGE_DURATION, "Average duration", "1", "minutes"),
            poop(MetricId.POOP_BRISTOL_TYPE_COUNTS, "Bristol Type 2 entries", "1", "entries", 2),
            poop(MetricId.POOP_BRISTOL_TYPE_COUNTS, "Bristol Type 3 entries", "1", "entries", 2),
            poop(MetricId.POOP_COLOUR_COUNTS, "light brown colour entries", "2", "entries", 2),
            poop(MetricId.POOP_SIZE_COUNTS, "Size 3 entries", "2", "entries", 2),
            poop(MetricId.POOP_SYMPTOM_COUNTS, "blood symptom", "2", "entries", 2),
            poop(MetricId.POOP_RATING_AVERAGES, "Average urgency rating", "2.0", "rating", 10),
            poop(MetricId.POOP_RATING_AVERAGES, "Average pain rating", "2.4", "rating", 10),
        )
        val POOP_LAST_WEEK = listOf(
            poop(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", "6", "entries", 6),
            poop(MetricId.POOP_ACTIVE_DAYS, "Active logging days", "5", "days", 7),
            poop(MetricId.POOP_FREQUENCY_PER_WEEK, "Entries per week", "6.0", "entries/week", 7),
            poop(MetricId.POOP_AVERAGE_DURATION, "Average duration", "11", "minutes"),
            poop(MetricId.POOP_BRISTOL_TYPE_COUNTS, "Bristol Type 2 entries", "1", "entries", 6),
            poop(MetricId.POOP_BRISTOL_TYPE_COUNTS, "Bristol Type 4 entries", "2", "entries", 6),
            poop(MetricId.POOP_BRISTOL_TYPE_COUNTS, "Bristol Type 6 entries", "3", "entries", 6),
            poop(MetricId.POOP_COLOUR_COUNTS, "black colour entries", "4", "entries", 6),
            poop(MetricId.POOP_COLOUR_COUNTS, "light brown colour entries", "2", "entries", 6),
            poop(MetricId.POOP_SIZE_COUNTS, "Size 3 entries", "6", "entries", 6),
            poop(MetricId.POOP_SYMPTOM_COUNTS, "blood symptom", "1", "entries", 6),
            poop(MetricId.POOP_RATING_AVERAGES, "Average urgency rating", "2.2", "rating", 10),
            poop(MetricId.POOP_RATING_AVERAGES, "Average pain rating", "1.5", "rating", 10),
        )
    }
}
