package com.noamv.localllm.orchestrator

import com.noamv.localllm.contract.EngineState
import com.noamv.localllm.contract.EngineStatus
import com.noamv.localllm.contract.InsightRequest
import com.noamv.localllm.contract.v2.*
import com.noamv.localllm.engine.EngineTimings
import com.noamv.localllm.engine.LlmEngine
import com.noamv.localllm.engine.ModelResidencyCoordinator
import com.noamv.localllm.engine.PromptBuilder
import com.noamv.localllm.engine.StructurePrompt
import com.noamv.localllm.history.AssistantHistoryRepository
import com.noamv.localllm.history.FakeAssistantHistoryDao
import com.noamv.localllm.privacy.AssistantAccessPolicy
import com.noamv.localllm.privacy.FakeDataStore
import com.noamv.localllm.transfer.ModelRole
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

class AssistantOrchestratorV2Test {

    private lateinit var historyRepository: AssistantHistoryRepository
    private lateinit var accessPolicy: AssistantAccessPolicy
    private lateinit var residencyCoordinator: ModelResidencyCoordinator
    private lateinit var fakeEngine: FakeOrchestratorEngine

    @Before
    fun setUp() {
        historyRepository = AssistantHistoryRepository(FakeAssistantHistoryDao())
        accessPolicy = AssistantAccessPolicy(FakeDataStore())
        residencyCoordinator = ModelResidencyCoordinator { 4_000_000_000L } // 4 GB RAM available
        fakeEngine = FakeOrchestratorEngine("You spent $120.50 across 12 purchases this month.")
    }

    @Test
    fun testAccessPolicyBlockedRejectsTurn() = runTest {
        accessPolicy.setMasterEnabled(false)

        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ -> ProviderFactsResult(sourceApp = AppSource.CANNSHEET, revision = "r1", asOfTime = 1000L, timezone = "UTC") },
        )

        val request = AssistantTurnRequest(
            requestId = "req-blocked",
            threadId = "thread-1",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend?",
            defaultSource = AppSource.CANNSHEET,
        )

        val events = mutableListOf<AssistantEvent>()
        val result = orchestrator.executeTurn(request) { events.add(it) }

        assertEquals(AssistantTerminalStatus.ERROR, result.status)
        assertTrue(result.validationIssues.any { it.contains("privacy") || it.contains("policy") })
        assertTrue(events.any { it.eventType == AssistantEventType.FAILURE })
    }

    @Test
    fun testUnsupportedWriteActionReturnsLimitationAndPersists() = runTest {
        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ -> ProviderFactsResult(sourceApp = AppSource.CANNSHEET, revision = "r1", asOfTime = 1000L, timezone = "UTC") },
        )

        val request = AssistantTurnRequest(
            requestId = "req-write",
            threadId = "thread-write",
            initiatingClient = "com.example.cannsheet",
            question = "Delete all my cannabis purchases",
            defaultSource = AppSource.CANNSHEET,
        )

        val events = mutableListOf<AssistantEvent>()
        val result = orchestrator.executeTurn(request) { events.add(it) }

        assertEquals(AssistantTerminalStatus.UNSUPPORTED, result.status)
        assertTrue(result.limitations.contains("READ_ONLY"))
        assertNotNull(result.historyId)
    }

    @Test
    fun testSuccessfulGroundedTurnFlow() = runTest {
        val facts = listOf(
            FactEvidence(
                factId = "f1",
                sourceApp = AppSource.CANNSHEET,
                sourceContractVersion = 2,
                metricId = "cannsheet.recorded_spend",
                displayLabel = "Spend",
                displayValue = "$120.50",
                timezone = "UTC",
                asOfTime = 2000L,
                sourceRevision = "rev-1",
            ),
            FactEvidence(
                factId = "f2",
                sourceApp = AppSource.CANNSHEET,
                sourceContractVersion = 2,
                metricId = "cannsheet.purchase_count",
                displayLabel = "Purchases",
                displayValue = "12",
                timezone = "UTC",
                asOfTime = 2000L,
                sourceRevision = "rev-1",
            ),
        )

        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ ->
                ProviderFactsResult(
                    sourceApp = AppSource.CANNSHEET,
                    facts = facts,
                    revision = "rev-1",
                    asOfTime = 2000L,
                    timezone = "UTC",
                )
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-valid",
            threadId = "thread-valid",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend this month?",
            defaultSource = AppSource.CANNSHEET,
        )

        val events = mutableListOf<AssistantEvent>()
        val result = orchestrator.executeTurn(request) { events.add(it) }

        assertEquals(AssistantTerminalStatus.VALIDATED, result.status)
        assertEquals("You spent $120.50 across 12 purchases this month.", result.finalOrEscapedText)
        assertNotNull(result.historyId)
        assertTrue(events.any { it.eventType == AssistantEventType.ROUTING })
        assertTrue(events.any { it.eventType == AssistantEventType.DRAFT })
        assertTrue(events.any { it.eventType == AssistantEventType.COMPLETE })
    }

    @Test
    fun testCrossAppDualSourceTurnFlow() = runTest {
        val crossEngine = FakeOrchestratorEngine("You spent $120.50 on cannabis and logged 14 bowel movements.")
        val cannsheetFacts = listOf(
            FactEvidence(
                factId = "f_can_1",
                sourceApp = AppSource.CANNSHEET,
                sourceContractVersion = 2,
                metricId = MetricId.CANNSHEET_RECORDED_SPEND.wireName,
                displayLabel = "Spend",
                displayValue = "$120.50",
                timezone = "UTC",
                asOfTime = 2000L,
                sourceRevision = "rev-can-1",
            ),
        )
        val poopFacts = listOf(
            FactEvidence(
                factId = "f_poop_1",
                sourceApp = AppSource.POOP_SCHEDULE,
                sourceContractVersion = 2,
                metricId = MetricId.POOP_ENTRY_COUNT.wireName,
                displayLabel = "Entries",
                displayValue = "14",
                timezone = "UTC",
                asOfTime = 2000L,
                sourceRevision = "rev-poop-1",
            ),
        )

        val orchestrator = AssistantOrchestratorV2(
            engine = crossEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { app, _ ->
                when (app) {
                    AppSource.CANNSHEET -> ProviderFactsResult(sourceApp = AppSource.CANNSHEET, facts = cannsheetFacts, revision = "rev-1", asOfTime = 2000L, timezone = "UTC")
                    AppSource.POOP_SCHEDULE -> ProviderFactsResult(sourceApp = AppSource.POOP_SCHEDULE, facts = poopFacts, revision = "rev-1", asOfTime = 2000L, timezone = "UTC")
                    else -> ProviderFactsResult(sourceApp = AppSource.UNKNOWN, revision = "rev-0", asOfTime = 0L, timezone = "UTC")
                }
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-cross",
            threadId = "thread-cross",
            initiatingClient = "com.example.cannsheet",
            question = "Summarize my spend and bowel movements this month",
            defaultSource = AppSource.CANNSHEET,
            maxSourcesAllowed = 2,
            allowCrossApp = true,
        )

        val events = mutableListOf<AssistantEvent>()
        val result = orchestrator.executeTurn(request) { events.add(it) }

        assertEquals(AssistantTerminalStatus.VALIDATED, result.status)
        assertNotNull(result.historyId)
        assertTrue(result.citations.isNotEmpty())
    }

    @Test
    fun testEmptyFactsReturnsPartialSourceStatus() = runTest {
        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { app, _ ->
                ProviderFactsResult(
                    sourceApp = app,
                    facts = emptyList(),
                    revision = "rev-1",
                    asOfTime = 2000L,
                    timezone = "UTC",
                )
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-empty",
            threadId = "thread-empty",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend this month?",
            defaultSource = AppSource.CANNSHEET,
        )

        val events = mutableListOf<AssistantEvent>()
        val result = orchestrator.executeTurn(request) { events.add(it) }

        assertEquals(AssistantTerminalStatus.PARTIAL_SOURCE, result.status)
        assertNotNull(result.historyId)
    }

    @Test
    fun testFailedValidationPersistsFailedOutputAndIssues() = runTest {
        val badEngine = FakeOrchestratorEngine("You spent $99999.00 across 500 purchases.")
        val facts = listOf(
            FactEvidence(
                factId = "f1",
                sourceApp = AppSource.CANNSHEET,
                sourceContractVersion = 2,
                metricId = "cannsheet.recorded_spend",
                displayLabel = "Spend",
                displayValue = "$120.50",
                timezone = "UTC",
                asOfTime = 2000L,
                sourceRevision = "rev-1",
            ),
        )

        val orchestrator = AssistantOrchestratorV2(
            engine = badEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ ->
                ProviderFactsResult(
                    sourceApp = AppSource.CANNSHEET,
                    facts = facts,
                    revision = "rev-1",
                    asOfTime = 2000L,
                    timezone = "UTC",
                )
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-bad",
            threadId = "thread-bad",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend?",
            defaultSource = AppSource.CANNSHEET,
        )

        val events = mutableListOf<AssistantEvent>()
        val result = orchestrator.executeTurn(request) { events.add(it) }

        assertEquals(AssistantTerminalStatus.FAILED_VALIDATION, result.status)
        assertTrue(result.finalOrEscapedText.startsWith("[UNVALIDATED GENERATION]:"))
        assertTrue(result.validationIssues.isNotEmpty())
        assertNotNull(result.historyId)
    }

    @Test
    fun testBuildWriterPromptIncludesPriorTurnsContext() {
        val priorFact = FactEvidence(
            factId = "f1",
            sourceApp = AppSource.CANNSHEET,
            sourceContractVersion = 2,
            metricId = "cannsheet.count",
            displayLabel = "Sessions",
            displayValue = "10",
            timezone = "UTC",
            asOfTime = 1000L,
            sourceRevision = "rev-1",
        )
        val priorTurns = listOf(
            HistoryTurnRecord(
                historyId = 1L,
                threadId = "t1",
                timestamp = 1000L,
                question = "How many times did I smoke?",
                status = AssistantTerminalStatus.VALIDATED,
                resultText = "You had 10 sessions.",
                citations = emptyList(),
                citedFacts = listOf(priorFact),
                sources = listOf(AppSource.CANNSHEET),
                period = null,
                asOfTime = 1000L,
                modelVersion = null,
            ),
        )
        val prompt = AssistantOrchestratorV2.buildWriterPrompt(
            question = "And what was my spend?",
            facts = listOf(
                FactEvidence(
                    factId = "f2",
                    sourceApp = AppSource.CANNSHEET,
                    sourceContractVersion = 2,
                    metricId = "cannsheet.spend",
                    displayLabel = "Spend",
                    displayValue = "$50",
                    timezone = "UTC",
                    asOfTime = 1000L,
                    sourceRevision = "rev-1",
                ),
            ),
            priorTurns = priorTurns,
            warnings = listOf("Warning: partial records"),
        )

        assertTrue(prompt.contains("Previous Conversation Context"))
        assertTrue(prompt.contains("How many times did I smoke?"))
        assertTrue(prompt.contains("Prior verified facts cited"))
        assertTrue(prompt.contains("Sessions: 10"))
        assertTrue(prompt.contains("Data Source Warnings"))
        assertTrue(prompt.contains("Warning: partial records"))
        assertTrue(prompt.contains("Current Question: And what was my spend?"))
    }

    @Test
    fun testOverlongOutputFailsValidation() = runTest {
        val longEngine = FakeOrchestratorEngine("Word ".repeat(500))
        val orchestrator = AssistantOrchestratorV2(
            engine = longEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ ->
                ProviderFactsResult(
                    sourceApp = AppSource.CANNSHEET,
                    facts = listOf(
                        FactEvidence(
                            factId = "f1",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.spend",
                            displayLabel = "Spend",
                            displayValue = "$50",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                    ),
                    revision = "r1",
                    asOfTime = 1000L,
                    timezone = "UTC",
                )
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-long",
            threadId = "thread-long",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend?",
            defaultSource = AppSource.CANNSHEET,
        )

        val result = orchestrator.executeTurn(request) {}
        assertEquals(AssistantTerminalStatus.FAILED_VALIDATION, result.status)
        assertTrue(result.validationIssues.any { it.contains("length") || it.contains("violated") })
    }

    @Test
    fun testProviderWarningsCollectedIntoLimitations() = runTest {
        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ ->
                ProviderFactsResult(
                    sourceApp = AppSource.CANNSHEET,
                    facts = listOf(
                        FactEvidence(
                            factId = "f1",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.recorded_spend",
                            displayLabel = "Spend",
                            displayValue = "$120.50",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                        FactEvidence(
                            factId = "f2",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.purchase_count",
                            displayLabel = "Purchases",
                            displayValue = "12",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                    ),
                    revision = "r1",
                    asOfTime = 1000L,
                    timezone = "UTC",
                    warnings = listOf("Poop Schedule provider timed out"),
                )
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-warn",
            threadId = "thread-warn",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend?",
            defaultSource = AppSource.CANNSHEET,
        )

        val result = orchestrator.executeTurn(request) {}
        assertTrue(result.limitations.contains("Poop Schedule provider timed out"))
    }

    @Test
    fun testPersistedCitedFactsContainsOnlyCitedFacts() = runTest {
        // Engine only mentions Spend ($120.50), not purchases
        val spendOnlyEngine = FakeOrchestratorEngine("You spent $120.50 this month.")
        val orchestrator = AssistantOrchestratorV2(
            engine = spendOnlyEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ ->
                ProviderFactsResult(
                    sourceApp = AppSource.CANNSHEET,
                    facts = listOf(
                        FactEvidence(
                            factId = "f1",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.recorded_spend",
                            displayLabel = "Spend",
                            displayValue = "$120.50",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                        FactEvidence(
                            factId = "f2",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.purchase_count",
                            displayLabel = "Purchases",
                            displayValue = "12",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                    ),
                    revision = "r1",
                    asOfTime = 1000L,
                    timezone = "UTC",
                )
            },
        )

        val request = AssistantTurnRequest(
            requestId = "req-cited-filter",
            threadId = "thread-cited-filter",
            initiatingClient = "com.example.cannsheet",
            question = "How much did I spend?",
            defaultSource = AppSource.CANNSHEET,
        )

        val result = orchestrator.executeTurn(request) {}
        assertEquals(AssistantTerminalStatus.VALIDATED, result.status)

        val page = historyRepository.getHistoryPage(HistoryQuery(threadId = "thread-cited-filter"), clientFilter = "com.example.cannsheet")
        assertEquals(1, page.turns.size)
        val turn = page.turns[0]
        assertEquals(1, turn.citedFacts.size)
        assertEquals("f1", turn.citedFacts[0].factId)
    }

    @Test
    fun testSameThreadIdKeepsEachClientsContextSeparate() = runTest {
        val prompts = mutableListOf<String>()
        val recordingEngine = object : LlmEngine by fakeEngine {
            override fun generate(request: InsightRequest): Flow<String> {
                prompts.add(request.subject.orEmpty())
                return fakeEngine.generate(request)
            }
        }
        val orchestrator = AssistantOrchestratorV2(
            engine = recordingEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ ->
                ProviderFactsResult(
                    sourceApp = AppSource.CANNSHEET,
                    facts = listOf(
                        FactEvidence(
                            factId = "f1",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.recorded_spend",
                            displayLabel = "Spend",
                            displayValue = "$120.50",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                        FactEvidence(
                            factId = "f2",
                            sourceApp = AppSource.CANNSHEET,
                            sourceContractVersion = 2,
                            metricId = "cannsheet.purchase_count",
                            displayLabel = "Purchases",
                            displayValue = "12",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                    ),
                    revision = "r1",
                    asOfTime = 1000L,
                    timezone = "UTC",
                )
            },
        )
        fun request(requestId: String, client: String, question: String) = AssistantTurnRequest(
            requestId = requestId,
            threadId = "daily_highlight_2026-12-22",
            initiatingClient = client,
            question = question,
            defaultSource = AppSource.CANNSHEET,
        )

        val first = orchestrator.executeTurn(
            request("req-a1", "com.example.cannsheet", "How much did I spend on OG Kush?"),
        ) {}
        assertEquals(AssistantTerminalStatus.VALIDATED, first.status)
        orchestrator.executeTurn(
            request("req-b1", "com.example.poopschedule", "How much did I spend this month?"),
        ) {}
        orchestrator.executeTurn(
            request("req-a2", "com.example.cannsheet", "How much did I spend last month?"),
        ) {}

        assertEquals(3, prompts.size)
        assertFalse(prompts[1].contains("OG Kush"))
        assertFalse(prompts[1].contains("Previous Conversation Context"))
        assertTrue(prompts[2].contains("How much did I spend on OG Kush?"))
    }

    @Test
    fun testYesterdayIsTheDateBeforeTodayOnThisPhone() = runTest {
        // One minute into the new year, then an evening when it is already the next day in UTC.
        assertEquals(onlyDate("2026-12-31"), periodForYesterdayAt("2027-01-01T00:01-05:00[America/Toronto]"))
        assertEquals(onlyDate("2026-12-20"), periodForYesterdayAt("2026-12-21T20:30-05:00[America/Toronto]"))
    }

    @Test
    fun testYesterdayIsRightAcrossAClockChange() = runTest {
        // 1 November has 25 hours and 8 March has 23, so going back 24 hours gives the wrong date both times.
        assertEquals(onlyDate("2026-10-31"), periodForYesterdayAt("2026-11-01T23:30-05:00[America/Toronto]"))
        assertEquals(onlyDate("2026-03-08"), periodForYesterdayAt("2026-03-09T00:30-04:00[America/Toronto]"))
    }

    @Test
    fun testYesterdayFollowsThePhoneToAnotherTimeZone() = runTest {
        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = recordPeriod,
        )
        val phoneZone = TimeZone.getDefault()
        try {
            // These two are 25 hours apart, so they never share a date.
            for (zone in listOf("Pacific/Kiritimati", "Pacific/Pago_Pago")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                orchestrator.executeTurn(yesterdayRequest) {}
                assertEquals(onlyDate(LocalDate.now(ZoneId.of(zone)).minusDays(1).toString()), askedPeriods.last())
            }
        } finally {
            TimeZone.setDefault(phoneZone)
        }
    }

    @Test
    fun testTheModelGetsNoDateForYesterdayAndHistoryKeepsIt() = runTest {
        val labels = mutableListOf<String?>()
        val recordingEngine = object : LlmEngine by fakeEngine {
            override fun generate(request: InsightRequest): Flow<String> {
                labels.add(request.period?.label)
                return fakeEngine.generate(request)
            }
        }
        val orchestrator = AssistantOrchestratorV2(
            engine = recordingEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { source, _ ->
                ProviderFactsResult(
                    sourceApp = source,
                    facts = listOf(
                        FactEvidence(
                            factId = "f1",
                            sourceApp = source,
                            sourceContractVersion = 2,
                            metricId = MetricId.POOP_ENTRY_COUNT.wireName,
                            displayLabel = "Total entries recorded",
                            displayValue = "3",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                    ),
                    revision = "rev-1",
                    asOfTime = 1000L,
                    timezone = "UTC",
                )
            },
            now = { ZonedDateTime.parse("2026-12-22T09:00-05:00[America/Toronto]") },
        )

        orchestrator.executeTurn(yesterdayRequest) {}

        assertEquals(listOf<String?>(null), labels)
        val page = historyRepository.getHistoryPage(HistoryQuery(threadId = "thread-yesterday"), clientFilter = "com.example.poopschedule")
        assertEquals("ExplicitDates(start=2026-12-21, end=2026-12-21)", page.turns.single().period)
    }

    @Test
    fun testOnlyTheStashAloneIsAnsweredWithoutAPeriod() = runTest {
        val prompts = mutableListOf<String>()
        val recordingEngine = object : LlmEngine by fakeEngine {
            override fun generate(request: InsightRequest): Flow<String> {
                prompts.add(PromptBuilder.userMessage(request))
                return fakeEngine.generate(request)
            }
        }
        val orchestrator = AssistantOrchestratorV2(
            engine = recordingEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { source, _ ->
                ProviderFactsResult(
                    sourceApp = source,
                    facts = listOf(
                        FactEvidence(
                            factId = "f1",
                            sourceApp = source,
                            sourceContractVersion = 2,
                            metricId = MetricId.CANNSHEET_INVENTORY_REMAINING.wireName,
                            displayLabel = "Products currently open",
                            displayValue = "28 (32 unopened)",
                            timezone = "UTC",
                            asOfTime = 1000L,
                            sourceRevision = "rev-1",
                        ),
                    ),
                    revision = "rev-1",
                    asOfTime = 1000L,
                    timezone = "UTC",
                )
            },
        )

        suspend fun savedPeriod(question: String): String? {
            val request = AssistantTurnRequest(
                requestId = "req-$question",
                threadId = "thread-$question",
                initiatingClient = "com.example.cannsheet",
                question = question,
                defaultSource = AppSource.CANNSHEET,
            )
            orchestrator.executeTurn(request) {}
            val page = historyRepository.getHistoryPage(HistoryQuery(threadId = request.threadId), clientFilter = request.initiatingClient)
            return page.turns.single().period
        }

        assertNull(savedPeriod("What do I have left in my stash?"))
        assertFalse(prompts.last().contains("Period:"))
        // The stash is counted now, so the answer must not present it as yesterday's.
        assertNull(savedPeriod("What did I have left in my stash yesterday?"))
        assertFalse(prompts.last().contains("Period:"))
        // The amount spent still needs its period.
        assertEquals("LastDays(days=30)", savedPeriod("How much did I spend, and what is left in my stash?"))
        assertTrue(prompts.last().contains("Period: LastDays(days=30)"))
    }

    @Test
    fun testAnAnswerAboutAnotherPeriodThanTheFactsIsRefused() = runTest {
        val statuses = listOf("last 30 days", "last two weeks").map { period ->
            val orchestrator = AssistantOrchestratorV2(
                engine = FakeOrchestratorEngine("In the $period you had two entries in the Morning."),
                historyRepository = historyRepository,
                accessPolicy = accessPolicy,
                residencyCoordinator = residencyCoordinator,
                factProviderQuery = { source, query ->
                    assertEquals(QueryPeriod.LastDays(30), query.period)
                    ProviderFactsResult(
                        sourceApp = source,
                        facts = listOf(
                            FactEvidence(
                                factId = "f1",
                                sourceApp = source,
                                sourceContractVersion = 2,
                                metricId = MetricId.POOP_TIME_BAND_COUNTS.wireName,
                                displayLabel = "Entries in Morning",
                                displayValue = "2",
                                timezone = "UTC",
                                asOfTime = 1000L,
                                sourceRevision = "rev-1",
                            ),
                        ),
                        revision = "rev-1",
                        asOfTime = 1000L,
                        timezone = "UTC",
                    )
                },
            )
            orchestrator.executeTurn(yesterdayRequest.copy(requestId = "req-$period", question = "How many times did I go in the last 30 days?")) {}.status
        }

        assertEquals(listOf(AssistantTerminalStatus.VALIDATED, AssistantTerminalStatus.FAILED_VALIDATION), statuses)
    }

    /** The apps send "5" and "minutes" apart. The model gets both, in every text that names the fact. */
    @Test
    fun testALengthOfTimeKeepsItsUnit() = runTest {
        for ((value, unit, expected) in listOf(
            Triple("45", "seconds", "45 seconds"),
            Triple("1", "minutes", "1 minute"),
            Triple("5", "minutes", "5 minutes"),
            Triple("2.5", "hours", "2.5 hours"),
            Triple("3.5", "days", "3.5 days"),
        )) {
            val fact = poopFact(MetricId.POOP_AVERAGE_DURATION, "Average duration", value, unit)

            val (result, request) = answerFrom(listOf(fact), "How long did I take last week?")

            assertEquals(listOf(expected), request?.facts?.map { it.value })
            assertTrue(expected, request?.subject.orEmpty().contains("Average duration: $expected"))
            assertEquals(expected, AssistantTerminalStatus.VALIDATED, result.status)
            val saved = historyRepository.getHistoryPage(HistoryQuery(threadId = "t-units"), clientFilter = yesterdayRequest.initiatingClient).turns.maxBy { it.historyId }
            assertEquals("The app adds the unit itself", listOf(value to unit), saved.citedFacts.map { it.displayValue to it.unit })
        }
    }

    @Test
    fun testAFollowUpKnowsTheUnitOfTheEarlierAnswer() = runTest {
        val fact = poopFact(MetricId.POOP_AVERAGE_DURATION, "Average duration", "5", "minutes")
        answerFrom(listOf(fact), "How long did I take last week?")

        val (_, request) = answerFrom(listOf(fact), "And how long did I take yesterday?")

        assertTrue(request?.subject.orEmpty(), request?.subject.orEmpty().contains("Prior verified facts cited: Average duration: 5 minutes"))
    }

    /** "Active logging days: 6 days" and "Average pain rating: 1.6 rating" say nothing more. */
    @Test
    fun testOnlyALengthOfTimeGetsItsUnit() = runTest {
        val facts = listOf(
            poopFact(MetricId.POOP_ENTRY_COUNT, "Total entries recorded", "7", "entries"),
            poopFact(MetricId.POOP_ACTIVE_DAYS, "Active logging days", "6", "days"),
            poopFact(MetricId.POOP_FREQUENCY_PER_WEEK, "Entries per week", "7.0", "entries/week"),
        )

        val (_, request) = answerFrom(facts, "How often did I poop last week?")

        assertEquals(listOf("7", "6", "7.0"), request?.facts?.map { it.value })
    }

    private fun poopFact(metric: MetricId, label: String, value: String, unit: String) = FactEvidence(
        factId = "fact $label",
        sourceApp = AppSource.POOP_SCHEDULE,
        metricId = metric.wireName,
        displayLabel = label,
        displayValue = value,
        unit = unit,
        timezone = "UTC",
        asOfTime = 1000L,
        sourceRevision = "rev-1",
    )

    /** Asks Poop Schedule, which has [facts]. Also returns what the model gets. The model repeats the facts. */
    private suspend fun answerFrom(facts: List<FactEvidence>, question: String): Pair<AssistantTerminalResult, InsightRequest?> {
        var asked: InsightRequest? = null
        val orchestrator = AssistantOrchestratorV2(
            engine = object : LlmEngine by fakeEngine {
                override fun generate(request: InsightRequest): Flow<String> {
                    asked = request
                    return flowOf(request.facts.joinToString(" ") { "${it.label}: ${it.value}." })
                }
            },
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, _ -> ProviderFactsResult(sourceApp = AppSource.POOP_SCHEDULE, facts = facts, revision = "rev-1", asOfTime = 1000L, timezone = "UTC") },
            now = { ZonedDateTime.parse("2026-12-22T09:00-05:00[America/Toronto]") },
        )
        val request = yesterdayRequest.copy(requestId = "req-$question-${facts.first().displayValue}", threadId = "t-units", question = question)
        return orchestrator.executeTurn(request) {} to asked
    }

    @Test
    fun testPainIsAnsweredWithTheEntriesThatHaveItAndItsRating() = runTest {
        val (result, facts) = askPoopSchedule("Did I have pain last week?", painfulEntries = "3", "Average urgency rating" to "2.0", "Average pain rating" to "1.6")

        assertEquals(listOf("Entries with pain" to "3", "Average pain rating" to "1.6"), facts)
        assertEquals(AssistantTerminalStatus.VALIDATED, result.status)
        assertEquals(listOf(LAST_WEEK, LAST_WEEK), askedPeriods)
    }

    @Test
    fun testOnlyTheSymptomThatTheQuestionNamesIsAnswered() = runTest {
        val noted = arrayOf("blood symptom" to "0", "mucus symptom" to "2")

        assertEquals(listOf("mucus symptom" to "2"), askPoopSchedule("Was there mucus last week?", painfulEntries = null, *noted).second)
        assertEquals(noted.toList(), askPoopSchedule("Any symptoms last week?", painfulEntries = null, *noted).second)
    }

    /** The entries, or another symptom, would look like an answer. */
    @Test
    fun testASymptomThatWasNeverRecordedHasNoAnswer() = runTest {
        for (question in listOf("Did I have pain last week?", "How many painful poops did I have last week?", "Did I see blood last week?")) {
            val (result, facts) = askPoopSchedule(question, painfulEntries = "0", "Average urgency rating" to "2.0", "mucus symptom" to "2", "Total entries recorded" to "7")

            assertEquals(question, AssistantTerminalStatus.PARTIAL_SOURCE, result.status)
            assertNull(question, facts)
        }
    }

    @Test
    fun testEntriesAreNotCountedWithAFilterThatTheAppDoesNotKnow() = runTest {
        val (_, facts) = askPoopSchedule("Did I have pain last week?", painfulEntries = null, "Average pain rating" to "1.6")

        assertEquals(listOf("Average pain rating" to "1.6"), facts)
    }

    @Test
    fun testAComparisonOfPainCountsItsEntriesToo() = runTest {
        val (result, facts) = askPoopSchedule("Did I have more pain than last week?", painfulEntries = "3", "Average urgency rating" to "2.0", "Average pain rating" to "1.6")

        assertEquals("Your average pain rating was the same so far this week as last week: 1.6. Entries with pain: 3 in both periods.", result.finalOrEscapedText)
        assertNull("The model is not needed", facts)
    }

    /**
     * Asks Poop Schedule, which has [recorded] for last week and counts [painfulEntries]. Null if it doesn't know that filter.
     * Returns the facts that the model gets, or null if it isn't asked.
     */
    private suspend fun askPoopSchedule(
        question: String,
        painfulEntries: String?,
        vararg recorded: Pair<String, String>,
    ): Pair<AssistantTerminalResult, List<Pair<String, String>>?> {
        var facts: List<Pair<String, String>>? = null
        askedPeriods.clear()
        val orchestrator = AssistantOrchestratorV2(
            engine = object : LlmEngine by fakeEngine {
                override fun generate(request: InsightRequest): Flow<String> {
                    facts = request.facts.map { it.label to it.value }
                    return flowOf(request.facts.joinToString(" ") { "${it.label}: ${it.value}." })
                }
            },
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { _, query ->
                askedPeriods += query.period
                val filter = query.filters.singleOrNull()
                val answers = if (filter == null) recorded.toList() else listOf("Total entries recorded" to (painfulEntries ?: "7"))
                filter?.let { assertEquals("poop.symptom" to "pain", it.field to it.value) }
                poopScheduleAnswer(query, answers, warning = "Unknown symptom filter: pain".takeIf { filter != null && painfulEntries == null })
            },
            now = { ZonedDateTime.parse("2026-12-22T09:00-05:00[America/Toronto]") },
        )
        return orchestrator.executeTurn(yesterdayRequest.copy(requestId = "req-$question", question = question)) {} to facts
    }

    /** Of [answers], only those with a metric that is asked for. */
    private fun poopScheduleAnswer(query: AggregateQuery, answers: List<Pair<String, String>>, warning: String?) = ProviderFactsResult(
        sourceApp = AppSource.POOP_SCHEDULE,
        facts = answers.mapNotNull { (label, value) ->
            val metric = when {
                label.endsWith("rating") -> MetricId.POOP_RATING_AVERAGES
                label.endsWith("symptom") -> MetricId.POOP_SYMPTOM_COUNTS
                else -> MetricId.POOP_ENTRY_COUNT
            }
            FactEvidence(
                factId = "fact $label",
                sourceApp = AppSource.POOP_SCHEDULE,
                sourceContractVersion = 2,
                metricId = metric.wireName,
                displayLabel = label,
                displayValue = value,
                timezone = "UTC",
                asOfTime = 1000L,
                sourceRevision = "rev-1",
            ).takeIf { metric in query.metrics }
        },
        revision = "rev-1",
        asOfTime = 1000L,
        timezone = "UTC",
        warnings = listOfNotNull(warning),
    )

    @Test
    fun testAComparisonIsAnsweredFromBothPeriodsWithoutTheModel() = runTest {
        val (result, events) = compareWithLastWeek { query -> cannsheetAnswer(entries = if (query.period == THIS_WEEK) "6" else "13") }

        assertEquals(AssistantTerminalStatus.VALIDATED, result.status)
        assertEquals("You recorded fewer consumption entries so far this week than last week: 6, compared with 13.", result.finalOrEscapedText)
        assertEquals(AssistantEventType.COMPLETE, events.last())

        val turn = savedComparison()
        assertEquals(result.finalOrEscapedText, turn.resultText)
        assertEquals("$THIS_WEEK vs $LAST_WEEK", turn.period)
        assertEquals("ExplicitDates(start=2026-12-21, end=2026-12-22) vs ExplicitDates(start=2026-12-14, end=2026-12-20)", turn.period)
        assertEquals(
            listOf("Consumption entries recorded, so far this week" to "6", "Consumption entries recorded, last week" to "13"),
            turn.citedFacts.map { it.displayLabel to it.displayValue },
        )
    }

    @Test
    fun testAComparisonSaysWhichPeriodIsMissing() = runTest {
        val (result, _) = compareWithLastWeek { query ->
            if (query.period == THIS_WEEK) {
                cannsheetAnswer(entries = "6", warning = "Some entries may be missing")
            } else {
                cannsheetAnswer(entries = null, warning = "Query to CANNSHEET timed out or failed to connect")
            }
        }

        assertEquals("There are no numbers from last week to compare with. Consumption entries so far this week: 6.", result.finalOrEscapedText)
        assertEquals(listOf("Some entries may be missing", "Query to CANNSHEET timed out or failed to connect"), result.limitations)
        assertEquals(listOf("6"), savedComparison().citedFacts.map { it.displayValue })
    }

    @Test
    fun testAComparisonOfTwoEmptyPeriodsHasNoAnswer() = runTest {
        val (result, events) = compareWithLastWeek { cannsheetAnswer(entries = null) }

        assertEquals(AssistantTerminalStatus.PARTIAL_SOURCE, result.status)
        assertEquals("No data records found for the requested period.", result.finalOrEscapedText)
        assertFalse(AssistantEventType.COMPLETE in events)
        assertEquals("$THIS_WEEK vs $LAST_WEEK", savedComparison().period)
    }

    @Test
    fun testAFailedReadIsNotReportedAsNoRecords() = runTest {
        val result = askWithAnswer { source ->
            ProviderFactsResult(sourceApp = source, revision = "timeout", asOfTime = 1000L, timezone = "UTC", warnings = listOf("timed out"))
        }

        assertEquals("Could not read Cannsheet, so there is no answer.", result.finalOrEscapedText)
        assertEquals(AssistantTerminalStatus.PARTIAL_SOURCE, result.status)
    }

    @Test
    fun testASwitchedOffSourceIsNotReportedAsNoRecords() = runTest {
        accessPolicy.setPoopScheduleEnabled(true)
        accessPolicy.setCannsheetEnabled(false)

        val result = askWithAnswer(client = "com.example.poopschedule") { source ->
            ProviderFactsResult(sourceApp = source, revision = "rev-1", asOfTime = 1000L, timezone = "UTC")
        }

        assertEquals("Could not read Cannsheet, so there is no answer.", result.finalOrEscapedText)
    }

    @Test
    fun testAComparisonWithAFailedReadSaysSo() = runTest {
        val (result, _) = compareWithLastWeek { query ->
            if (query.period == THIS_WEEK) {
                cannsheetAnswer(entries = "6")
            } else {
                cannsheetAnswer(entries = null).copy(revision = "error")
            }
        }

        assertEquals("Could not read Cannsheet, so there is no answer.", result.finalOrEscapedText)
    }

    private suspend fun askWithAnswer(
        client: String = "com.example.cannsheet",
        answer: (AppSource) -> ProviderFactsResult,
    ): AssistantTerminalResult = AssistantOrchestratorV2(
        engine = fakeEngine,
        historyRepository = historyRepository,
        accessPolicy = accessPolicy,
        residencyCoordinator = residencyCoordinator,
        factProviderQuery = { source, _ -> answer(source) },
    ).executeTurn(
        AssistantTurnRequest(
            requestId = "req-unread",
            threadId = "thread-unread",
            initiatingClient = client,
            question = "How much did I spend?",
            defaultSource = AppSource.CANNSHEET,
        ),
    ) {}

    private suspend fun compareWithLastWeek(
        askCannsheet: (AggregateQuery) -> ProviderFactsResult,
    ): Pair<AssistantTerminalResult, List<AssistantEventType>> {
        val orchestrator = AssistantOrchestratorV2(
            engine = object : LlmEngine by fakeEngine {
                override fun generate(request: InsightRequest): Flow<String> = error("A comparison needs no model")
            },
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = { source, query ->
                assertEquals(AppSource.CANNSHEET, source)
                askCannsheet(query)
            },
            now = { ZonedDateTime.parse("2026-12-22T09:00-05:00[America/Toronto]") },
        )
        val request = AssistantTurnRequest(
            requestId = "req-comparison",
            threadId = "thread-comparison",
            initiatingClient = "com.example.cannsheet",
            question = "Did I smoke more than last week?",
            defaultSource = AppSource.CANNSHEET,
        )
        val events = mutableListOf<AssistantEventType>()
        return orchestrator.executeTurn(request) { events += it.eventType } to events
    }

    private suspend fun savedComparison(): HistoryTurnRecord =
        historyRepository.getHistoryPage(HistoryQuery(threadId = "thread-comparison"), clientFilter = "com.example.cannsheet").turns.single()

    private fun cannsheetAnswer(entries: String?, warning: String? = null) = ProviderFactsResult(
        sourceApp = AppSource.CANNSHEET,
        facts = listOfNotNull(
            entries?.let {
                FactEvidence(
                    factId = "f1",
                    sourceApp = AppSource.CANNSHEET,
                    sourceContractVersion = 2,
                    metricId = MetricId.CANNSHEET_CONSUMPTION_COUNT.wireName,
                    displayLabel = "Consumption entries recorded",
                    displayValue = it,
                    timezone = "UTC",
                    asOfTime = 1000L,
                    sourceRevision = "rev-1",
                )
            },
        ),
        revision = "rev-1",
        asOfTime = 1000L,
        timezone = "UTC",
        warnings = listOfNotNull(warning),
    )

    private suspend fun periodForYesterdayAt(now: String): QueryPeriod {
        val orchestrator = AssistantOrchestratorV2(
            engine = fakeEngine,
            historyRepository = historyRepository,
            accessPolicy = accessPolicy,
            residencyCoordinator = residencyCoordinator,
            factProviderQuery = recordPeriod,
            now = { ZonedDateTime.parse(now) },
        )
        orchestrator.executeTurn(yesterdayRequest) {}
        return askedPeriods.last()
    }

    private fun onlyDate(date: String): QueryPeriod = QueryPeriod.ExplicitDates(date, date)

    private val askedPeriods = mutableListOf<QueryPeriod>()
    private val recordPeriod: suspend (AppSource, AggregateQuery) -> ProviderFactsResult = { source, query ->
        askedPeriods += query.period
        ProviderFactsResult(sourceApp = source, revision = "rev-1", asOfTime = 2000L, timezone = "UTC")
    }
    private val yesterdayRequest = AssistantTurnRequest(
        requestId = "req-yesterday",
        threadId = "thread-yesterday",
        initiatingClient = "com.example.poopschedule",
        question = "How many times did I go yesterday?",
        defaultSource = AppSource.POOP_SCHEDULE,
    )

    @Test
    fun testResidencyUnderSimulatedMemoryPressure() = runTest {
        val lowMemCoordinator = ModelResidencyCoordinator { 1_500_000_000L } // 1.5 GB < 2.5 GB threshold
        assertFalse(lowMemCoordinator.canDualReside())
        assertTrue(lowMemCoordinator.shouldUnloadOtherRoles(ModelRole.WRITER, setOf(ModelRole.ROUTER)))

        val highMemCoordinator = ModelResidencyCoordinator { 4_000_000_000L } // 4 GB >= 2.5 GB threshold
        assertTrue(highMemCoordinator.canDualReside())
        assertFalse(highMemCoordinator.shouldUnloadOtherRoles(ModelRole.WRITER, setOf(ModelRole.ROUTER)))
    }

    private companion object {
        val THIS_WEEK = QueryPeriod.ExplicitDates("2026-12-21", "2026-12-22")
        val LAST_WEEK = QueryPeriod.ExplicitDates("2026-12-14", "2026-12-20")
    }
}

class FakeOrchestratorEngine(
    private val textToGenerate: String,
) : LlmEngine {
    override val status = MutableStateFlow(
        EngineStatus(state = EngineState.READY, modelDownloaded = true),
    )
    override val timings = MutableStateFlow(EngineTimings())

    override suspend fun prepare(onProgress: (Int, String) -> Unit) = Unit
    override fun generate(request: InsightRequest): Flow<String> = flowOf(textToGenerate)
    override suspend fun structure(prompt: StructurePrompt): String =
        throw UnsupportedOperationException("structure is not used by this fixture")
    override suspend fun unload() = Unit
    override fun close() = Unit
}
