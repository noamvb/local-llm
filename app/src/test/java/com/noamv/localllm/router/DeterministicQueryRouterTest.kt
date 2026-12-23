package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.LimitationId
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.QueryComparison
import com.noamv.localllm.contract.v2.QueryGrouping
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.QueryResultMode
import com.noamv.localllm.contract.v2.RouterDecision
import org.junit.Assert.assertEquals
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
        assertEquals(com.noamv.localllm.contract.v2.ClarificationId.CHOOSE_SOURCE, (decision as RouterDecision.Clarify).clarificationId)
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
    }
}
