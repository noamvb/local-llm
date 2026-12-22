package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.ClarificationId
import com.noamv.localllm.contract.v2.LimitationId
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.RouterDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Which days a question is answered for. Unless a test says otherwise, it is asked on Tuesday 22 December 2026. */
class QuestionPeriodTest {

    @Test
    fun testCalendarWeeks() = assertPeriods(
        "How many times did I go last week?" to dates("2026-12-14", "2026-12-20"),
        "What was last week's count?" to dates("2026-12-14", "2026-12-20"),
        "How often did I go during the previous week?" to dates("2026-12-14", "2026-12-20"),
        "How often did I go in the last full week?" to dates("2026-12-14", "2026-12-20"),
        "What was the average time between entries last week?" to dates("2026-12-14", "2026-12-20"),
        "How many times a day did I go last week?" to dates("2026-12-14", "2026-12-20"),
        "How many times have I gone this week?" to dates("2026-12-21", "2026-12-22"),
        "How often did I go the week before last?" to dates("2026-12-07", "2026-12-13"),
        "How often did I go two weeks ago?" to dates("2026-12-07", "2026-12-13"),
        "How often did I go last week and this week?" to dates("2026-12-14", "2026-12-22"),
    )

    @Test
    fun testCalendarMonthsQuartersAndYears() = assertPeriods(
        "How much did I spend last month?" to dates("2026-11-01", "2026-11-30"),
        "How much did I spend this month?" to dates("2026-12-01", "2026-12-22"),
        "How often did I go the month before last?" to dates("2026-10-01", "2026-10-31"),
        "How much did I spend last quarter?" to dates("2026-07-01", "2026-09-30"),
        "How many times did I go last year?" to dates("2025-01-01", "2025-12-31"),
        "How much have I spent this year?" to dates("2026-01-01", "2026-12-22"),
        "What is my year-to-date spend?" to dates("2026-01-01", "2026-12-22"),
        "How much have I spent all year?" to dates("2026-01-01", "2026-12-22"),
        "How much did I spend in 2025?" to dates("2025-01-01", "2025-12-31"),
        "How much did I spend in 2025 and 2026?" to dates("2025-01-01", "2026-12-22"),
    )

    @Test
    fun testCountedBackFromToday() = assertPeriods(
        "How many times have I gone in the last week?" to QueryPeriod.LastDays(7),
        "How often did I go in the last two weeks?" to QueryPeriod.LastDays(14),
        "avg gap past 2 wks" to QueryPeriod.LastDays(14),
        "How often did I go in the last couple of weeks?" to QueryPeriod.LastDays(14),
        "How often did I go in the past few days?" to QueryPeriod.LastDays(3),
        "How often in the last twenty-five days?" to QueryPeriod.LastDays(25),
        "How often in the last week or two?" to QueryPeriod.LastDays(14),
        "How often in the last 14d?" to QueryPeriod.LastDays(14),
        "How much did I spend in the last 6 months?" to QueryPeriod.LastDays(180),
        "How much did I spend in the last 12 months?" to QueryPeriod.LastDays(365),
        "How much did I spend in the past year?" to QueryPeriod.LastDays(365),
        "How often did I go in the last 48 hours?" to QueryPeriod.LastDays(2),
        "How was my week?" to QueryPeriod.LastDays(7),
    )

    @Test
    fun testMonthNamesMeanTheMostRecentOne() = assertPeriods(
        "How many times did I go in November?" to dates("2026-11-01", "2026-11-30"),
        "November spending?" to dates("2026-11-01", "2026-11-30"),
        "How many type 4 November entries?" to dates("2026-11-01", "2026-11-30"),
        "What was my last purchase in November?" to dates("2026-11-01", "2026-11-30"),
        "How many times did I go in December?" to dates("2026-12-01", "2026-12-22"),
        "How many times did I go last December?" to dates("2025-12-01", "2025-12-31"),
        "How many times did I go in November last year?" to dates("2025-11-01", "2025-11-30"),
        "How many times did I go last year in November?" to dates("2025-11-01", "2025-11-30"),
        "How many times did I go in November 2025?" to dates("2025-11-01", "2025-11-30"),
        "How often did I go in May?" to dates("2026-05-01", "2026-05-31"),
        "How much did I spend in March and April?" to dates("2026-03-01", "2026-04-30"),
        "How much did I spend in November and December last year?" to dates("2025-11-01", "2025-12-31"),
    )

    @Test
    fun testDaysMeanTheMostRecentOne() = assertPeriods(
        "How many times did I go on Friday?" to date("2026-12-18"),
        "How many times did I go last Friday?" to date("2026-12-18"),
        "How many times did I go Friday?" to date("2026-12-18"),
        "How many times did I smoke on Saturday night?" to date("2026-12-19"),
        "How many times did I go on Tuesday?" to date("2026-12-15"),
        "How many times did I go on Monday last week?" to date("2026-12-14"),
        "What was last week's Monday like?" to date("2026-12-14"),
        "How many times did I go last weekend?" to dates("2026-12-19", "2026-12-20"),
        "How many entries did I have on December 5th?" to date("2026-12-05"),
        "How many entries did I have on the 5th of December?" to date("2026-12-05"),
        "How many entries did I have on December 24?" to date("2025-12-24"),
        "How many entries did I have on Friday, December 18th?" to date("2026-12-18"),
        "How many times did I go on the 15th?" to date("2026-12-15"),
        "How many times did I go on the 30th?" to date("2026-11-30"),
        "How many times did I go on the 5th of last month?" to date("2026-11-05"),
        "How many times did I go on the 14th and 15th?" to dates("2026-12-14", "2026-12-15"),
        "How many times did I go three days ago?" to date("2026-12-19"),
        "How many times did I vape last night?" to date("2026-12-21"),
        "How many consumption logs were recorded on 2026-08-01?" to date("2026-08-01"),
    )

    @Test
    fun testSinceRunsUpToToday() = assertPeriods(
        "How many times have I gone since Monday?" to dates("2026-12-21", "2026-12-22"),
        "How many times have I gone since Tuesday?" to dates("2026-12-15", "2026-12-22"),
        "How many times have I gone since last week?" to dates("2026-12-14", "2026-12-22"),
        "How many times have I gone since November?" to dates("2026-11-01", "2026-12-22"),
        "How many times have I gone since December 5th?" to dates("2026-12-05", "2026-12-22"),
        "How many times have I gone since the 1st?" to dates("2026-12-01", "2026-12-22"),
        "How many times have I gone since the start of the year?" to dates("2026-01-01", "2026-12-22"),
        "How many times did I go from Monday onwards?" to dates("2026-12-21", "2026-12-22"),
        "How much did I spend from November to date?" to dates("2026-11-01", "2026-12-22"),
    )

    @Test
    fun testRanges() = assertPeriods(
        "How many times did I go from December 1st to December 15th?" to dates("2026-12-01", "2026-12-15"),
        "How many times did I go between December 1 and 15?" to dates("2026-12-01", "2026-12-15"),
        "How many times did I go from the 1st to the 15th of December?" to dates("2026-12-01", "2026-12-15"),
        "How much did I spend between October 1st and November 15th?" to dates("2026-10-01", "2026-11-15"),
        "How much did I spend from October to December?" to dates("2026-10-01", "2026-12-22"),
        "How much did I spend from December to February?" to dates("2025-12-01", "2026-02-28"),
        "How many times did I go from the 10th-15th?" to dates("2026-12-10", "2026-12-15"),
        "How many times did I go from Monday to Friday?" to dates("2026-12-14", "2026-12-18"),
        "How often did I go between Monday and Wednesday?" to dates("2026-12-14", "2026-12-16"),
        "How often did I go Monday through Friday two weeks ago?" to dates("2026-12-07", "2026-12-11"),
        "How many times did I go from Monday until today?" to dates("2026-12-21", "2026-12-22"),
        "Count entries from 2026-07-01 through 2026-07-14." to dates("2026-07-01", "2026-07-14"),
    )

    @Test
    fun testAComparisonIsAnsweredForThePeriodItNamesFirst() = assertPeriods(
        "Did I go more this week than last week?" to dates("2026-12-21", "2026-12-22"),
        "How does this week compare to last week?" to dates("2026-12-21", "2026-12-22"),
        "How often did I go last week compared to other weeks?" to dates("2026-12-14", "2026-12-20"),
        "What is the difference between last week and this week?" to dates("2026-12-14", "2026-12-20"),
        "Compare November 1 to 15 with November 16 to 30" to dates("2026-11-01", "2026-11-15"),
        "How does November 1 to 15 compare to November 16 to 30?" to dates("2026-11-01", "2026-11-15"),
        "Compare March with April" to dates("2026-03-01", "2026-03-31"),
        "Did I spend more in October or November?" to dates("2026-10-01", "2026-10-31"),
    )

    @Test
    fun testANamedPeriodCountsMoreThanEver() = assertPeriods(
        "Have I ever gone five times a day in November?" to dates("2026-11-01", "2026-11-30"),
        "What was my overall spend last month?" to dates("2026-11-01", "2026-11-30"),
        "Have I ever spent more than last month?" to QueryPeriod.AllTime,
        "Have I ever gone as often as in November?" to QueryPeriod.AllTime,
        "How many purchases are recorded in all of my Cannsheet history?" to QueryPeriod.AllTime,
        "How many times have I gone since I started tracking?" to QueryPeriod.AllTime,
    )

    @Test
    fun testOtherDaysOfAsking() {
        assertPeriods(
            "How many times did I go last weekend?" to dates("2026-12-12", "2026-12-13"),
            "How many times did I go this weekend?" to dates("2026-12-19", "2026-12-20"),
            "How many times did I go last week?" to dates("2026-12-07", "2026-12-13"),
            "How many times did I go on Sunday?" to date("2026-12-13"),
            today = LocalDate.of(2026, 12, 20),
        )
        assertPeriods(
            "How much did I spend last month?" to dates("2026-12-01", "2026-12-31"),
            "How much did I spend last year?" to dates("2026-01-01", "2026-12-31"),
            "How much have I spent this year?" to QueryPeriod.LastDays(1),
            "How often did I go this week?" to dates("2026-12-28", "2027-01-01"),
            "How often did I go in November?" to dates("2026-11-01", "2026-11-30"),
            today = LocalDate.of(2027, 1, 1),
        )
        assertPeriods(
            "How much did I spend this month?" to dates("2028-02-01", "2028-02-29"),
            "How much did I spend last month?" to dates("2028-01-01", "2028-01-31"),
            today = LocalDate.of(2028, 2, 29),
        )
    }

    /** A guess would be answered for the wrong days, and Cannsheet does not show which days those are. */
    @Test
    fun testAnUnclearPeriodIsAskedBack() = assertDecisions(
        RouterDecision.Clarify(ClarificationId.CHOOSE_DATE),
        "Show my consumption count from last spring.",
        "How often did I go in the last several weeks?",
        "How often did I go in the last week and a half?",
        "How often did I go in the last 12 hours?",
        "How often did I go before November?",
        "How often did I go in early November?",
        "How often did I go in the first week of November?",
        "How often did I go in the last few days of November?",
        "How often did I go in the last week of the year?",
        "How often did I go this time last year?",
        "How often did I go in the week of December 7th?",
        "How often did I go in October and December?",
        "How often did I go the last two Fridays?",
        "How often have I gone since Christmas?",
        "How long has it been since I last went?",
        "How much did I spend on Black Friday?",
        "How many on 12/05/2026?",
        "Count entries on 2026-02-30.",
        "Show active days for the last 999999999999 days.",
    )

    /** The stash is counted as it is now, so its answer has no period. */
    @Test
    fun testOnlyTheStashAloneNeedsNoClearPeriod() {
        val stash = "How much is left in my stash since Christmas?"
        assertTrue(DeterministicQueryRouter.route(stash, TODAY, AppSource.CANNSHEET) is RouterDecision.Query)
        assertEquals(
            RouterDecision.Clarify(ClarificationId.CHOOSE_DATE),
            DeterministicQueryRouter.route("How much have I spent since Christmas, and what is left in my stash?", TODAY, AppSource.CANNSHEET),
        )
    }

    @Test
    fun testTheFutureIsNotAnswered() = assertDecisions(
        RouterDecision.Unsupported(LimitationId.PROJECTION_UNAVAILABLE),
        "How often will I go tomorrow?",
        "How much will I spend next month?",
        "How much will I spend in the next 30 days?",
        "How often will I go next Friday?",
        "How much will I spend in 2027?",
    )

    /** These pass on the old code too. They keep the new rules from finding a period where there is none. */
    @Test
    fun testQuestionsWithoutAPeriodAreAnsweredForThirtyDays() = assertPeriods(
        *listOf(
            "Which day of the week do I go most?",
            "Do I go more on Fridays?",
            "Do I go more on Friday or Saturday?",
            "Do I go more on the weekend?",
            "How many times do I usually go on Sunday?",
            "Is this the 3rd time I have gone?",
            "May I see how often I go?",
            "How many entries may I have missed?",
            "When was the last time I went?",
            "When was the last day I smoked?",
            "When was the last day without an entry?",
            "How long were my last 5 recorded visits?",
            "How often have I gone until now?",
            "What is the average time between entries?",
            "Have I spent more than 2050 dollars?",
            "How much did I pay for 1/8 ounce?",
            "How much did I spend on May Flower?",
        ).map { it to QueryPeriod.LastDays(30) }.toTypedArray(),
    )

    private fun dates(first: String, last: String) = QueryPeriod.ExplicitDates(first, last)

    private fun date(date: String) = dates(date, date)

    private fun assertPeriods(vararg expected: Pair<String, QueryPeriod>, today: LocalDate = TODAY) =
        assertEquals(expected.toMap(), expected.associate { (question, _) -> question to periodOf(question, today) })

    private fun periodOf(question: String, today: LocalDate): Any =
        decide(question, today).let { (it as? RouterDecision.Query)?.query?.period ?: it }

    private fun assertDecisions(expected: RouterDecision, vararg questions: String) =
        assertEquals(questions.associateWith { expected }, questions.associateWith { decide(it, TODAY) })

    private fun decide(question: String, today: LocalDate) =
        DeterministicQueryRouter.route(question, today, defaultSource = AppSource.POOP_SCHEDULE)

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 12, 22)
    }
}
