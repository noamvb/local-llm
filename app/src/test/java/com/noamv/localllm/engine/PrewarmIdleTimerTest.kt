package com.noamv.localllm.engine

import com.noamv.localllm.contract.EngineState
import com.noamv.localllm.contract.EngineStatus
import com.noamv.localllm.contract.InsightRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PrewarmIdleTimerTest {
    @Test
    fun `a model that prewarm loads gets an idle timer`() = runTest {
        val engine = FakeEngine(EngineState.MODEL_MISSING)
        val calls = mutableListOf<String>()
        engine.onPrepare = { calls += "loaded" }

        prewarmInstalledModel(engine) { calls += "timer started" }

        assertEquals(listOf("loaded", "timer started"), calls)
    }

    @Test
    fun `prewarm of a loaded model leaves its idle timer alone`() = runTest {
        var timers = 0

        prewarmInstalledModel(FakeEngine(EngineState.READY)) { timers++ }

        assertEquals(0, timers)
    }

    private class FakeEngine(state: EngineState) : LlmEngine {
        override val status = MutableStateFlow(EngineStatus(state = state, modelDownloaded = true))
        override val timings = MutableStateFlow(EngineTimings())
        var onPrepare: () -> Unit = {}

        override suspend fun prepare(onProgress: (Int, String) -> Unit) = onPrepare()
        override fun generate(request: InsightRequest): Flow<String> = flowOf()
        override suspend fun structure(prompt: StructurePrompt): String = ""
        override suspend fun unload() = Unit
        override fun close() = Unit
    }
}
