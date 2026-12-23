package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.AggregateQuery
import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.ClarificationId
import com.noamv.localllm.contract.v2.LimitationId
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.QueryComparison
import com.noamv.localllm.contract.v2.QueryGrouping
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.QueryResultMode
import com.noamv.localllm.contract.v2.RouterDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DeterministicQueryRouterTest {

    @Test
    fun testSpendQueryRoutesToCannsheetSpendMetrics() {
        val decision = DeterministicQueryRouter.route(
            question = "How much did I spend on cannabis this month?",
            today = TODAY,
            defaultSource = AppSource.CANNSHEET,
        ).decision

        assertTrue(decision is RouterDecision.Query)
        val query = (decision as RouterDecision.Query).query
        assertEquals(listOf(AppSource.CANNSHEET), query.sources)
        assertTrue(query.metrics.contains(MetricId.CANNSHEET_RECORDED_SPEND))
        assertEquals(QueryPeriod.ExplicitDates("2026-12-01", "2026-12-22"), query.period)
        assertEquals(QueryComparison.NONE, query.comparison)
    }

    @Test
    fun testDigestiveBristolTypeAndFilterParsing() {
        val decision = DeterministicQueryRouter.route(
            question = "How many type 4 bowel movements did I log this week by day?",
            today = TODAY,
            defaultSource = AppSource.POOP_SCHEDULE,
        ).decision

        assertTrue(decision is RouterDecision.Query)
        val query = (decision as RouterDecision.Query).query
        assertEquals(listOf(AppSource.POOP_SCHEDULE), query.sources)
        assertTrue(query.metrics.contains(MetricId.POOP_BRISTOL_TYPE_COUNTS) || query.metrics.contains(MetricId.POOP_ENTRY_COUNT))
        assertEquals(THIS_WEEK, query.period)
        assertTrue(query.groupings.contains(QueryGrouping.DAY))
        assertEquals(1, query.filters.size)
        assertEquals("poop.bristol_type", query.filters[0].field)
        assertEquals("4", query.filters[0].value)
    }

    @Test
    fun testExplicitDateRangeAndComparison() {
        val decision = DeterministicQueryRouter.route(
            question = "Compare my weed consumption from 2026-08-01 to 2026-08-15 versus the prior period",
            today = TODAY,
            defaultSource = AppSource.CANNSHEET,
        ).decision

        assertTrue(decision is RouterDecision.Query)
        val query = (decision as RouterDecision.Query).query
        assertTrue(query.period is QueryPeriod.ExplicitDates)
        val period = query.period as QueryPeriod.ExplicitDates
        assertEquals("2026-08-01", period.start)
        assertEquals("2026-08-15", period.end)
        assertEquals(QueryComparison.PREVIOUS_EQUAL_PERIOD, query.comparison)
    }

    @Test
    fun testCrossAppPromptRoutesToBothSources() {
        val decision = DeterministicQueryRouter.route(
            question = "Compare my cannabis consumption with my poop schedule frequency",
            today = TODAY,
            defaultSource = AppSource.CANNSHEET,
            allowCrossApp = true,
        ).decision

        assertTrue(decision is RouterDecision.Query)
        val query = (decision as RouterDecision.Query).query
        assertTrue(query.sources.contains(AppSource.CANNSHEET))
        assertTrue(query.sources.contains(AppSource.POOP_SCHEDULE))
    }

    @Test
    fun testWriteActionIntentBlockedAsReadOnly() {
        val deleteDecision = DeterministicQueryRouter.route(
            question = "Delete my last cannabis log entry",
            today = TODAY,
        ).decision
        assertTrue(deleteDecision is RouterDecision.Unsupported)
        assertEquals(LimitationId.READ_ONLY, (deleteDecision as RouterDecision.Unsupported).limitationId)

        val createDecision = DeterministicQueryRouter.route(
            question = "Add a new purchase record for $50",
            today = TODAY,
        ).decision
        assertTrue(createDecision is RouterDecision.Unsupported)
        assertEquals(LimitationId.READ_ONLY, (createDecision as RouterDecision.Unsupported).limitationId)
    }

    @Test
    fun testMedicalDiagnosisIntentBlockedAsMedical() {
        val medicalDecision = DeterministicQueryRouter.route(
            question = "Do my frequent loose stools indicate IBS or infection?",
            today = TODAY,
        ).decision
        assertTrue(medicalDecision is RouterDecision.Unsupported)
        assertEquals(LimitationId.MEDICAL_OR_CAUSAL, (medicalDecision as RouterDecision.Unsupported).limitationId)
    }

    @Test
    fun testCrossAppWithoutConsentReturnsClarify() {
        val decision = DeterministicQueryRouter.route(
            question = "Compare my cannabis consumption with my poop schedule frequency",
            today = TODAY,
            defaultSource = AppSource.CANNSHEET,
            allowCrossApp = false,
        ).decision

        assertTrue(decision is RouterDecision.Clarify)
        assertEquals(ClarificationId.CHOOSE_SOURCE, (decision as RouterDecision.Clarify).clarificationId)
    }

    @Test
    fun testSpendScheduleDoesNotPullBothSources() {
        val decision = DeterministicQueryRouter.route(
            question = "what's my spend schedule",
            today = TODAY,
            defaultSource = AppSource.CANNSHEET,
            allowCrossApp = false,
        ).decision

        // Must not return two sources
        if (decision is RouterDecision.Query) {
            assertEquals(1, decision.query.sources.size)
        } else {
            assertTrue(decision is RouterDecision.Clarify)
        }
    }

    @Test
    fun testMaxSourcesAllowedIsEnforced() {
        val decision = DeterministicQueryRouter.route(
            question = "Compare my cannabis and bowel habits",
            today = TODAY,
            defaultSource = AppSource.CANNSHEET,
            allowCrossApp = true,
            maxSourcesAllowed = 1,
        ).decision

        assertTrue(decision is RouterDecision.Query)
        val query = (decision as RouterDecision.Query).query
        assertEquals(1, query.sources.size)
    }

    /** Poop Schedule has no such records. Its own entries would look like an answer. */
    @Test
    fun testSmokingAndPurchasesAskedInPoopScheduleNeedCannsheet() {
        for (question in listOf(
            "Did I smoke more than last week?",
            "How often did I vape yesterday?",
            "Did my smoking go up?",
            "Did I spend more than last month?",
            "How many times did I buy something in November?",
        )) {
            assertEquals(question, CHOOSE_SOURCE, routeInPoopSchedule(question, allowCrossApp = false))
            assertEquals(question, listOf(AppSource.CANNSHEET), queryInPoopSchedule(question).sources)
            assertEquals(question, listOf(AppSource.CANNSHEET), (DeterministicQueryRouter.route(question, TODAY).decision as RouterDecision.Query).query.sources)
        }
    }

    @Test
    fun testTimeOnTheToiletIsAskedOfPoopSchedule() {
        for (question in listOf("Did I spend more time than last week?", "Did I spend longer on the toilet today?", "How much time did I take yesterday?")) {
            val query = (routeInPoopSchedule(question, allowCrossApp = false) as RouterDecision.Query).query
            assertEquals(question, listOf(AppSource.POOP_SCHEDULE), query.sources)
            assertTrue(question, MetricId.POOP_AVERAGE_DURATION in query.metrics)
        }
        // These are not about a strain or pot.
        assertEquals(listOf(AppSource.POOP_SCHEDULE), queryInPoopSchedule("Did I have more straining this week?").sources)
        assertEquals(listOf(AppSource.POOP_SCHEDULE), queryInPoopSchedule("Did I go to the potty more this week?").sources)
        assertEquals(AppSource.CANNSHEET, queryInPoopSchedule("Which strain did I use most?").sources.first())
        assertEquals(AppSource.CANNSHEET, queryInPoopSchedule("How much pot did I use?").sources.first())
    }

    @Test
    fun testAverageTimeAsksHowLongItTakes() {
        for (question in listOf(
            "What was my average time on the toilet last week?",
            "What was my average time?",
            "What's the average time I spend on the toilet?",
            "What is my mean time in the bathroom?",
            "How much time did I spend on the toilet yesterday?",
            "What is my usual time on the toilet?",
            "What was my average toilet time in November?",
            "What is the time per visit?",
            "Was my average time on the toilet between 1 and 10 December higher than usual?",
        )) {
            assertEquals(question, listOf(MetricId.POOP_AVERAGE_DURATION), queryInPoopSchedule(question).metrics)
        }
        assertEquals(
            listOf(MetricId.POOP_AVERAGE_DURATION, MetricId.POOP_ENTRY_COUNT, MetricId.POOP_ACTIVE_DAYS),
            (routeInPoopSchedule("What is my average poop time?", allowCrossApp = false) as RouterDecision.Query).query.metrics,
        )
    }

    /** True for the old code too. With the interval alone, the model counts entries, and the answer check refuses that. */
    @Test
    fun testAverageTimeBetweenEntriesIsNotHowLongItTakes() {
        for (question in listOf("What was the average time between visits last week?", "How much time is there between visits?")) {
            assertEquals(question, listOf(MetricId.POOP_AVERAGE_INTERVAL, MetricId.POOP_TIME_BAND_COUNTS), queryInPoopSchedule(question).metrics)
        }
    }

    @Test
    fun testAverageTimeNextToSmokingIsNotTheTimeOfDayOfSmoking() {
        val query = queryInPoopSchedule("Is my average time on the toilet up when I smoke and poop?")
        assertEquals(listOf(AppSource.CANNSHEET, AppSource.POOP_SCHEDULE), query.sources)
        assertTrue(MetricId.POOP_AVERAGE_DURATION in query.metrics)
        assertFalse(MetricId.CANNSHEET_TIME_BAND_COUNTS in query.metrics)
    }

    /** Mostly true for the old code too. This keeps the rule for lengths of time from taking these over. */
    @Test
    fun testTheTimeOfDayIsNotALengthOfTime() {
        for (question in listOf(
            "What time do I usually go?",
            "On average what time do I go?",
            "What is the average time I go?",
            "What is the average time I usually go to the bathroom?",
            "What is my average time of day?",
            "What is my usual time?",
            "What is my average start time?",
            "What time was I last in the bathroom?",
            "When was the last time in the bathroom?",
            "Do I go more in the morning?",
        )) {
            val metrics = queryInPoopSchedule(question).metrics
            assertTrue(question, MetricId.POOP_TIME_BAND_COUNTS in metrics)
            assertFalse(question, MetricId.POOP_AVERAGE_DURATION in metrics)
        }
        // This one asks for both.
        val both = queryInPoopSchedule("At what time of day is my average time on the toilet highest?").metrics
        assertEquals(setOf(MetricId.POOP_AVERAGE_DURATION, MetricId.POOP_TIME_BAND_COUNTS), both.toSet())
        // Cannsheet records no durations. Its answers stay as they were.
        val cannsheet = (DeterministicQueryRouter.route("What was my average time last week?", TODAY).decision as RouterDecision.Query).query
        assertEquals(listOf(MetricId.CANNSHEET_TIME_BAND_COUNTS), cannsheet.metrics)
    }

    @Test
    fun testAQuestionAboutBothAppsAsksBoth() {
        for (question in listOf(
            "Do I go more often when I smoke?",
            "Did I smoke and poop more this week?",
            "Did I smoke more than last week and did I go more?",
        )) {
            assertEquals(question, CHOOSE_SOURCE, routeInPoopSchedule(question, allowCrossApp = false))
            val query = queryInPoopSchedule(question)
            assertEquals(question, listOf(AppSource.CANNSHEET, AppSource.POOP_SCHEDULE), query.sources)
            assertEquals(question, setOf("cannsheet", "poop"), query.metrics.map { it.wireName.substringBefore('.') }.toSet())
        }
        assertEquals(listOf(AppSource.CANNSHEET), queryInPoopSchedule("Did I go through more joints when I smoked last week?").sources)
    }

    /** Poop Schedule rates these three. It has no count of them. */
    @Test
    fun testPainUrgencyAndStrainingAskForTheirRating() {
        for ((question, symptom) in listOf(
            "Did I have pain last week?" to Symptom.PAIN,
            "How bad was my pain last week?" to Symptom.PAIN,
            "Was it painful yesterday?" to Symptom.PAIN,
            "Did it hurt last week?" to Symptom.PAIN,
            "How much urgency did I have last week?" to Symptom.URGENCY,
            "How urgent was it yesterday?" to Symptom.URGENCY,
            "How strong was the urge last week?" to Symptom.URGENCY,
            "Did I have straining last week?" to Symptom.STRAINING,
            "Did I strain last week?" to Symptom.STRAINING,
            "Did I ever strain?" to Symptom.STRAINING,
            "How often did I have to strain last week?" to Symptom.STRAINING,
        )) {
            assertAsksOnlyFor(question, MetricId.POOP_RATING_AVERAGES, symptom)
        }
    }

    @Test
    fun testBloodMucusAndIncompleteEvacuationAskForTheirCounts() {
        for ((question, symptom) in listOf(
            "Did I see blood last week?" to Symptom.BLOOD,
            "Was it bloody yesterday?" to Symptom.BLOOD,
            "Did I bleed last week?" to Symptom.BLOOD,
            "Was there mucus last week?" to Symptom.MUCUS,
            "Did I have incomplete evacuation last week?" to Symptom.INCOMPLETE_EVACUATION,
            "Did it feel incomplete yesterday?" to Symptom.INCOMPLETE_EVACUATION,
        )) {
            assertAsksOnlyFor(question, MetricId.POOP_SYMPTOM_COUNTS, symptom)
        }
    }

    @Test
    fun testSymptomsInGeneralAreAllOfThem() {
        for (question in listOf("Any symptoms last week?", "Which symptoms did I have besides pain?")) {
            val routed = DeterministicQueryRouter.route(question, TODAY, AppSource.POOP_SCHEDULE)

            assertEquals(question, Symptom.entries.toSet(), routed.symptoms)
            assertEquals(question, setOf(MetricId.POOP_RATING_AVERAGES, MetricId.POOP_SYMPTOM_COUNTS), (routed.decision as RouterDecision.Query).query.metrics.toSet())
        }
    }

    /** The number of all entries would look like the number of entries with pain. */
    @Test
    fun testHowOftenASymptomIsNotHowOftenIGo() {
        assertAsksOnlyFor("How often did I have pain last week?", MetricId.POOP_RATING_AVERAGES, Symptom.PAIN)
        assertAsksOnlyFor("How many times did I have blood last week?", MetricId.POOP_SYMPTOM_COUNTS, Symptom.BLOOD)
        assertAsksOnlyFor("Do I have more pain in the morning?", MetricId.POOP_RATING_AVERAGES, Symptom.PAIN)
        // Here the entries are asked for as well.
        assertEquals(
            listOf(MetricId.POOP_SYMPTOM_COUNTS, MetricId.POOP_ENTRY_COUNT, MetricId.POOP_ACTIVE_DAYS),
            (routeInPoopSchedule("How many poops did I have last week, and was there blood?", allowCrossApp = false) as RouterDecision.Query).query.metrics,
        )
        assertEquals(emptySet<Symptom>(), DeterministicQueryRouter.route("How often did I go last week?", TODAY, AppSource.POOP_SCHEDULE).symptoms)
    }

    @Test
    fun testSymptomsNextToSmokingAreAboutBothApps() {
        for (question in listOf("Do I have more pain when I smoke?", "Did I strain more on days when I used cannabis?")) {
            assertEquals(question, CHOOSE_SOURCE, routeInPoopSchedule(question, allowCrossApp = false))
            val query = queryInPoopSchedule(question)
            assertEquals(question, listOf(AppSource.CANNSHEET, AppSource.POOP_SCHEDULE), query.sources)
            assertTrue(question, MetricId.POOP_RATING_AVERAGES in query.metrics)
        }
        // A strain that is smoked is not a symptom, and Cannsheet has none.
        for (question in listOf("Which strain did I use most?", "Compare this strain to strain B", "How much of each strain did I use?")) {
            val routed = DeterministicQueryRouter.route(question, TODAY, AppSource.POOP_SCHEDULE)
            assertEquals(question, listOf(AppSource.CANNSHEET), (routed.decision as RouterDecision.Query).query.sources)
            assertEquals(question, emptySet<Symptom>(), routed.symptoms)
        }
        assertEquals(emptySet<Symptom>(), DeterministicQueryRouter.route("Did I use more when I had pain?", TODAY, AppSource.CANNSHEET).symptoms)
    }

    @Test
    fun testSmokingIsCountedNextToSpending() {
        val metrics = (DeterministicQueryRouter.route("How did my smoking and spending change this month?", TODAY).decision as RouterDecision.Query).query.metrics

        assertTrue(metrics.containsAll(listOf(MetricId.CANNSHEET_RECORDED_SPEND, MetricId.CANNSHEET_CONSUMPTION_COUNT)))
    }

    @Test
    fun testComparingTwoAppsDoesNotCompareTwoPeriods() {
        fun compares(question: String) =
            DeterministicQueryRouter.route(question, TODAY, AppSource.POOP_SCHEDULE, allowCrossApp = true).comparison != null

        assertFalse(compares("Compare my cannabis and bowel habits this month"))
        assertFalse(compares("How do my smoking and my bowel movements compare this month?"))
        assertTrue(compares("Compare my smoking and my bowel movements yesterday with the day before"))
        assertTrue(compares("Compare my cannabis and bowel habits this month with last month"))
        assertTrue(compares("Did my smoking and my bowel movements go up this month?"))
    }

    @Test
    fun testYesterdayIsTheDateBeforeToday() {
        val yesterday = QueryPeriod.ExplicitDates("2026-12-21", "2026-12-21")
        assertEquals(yesterday, periodOf("How many times did I go yesterday?"))
        assertEquals(yesterday, periodOf("What was yesterday's average duration?"))
        // Naming both days still means a period that runs up to today.
        assertEquals(QueryPeriod.LastDays(1), periodOf("Compare today with yesterday"))
    }

    @Test
    fun testNeverIsNotAllTime() {
        assertEquals(QueryPeriod.LastDays(1), periodOf("How many times did I go today? I never keep track."))
        assertEquals(THIS_WEEK, periodOf("Which days did I never go this week?"))
    }

    @Test
    fun testEveryIsNotAllTime() {
        assertEquals(THIS_WEEK, periodOf("Did I go every day this week?"))
    }

    @Test
    fun testHoweverIsNotAllTime() {
        assertEquals(THIS_WEEK, periodOf("I was away this week; however, how many times did I go?"))
    }

    @Test
    fun testOnlyTheWordEverMeansAllTime() {
        assertEquals(QueryPeriod.AllTime, periodOf("Have I ever gone five times in a day?"))
        assertEquals(QueryPeriod.LastDays(30), periodOf("Have I gone every day?"))
    }

    private fun assertAsksOnlyFor(question: String, metric: MetricId, symptom: Symptom) {
        val routed = DeterministicQueryRouter.route(question, TODAY, AppSource.POOP_SCHEDULE)
        val query = (routed.decision as RouterDecision.Query).query
        assertEquals(question, listOf(AppSource.POOP_SCHEDULE), query.sources)
        assertEquals(question, listOf(metric), query.metrics)
        assertEquals(question, setOf(symptom), routed.symptoms)
    }

    private fun routeInPoopSchedule(question: String, allowCrossApp: Boolean): RouterDecision =
        DeterministicQueryRouter.route(question, TODAY, AppSource.POOP_SCHEDULE, allowCrossApp).decision

    private fun queryInPoopSchedule(question: String): AggregateQuery =
        (routeInPoopSchedule(question, allowCrossApp = true) as RouterDecision.Query).query

    private fun periodOf(question: String): QueryPeriod {
        val decision = DeterministicQueryRouter.route(
            question = question,
            today = TODAY,
            defaultSource = AppSource.POOP_SCHEDULE,
        ).decision
        return (decision as RouterDecision.Query).query.period
    }

    private companion object {
        val TODAY: LocalDate = LocalDate.parse("2026-12-22")
        val THIS_WEEK = QueryPeriod.ExplicitDates("2026-12-21", "2026-12-22")
        val CHOOSE_SOURCE = RouterDecision.Clarify(ClarificationId.CHOOSE_SOURCE)
    }
}
