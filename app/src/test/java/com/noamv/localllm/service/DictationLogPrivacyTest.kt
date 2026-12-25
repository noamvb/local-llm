package com.noamv.localllm.service

import android.app.Application
import com.noamv.localllm.contract.EngineState
import com.noamv.localllm.contract.EngineStatus
import com.noamv.localllm.contract.InsightRequest
import com.noamv.localllm.contract.v3.DictationContractV3
import com.noamv.localllm.contract.v3.DictationResultFields
import com.noamv.localllm.contract.v3.StructureRequest
import com.noamv.localllm.engine.EngineTimings
import com.noamv.localllm.engine.LlmEngine
import com.noamv.localllm.engine.StructurePrompt
import com.noamv.localllm.speech.DictationEngine
import com.noamv.localllm.speech.SpeechModelBuild
import com.noamv.localllm.v3.IDictationCallbackV3
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DictationLogPrivacyTest {
    @Test
    fun structuringNeverLogsTheDictatedText() = runTest {
        val binder = DictationServiceV3Binder(
            scope = this,
            callerAuthorizer = { "com.noamv.inbox" },
            engine = UnusedDictationEngine,
            llmEngine = EchoLlmEngine,
            getCallingUid = { 1234 },
        )

        binder.structure(
            DictationContractV3.json.encodeToString(
                StructureRequest.serializer(),
                StructureRequest(text = "synthetic private sentence"),
            ),
            object : IDictationCallbackV3.Stub() {
                override fun onProgress(requestId: String?, percent: Int, stage: String?) = Unit
                override fun onComplete(requestId: String?, resultJson: String?) = Unit
                override fun onError(requestId: String?, errorCode: Int, message: String?, retryable: Boolean) = Unit
            },
        )
        advanceUntilIdle()

        val messages = ShadowLog.getLogs().map { it.msg }
        assertTrue(messages.any { it.startsWith("structure raw") })
        assertFalse(messages.any { "synthetic private sentence" in it })
    }

    private object UnusedDictationEngine : DictationEngine {
        override suspend fun transcribe(
            build: SpeechModelBuild,
            samples: FloatArray,
            onProgress: (Int) -> Unit,
        ): DictationResultFields = error("not used")
    }

    private object EchoLlmEngine : LlmEngine {
        override val status = MutableStateFlow(EngineStatus(state = EngineState.READY, modelDownloaded = true))
        override val timings = MutableStateFlow(EngineTimings())

        override suspend fun prepare(onProgress: (Int, String) -> Unit) = Unit
        override fun generate(request: InsightRequest): Flow<String> = flowOf()
        override suspend fun structure(prompt: StructurePrompt): String =
            "{\"kind\":\"note\",\"text\":\"${prompt.userMessage}\",\"confidence\":0.9}"
        override suspend fun unload() = Unit
        override fun close() = Unit
    }
}
