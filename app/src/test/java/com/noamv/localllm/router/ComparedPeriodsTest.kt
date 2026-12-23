package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.QueryComparison
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.RouterDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Which two periods a question compares, and how an answer names them. The file explains its own format. */
class ComparedPeriodsTest {

    @Test
    fun testEveryQuestionInTheFileIsReadAsItSays() {
        val questions = readQuestions()

        assertTrue(questions.size > 250)
        assertEquals(questions.toReadableText { it.expected }, questions.toReadableText { read(it) })
    }

    @Test
    fun testTheQueryAsksAboutTheFirstPeriodAndSaysIfTheSecondIsTheOneBefore() {
        val thisWeek = QueryPeriod.ExplicitDates("2026-12-21", "2026-12-22")

        assertEquals(thisWeek to QueryComparison.NONE, periodAndComparison("Did I go more than last week?"))
        assertEquals(thisWeek to QueryComparison.PREVIOUS_EQUAL_PERIOD, periodAndComparison("Did I go more this week?"))
        assertEquals(thisWeek to QueryComparison.NONE, periodAndComparison("How many times did I go this week?"))
        assertEquals(QueryPeriod.LastDays(30) to QueryComparison.PREVIOUS_EQUAL_PERIOD, periodAndComparison("Am I going more often?"))
    }

    private class Question(val day: String, val text: String, val expected: String)

    private fun readQuestions(): List<Question> =
        checkNotNull(javaClass.getResourceAsStream("/compared-periods.tsv")).bufferedReader().useLines { lines ->
            lines.filterNot { it.startsWith("#") || it.isBlank() }.map { line ->
                val parts = line.split("\t")
                Question(day = if (parts.size == 3) parts[0] else "2026-12-22", text = parts[parts.size - 2], expected = parts.last())
            }.toList()
        }

    private fun List<Question>.toReadableText(value: (Question) -> String): String =
        joinToString("\n") { "${it.day} ${it.text} -> ${value(it)}" }

    private fun read(question: Question): String {
        val routed = route(question.text, LocalDate.parse(question.day))
        return when (val decision = routed.decision) {
            is RouterDecision.Query -> routed.comparison?.let { "${it.first.text()} <> ${it.second.text()}" } ?: decision.query.period.text()
            is RouterDecision.Clarify -> "? ${decision.clarificationId}"
            is RouterDecision.Unsupported -> "! ${decision.limitationId}"
        }
    }

    private fun NamedPeriod.text() = "$phrase [${period.text()}]"

    private fun QueryPeriod.text() = when (this) {
        is QueryPeriod.LastDays -> "L$days"
        is QueryPeriod.ExplicitDates -> "${start.drop(2)}..${end.drop(2)}"
        QueryPeriod.AllTime -> "ALL"
    }

    private fun periodAndComparison(question: String): Pair<QueryPeriod, QueryComparison> {
        val query = (route(question).decision as RouterDecision.Query).query
        return query.period to query.comparison
    }

    private fun route(question: String, today: LocalDate = LocalDate.of(2026, 12, 22)) =
        DeterministicQueryRouter.route(question, today, defaultSource = AppSource.POOP_SCHEDULE, allowCrossApp = true)
}
