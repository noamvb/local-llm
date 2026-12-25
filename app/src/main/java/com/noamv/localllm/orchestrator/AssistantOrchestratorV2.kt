package com.noamv.localllm.orchestrator

import com.noamv.localllm.contract.InsightRequest
import com.noamv.localllm.contract.InsightTask
import com.noamv.localllm.contract.Period
import com.noamv.localllm.contract.v2.AggregateQuery
import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.AssistantContractV2
import com.noamv.localllm.contract.v2.AssistantEvent
import com.noamv.localllm.contract.v2.AssistantEventType
import com.noamv.localllm.contract.v2.AssistantTerminalResult
import com.noamv.localllm.contract.v2.AssistantTerminalStatus
import com.noamv.localllm.contract.v2.AssistantTurnRequest
import com.noamv.localllm.contract.v2.FactEvidence
import com.noamv.localllm.contract.v2.HistoryQuery
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.ProviderFactsResult
import com.noamv.localllm.contract.v2.QueryFilter
import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.contract.v2.RouterDecision
import com.noamv.localllm.engine.GenerationOutputPolicy
import com.noamv.localllm.engine.LlmEngine
import com.noamv.localllm.engine.ModelResidencyCoordinator
import com.noamv.localllm.history.AssistantHistoryRepository
import com.noamv.localllm.privacy.AssistantAccessPolicy
import com.noamv.localllm.router.ComparedPeriods
import com.noamv.localllm.router.DeterministicQueryRouter
import com.noamv.localllm.router.RoutedQuestion
import com.noamv.localllm.router.Symptom
import com.noamv.localllm.validation.SentenceCitationValidator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

internal class AssistantOrchestratorV2(
    private val engine: LlmEngine,
    private val historyRepository: AssistantHistoryRepository,
    private val accessPolicy: AssistantAccessPolicy,
    private val residencyCoordinator: ModelResidencyCoordinator,
    private val factProviderQuery: suspend (AppSource, AggregateQuery) -> ProviderFactsResult,
    // Read for every turn, because the phone can change time zone while this process lives.
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {

    suspend fun executeTurn(
        request: AssistantTurnRequest,
        onEvent: suspend (AssistantEvent) -> Unit,
    ): AssistantTerminalResult {
        // 1. Access policy check
        if (!accessPolicy.isClientAccessAllowed(request.initiatingClient)) {
            val result = AssistantTerminalResult(
                status = AssistantTerminalStatus.ERROR,
                finalOrEscapedText = "Access disabled by LocalLLM host owner.",
                validationIssues = listOf("Client package not permitted by host privacy policy"),
            )
            onEvent(AssistantEvent(AssistantEventType.FAILURE, detail = "Access disabled"))
            return result
        }

        // 2. Routing
        onEvent(AssistantEvent(AssistantEventType.ROUTING, stage = "Determining query intent"))
        val today = now().toLocalDate()
        val routed = if (request.fixedQuery != null) {
            RoutedQuestion(RouterDecision.Query(request.fixedQuery))
        } else {
            DeterministicQueryRouter.route(
                question = request.question,
                today = today,
                defaultSource = request.defaultSource,
                allowCrossApp = request.allowCrossApp,
                maxSourcesAllowed = request.maxSourcesAllowed,
            )
        }

        return when (val decision = routed.decision) {
            is RouterDecision.Clarify -> {
                onEvent(
                    AssistantEvent(
                        eventType = AssistantEventType.CLARIFICATION_REQUIRED,
                        stage = decision.clarificationId.name,
                    ),
                )
                val clarifyResult = AssistantTerminalResult(
                    status = AssistantTerminalStatus.UNSUPPORTED,
                    finalOrEscapedText = "Clarification required: ${decision.clarificationId.name}",
                    limitations = listOf(decision.clarificationId.name),
                )
                val historyId = historyRepository.recordTurn(
                    threadId = request.threadId,
                    turnId = request.requestId,
                    initiatingClient = request.initiatingClient,
                    question = request.question,
                    result = clarifyResult,
                    citedFacts = emptyList(),
                    sources = listOf(request.defaultSource),
                    period = null,
                    asOfTime = System.currentTimeMillis(),
                    modelVersion = null,
                )
                clarifyResult.copy(historyId = historyId)
            }

            is RouterDecision.Unsupported -> {
                onEvent(
                    AssistantEvent(
                        eventType = AssistantEventType.FAILURE,
                        stage = decision.limitationId.name,
                    ),
                )
                val unsupportedResult = AssistantTerminalResult(
                    status = AssistantTerminalStatus.UNSUPPORTED,
                    finalOrEscapedText = "Request unsupported: ${decision.limitationId.name}",
                    limitations = listOf(decision.limitationId.name),
                )
                val historyId = historyRepository.recordTurn(
                    threadId = request.threadId,
                    turnId = request.requestId,
                    initiatingClient = request.initiatingClient,
                    question = request.question,
                    result = unsupportedResult,
                    citedFacts = emptyList(),
                    sources = listOf(request.defaultSource),
                    period = null,
                    asOfTime = System.currentTimeMillis(),
                    modelVersion = null,
                )
                unsupportedResult.copy(historyId = historyId)
            }

            is RouterDecision.Query -> {
                val query = decision.query
                val period = coveredPeriod(query)
                onEvent(
                    AssistantEvent(
                        eventType = AssistantEventType.PROVIDER_STATUS,
                        stage = "Querying data providers",
                    ),
                )
                if (routed.comparison != null) {
                    return answerComparison(request, query, routed.comparison, routed.symptoms, onEvent)
                }

                val (allFacts, allWarnings, latestAsOfTime, unread) = askProviders(query, routed.symptoms)

                // If no facts returned
                if (allFacts.isEmpty()) {
                    val noFactsResult = noFactsResult(allWarnings, unread)
                    val historyId = historyRepository.recordTurn(
                        threadId = request.threadId,
                        turnId = request.requestId,
                        initiatingClient = request.initiatingClient,
                        question = request.question,
                        result = noFactsResult,
                        citedFacts = emptyList(),
                        sources = query.sources,
                        period = period?.toString(),
                        asOfTime = latestAsOfTime,
                        modelVersion = null,
                    )
                    return noFactsResult.copy(historyId = historyId)
                }

                // Read conversation history if thread has prior turns
                val priorHistoryPage = historyRepository.getHistoryPage(
                    HistoryQuery(threadId = request.threadId),
                    clientFilter = request.initiatingClient,
                )
                val priorTurns = priorHistoryPage.turns.filter { it.status == AssistantTerminalStatus.VALIDATED }

                // Build Prompt & Warm Model
                onEvent(AssistantEvent(AssistantEventType.MODEL_LOADING, stage = "Warming model"))
                val currentRoles = if (engine.status.value.modelDownloaded) setOf(com.noamv.localllm.transfer.ModelRole.WRITER) else emptySet()
                if (residencyCoordinator.shouldUnloadOtherRoles(com.noamv.localllm.transfer.ModelRole.WRITER, currentRoles)) {
                    engine.unload()
                }
                engine.prepare { _, _ -> }

                val writerPrompt = buildWriterPrompt(request.question, allFacts, priorTurns, allWarnings)

                // Generate and stream drafts
                val rawOutput = StringBuilder()
                val legacyRequest = InsightRequest(
                    clientId = request.initiatingClient,
                    task = InsightTask.PERIOD_SUMMARY,
                    subject = writerPrompt,
                    period = periodLabel(period)?.let { Period(label = it, start = null, end = null) },
                    facts = allFacts.map { fact ->
                        com.noamv.localllm.contract.Fact(
                            label = fact.displayLabel,
                            value = fact.valueWithTimeUnit(),
                            note = fact.qualifier,
                        )
                    },
                    stream = true,
                )

                engine.generate(legacyRequest).collect { chunk ->
                    rawOutput.append(chunk)
                    onEvent(
                        AssistantEvent(
                            eventType = AssistantEventType.DRAFT,
                            draftText = chunk,
                        ),
                    )
                }

                val generatedText = rawOutput.toString().trim()

                // Validate output length limits without throwing
                val lengthValidatedText = try {
                    GenerationOutputPolicy.validatedTerminalText(legacyRequest, generatedText)
                } catch (_: Throwable) {
                    null
                }

                if (lengthValidatedText == null) {
                    val overlongResult = AssistantTerminalResult(
                        status = AssistantTerminalStatus.FAILED_VALIDATION,
                        finalOrEscapedText = SentenceCitationValidator.escapeForSafety(generatedText),
                        validationIssues = listOf("Generated output violated terminal length policy"),
                        limitations = allWarnings.distinct(),
                    )
                    val historyId = historyRepository.recordTurn(
                        threadId = request.threadId,
                        turnId = request.requestId,
                        initiatingClient = request.initiatingClient,
                        question = request.question,
                        result = overlongResult,
                        citedFacts = emptyList(),
                        sources = query.sources,
                        period = period?.toString(),
                        asOfTime = latestAsOfTime,
                        modelVersion = "gemma-4-E2B-it",
                    )
                    onEvent(AssistantEvent(AssistantEventType.FAILURE, stage = "Terminal length limit exceeded"))
                    return overlongResult.copy(historyId = historyId)
                }

                // Validate citations and groundedness
                val validationResult = SentenceCitationValidator.validate(
                    generatedText = lengthValidatedText,
                    facts = allFacts,
                    period = period,
                ).let { res ->
                    if (allWarnings.isNotEmpty()) {
                        res.copy(limitations = (res.limitations + allWarnings).distinct())
                    } else {
                        res
                    }
                }

                // Filter cited facts to only those cited in the validated output
                val citedFactIdSet = validationResult.citations.flatMap { it.citedFactIds }.toSet()
                val persistedCitedFacts = if (validationResult.status == AssistantTerminalStatus.VALIDATED) {
                    allFacts.filter { it.factId in citedFactIdSet }
                } else {
                    emptyList()
                }

                // Record turn in history repository atomically
                val historyId = historyRepository.recordTurn(
                    threadId = request.threadId,
                    turnId = request.requestId,
                    initiatingClient = request.initiatingClient,
                    question = request.question,
                    result = validationResult,
                    citedFacts = persistedCitedFacts,
                    sources = query.sources,
                    period = period?.toString(),
                    asOfTime = latestAsOfTime,
                    modelVersion = "gemma-4-E2B-it",
                )

                onEvent(AssistantEvent(AssistantEventType.COMPLETE))
                validationResult.copy(historyId = historyId)
            }
        }
    }

    /** [unread] holds the apps that gave no answer, which is not the same as having no records. */
    private data class ProviderAnswers(
        val facts: List<FactEvidence>,
        val warnings: List<String>,
        val asOfTime: Long,
        val unread: List<AppSource>,
    )

    private suspend fun askProviders(query: AggregateQuery): ProviderAnswers {
        val askedAt = System.currentTimeMillis()
        val (allowed, blocked) = query.sources.partition { accessPolicy.isSourceQueryAllowed(it.name) }
        val results = allowed.map { factProviderQuery(it, query) }
        val failed = allowed.zip(results)
            .filter { (_, result) -> result.revision in FactProviderClient.FAILED_READ_REVISIONS }
            .map { (source, _) -> source }
        return ProviderAnswers(
            facts = results.flatMap { it.facts },
            warnings = results.flatMap { it.warnings },
            asOfTime = results.maxOfOrNull { it.asOfTime }?.coerceAtLeast(askedAt) ?: askedAt,
            unread = blocked + failed,
        )
    }

    /** If the question asks for [symptoms], Poop Schedule's facts about others are left out. */
    private suspend fun askProviders(query: AggregateQuery, symptoms: Set<Symptom>): ProviderAnswers {
        val answers = askProviders(query)
        val facts = Symptom.select(answers.facts, symptoms)
        val counts = symptoms.filter { facts.any(it::isIn) }.mapNotNull { entriesWith(it, query) }
        return answers.copy(facts = counts + facts)
    }

    /** An average rating does not say how often there was any pain. With a filter, Poop Schedule counts those entries. */
    private suspend fun entriesWith(symptom: Symptom, query: AggregateQuery): FactEvidence? {
        val filter = QueryFilter(AppSource.POOP_SCHEDULE, "poop.symptom", "EQUALS", symptom.filter ?: return null)
        val answers = askProviders(
            query.copy(sources = listOf(AppSource.POOP_SCHEDULE), metrics = listOf(MetricId.POOP_ENTRY_COUNT), filters = query.filters + filter),
        )
        // An app that does not know the filter says so, and counts all entries.
        if (answers.warnings.any { it.contains("filter", ignoreCase = true) }) return null
        return answers.facts.singleOrNull()?.let {
            it.copy(
                factId = "${it.factId}_${symptom.filter}",
                metricId = MetricId.POOP_SYMPTOM_COUNTS.wireName,
                displayLabel = "Entries with ${symptom.label}",
                denominator = null,
                qualifier = null,
            )
        }
    }

    private fun noFactsResult(warnings: List<String>, unread: List<AppSource>) = AssistantTerminalResult(
        status = AssistantTerminalStatus.PARTIAL_SOURCE,
        finalOrEscapedText = if (unread.isEmpty()) {
            "No data records found for the requested period."
        } else {
            "Could not read ${unread.distinct().joinToString(" and ") { appName(it) }}, so there is no answer."
        },
        limitations = warnings.distinct(),
    )

    private fun appName(source: AppSource): String = when (source) {
        AppSource.CANNSHEET -> "Cannsheet"
        AppSource.POOP_SCHEDULE -> "Poop Schedule"
        AppSource.UNKNOWN -> "the app"
    }

    /** Needs no model: a rule writes the answer from the counts of both periods. */
    private suspend fun answerComparison(
        request: AssistantTurnRequest,
        query: AggregateQuery,
        periods: ComparedPeriods,
        symptoms: Set<Symptom>,
        onEvent: suspend (AssistantEvent) -> Unit,
    ): AssistantTerminalResult {
        val comparison = PeriodComparison(request.question, query, periods, symptoms)
        val (first, second) = comparison.queries.map { askProviders(it, symptoms) }
        val warnings = first.warnings + second.warnings
        val unread = first.unread + second.unread
        // With one period unread, the rule would say that the period has no numbers.
        val answer = if (unread.isEmpty()) comparison.answer(first.facts, second.facts) else null
        val result = if (answer == null) {
            noFactsResult(warnings, unread)
        } else {
            AssistantTerminalResult(
                status = AssistantTerminalStatus.VALIDATED,
                finalOrEscapedText = answer.text,
                citations = answer.citations,
                limitations = warnings.distinct(),
            )
        }
        val historyId = historyRepository.recordTurn(
            threadId = request.threadId,
            turnId = request.requestId,
            initiatingClient = request.initiatingClient,
            question = request.question,
            result = result,
            citedFacts = answer?.facts.orEmpty(),
            sources = query.sources,
            // The apps read this text to show which days an answer covers.
            period = "${periods.first.period} vs ${periods.second.period}",
            asOfTime = second.asOfTime,
            modelVersion = null,
        )
        if (answer != null) onEvent(AssistantEvent(AssistantEventType.COMPLETE))
        return result.copy(historyId = historyId)
    }

    companion object {
        /**
         * The period an answer covers. The stash alone has none: Cannsheet counts it as it is now,
         * whatever time the question names. Given a period, the model writes a sentence about it, and
         * the answer check then rejects the answer, because no fact supports that sentence.
         */
        private fun coveredPeriod(query: AggregateQuery): QueryPeriod? =
            query.period.takeUnless { query.metrics.singleOrNull() == MetricId.CANNSHEET_INVENTORY_REMAINING }

        /**
         * How the prompt names the period. Dates are left to the question: the model repeats them, and
         * the answer check then rejects the answer, because no fact carries them.
         */
        private fun periodLabel(period: QueryPeriod?): String? =
            period?.takeUnless { it is QueryPeriod.ExplicitDates }?.toString()

        fun buildWriterPrompt(
            question: String,
            facts: List<FactEvidence>,
            priorTurns: List<com.noamv.localllm.contract.v2.HistoryTurnRecord>,
            warnings: List<String> = emptyList(),
        ): String {
            val sb = StringBuilder()
            if (priorTurns.isNotEmpty()) {
                sb.append("Previous Conversation Context:\n")
                priorTurns.takeLast(3).forEach { turn ->
                    sb.append("User: ").append(turn.question).append("\n")
                    if (turn.citedFacts.isNotEmpty()) {
                        sb.append("Prior verified facts cited: ")
                            .append(turn.citedFacts.joinToString(", ") { "${it.displayLabel}: ${it.valueWithTimeUnit()}" })
                            .append("\n")
                    }
                }
                sb.append("\n")
            }
            if (warnings.isNotEmpty()) {
                sb.append("Data Source Warnings:\n")
                warnings.forEach { sb.append("- ").append(it).append("\n") }
                sb.append("\n")
            }
            sb.append("Current Question: ").append(question).append("\n\n")
            sb.append("Available Grounded Facts:\n")
            facts.forEach { fact ->
                sb.append("- [").append(fact.factId).append("] ")
                    .append(fact.displayLabel).append(": ").append(fact.valueWithTimeUnit())
                if (fact.qualifier != null) sb.append(" (").append(fact.qualifier).append(")")
                sb.append("\n")
            }
            return sb.toString()
        }
    }
}
