package com.noamv.localllm.engine

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.noamv.localllm.contract.EngineState
import com.noamv.localllm.contract.EngineStatus
import com.noamv.localllm.contract.InsightRequest
import com.noamv.localllm.model.ModelBackend
import com.noamv.localllm.model.ModelBuild
import com.noamv.localllm.model.ModelCatalog
import com.noamv.localllm.model.DownloadableModel
import com.noamv.localllm.model.ModelStore
import com.noamv.localllm.model.ModelStoreTransferStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [LlmEngine] backed by LiteRT-LM.
 *
 * The engine is expensive to construct, so one instance is retained until an explicit
 * unload. [EngineLifecycleCoordinator] is the sole owner of that instance: preparation,
 * generation, memory trimming, and close can never touch the native handle concurrently.
 */
internal class LiteRtEngine internal constructor(
    private val context: Context,
    private val store: ModelStore,
    private val successfulBuildStore: SuccessfulModelBuildStore,
) : LlmEngine, ModelAcquirer {

    constructor(context: Context, store: ModelStore) : this(
        context = context,
        store = store,
        successfulBuildStore = PreferencesSuccessfulModelBuildStore(context),
    )

    /** The build this device should try first when no proven installed build exists. */
    val preferredBuild: ModelBuild =
        ModelCatalog.defaultFor(boardPlatform(), hasNpuDispatchLibraries(context))

    private val startupPolicy = ModelStartupPolicy(
        preferredBuild = preferredBuild,
        successfulBuildStore = successfulBuildStore,
        isInstalled = store::isInstalled,
    )

    private fun startupCandidates(): List<ModelBuild> = startupPolicy.candidates()

    private fun installedCandidates(): List<ModelBuild> = startupPolicy.installedCandidates()

    private fun hasInstalledCandidate(): Boolean = startupPolicy.hasInstalledCandidate()

    private fun initialStatusBuild(): ModelBuild =
        startupCandidates().firstOrNull(store::isInstalled) ?: preferredBuild

    private val initialBuild = initialStatusBuild()

    private val statusCoordinator = EngineStatusCoordinator(
        EngineStatus(
            state = EngineState.MODEL_MISSING,
            modelId = initialBuild.id,
            modelDownloaded = hasInstalledCandidate(),
        ),
    )
    override val status: StateFlow<EngineStatus> = statusCoordinator.status

    private val _timings = MutableStateFlow(EngineTimings())
    override val timings: StateFlow<EngineTimings> = _timings.asStateFlow()

    private val structureConversation = StructureConversationReuse<Conversation>()
    private val lifecycle = EngineLifecycleCoordinator<Engine>(
        onCloseFailure = { error -> Log.w(TAG, "Engine close failed", error) },
        beforeClose = structureConversation::closeFor,
    )
    private val acquisitionLock = Mutex()

    val activeBuild: ModelBuild?
        get() = lifecycle.activeBuild

    override suspend fun prepare(onProgress: (Int, String) -> Unit) {
        try {
            lifecycle.prepare { loadFirstInstalled(onProgress) }
        } catch (outOfMemory: OutOfMemoryError) {
            publishOutOfMemory(activeBuild?.id ?: status.value.modelId)
            throw outOfMemory
        }
    }

    override suspend fun acquireArtifact(
        build: DownloadableModel,
        transport: ModelAcquisitionTransport,
        onProgress: (ArtifactAcquisitionProgress) -> Unit,
        onTerminalSnapshot: (ArtifactAcquisitionByteSnapshot) -> Unit,
    ) {
        acquisitionLock.withLock {
            val languageBuild = build as? ModelBuild
            val acquisitionId = languageBuild?.let {
                statusCoordinator.beginAcquisition(
                    EngineStatus(
                        state = EngineState.DOWNLOADING,
                        modelId = it.id,
                        detail = "Downloading ${it.displayName}",
                        modelDownloaded = hasInstalledCandidate(),
                    ),
                )
            }
            try {
                var transferredThisRunBytes = 0L
                store.ensureAvailableWithTransport(
                    build = build,
                    callFactory = transport.callFactory,
                    validateNetwork = transport.validateNetwork,
                    commitPromotion = transport.commitPromotion,
                    onStage = { stage ->
                        onProgress(
                            ArtifactAcquisitionProgress(
                                build = build,
                                stage = stage.toArtifactStage(),
                                availableBytes = store.partialBytes(build),
                                totalBytes = build.sizeBytes,
                                transferredThisRunBytes = transferredThisRunBytes,
                            ),
                        )
                    },
                    onProgress = { progress ->
                        transferredThisRunBytes = progress.transferredThisRunBytes
                        acquisitionId?.let {
                            statusCoordinator.publishAcquisitionProgress(it, progress.percent)
                        }
                        onProgress(
                            ArtifactAcquisitionProgress(
                                build = build,
                                stage = ArtifactAcquisitionStage.DOWNLOADING,
                                availableBytes = progress.actualBytes,
                                totalBytes = progress.totalBytes,
                                transferredThisRunBytes = progress.transferredThisRunBytes,
                            ),
                        )
                    },
                    onTerminalSnapshot = { snapshot ->
                        onTerminalSnapshot(
                            ArtifactAcquisitionByteSnapshot(
                                build = build,
                                availableBytes = snapshot.availableBytes,
                                transferredThisRunBytes = snapshot.transferredThisRunBytes,
                                promotionCommitted = snapshot.promotionCommitted,
                            ),
                        )
                    },
                )
                languageBuild?.let {
                    statusCoordinator.finishAcquisition(
                        acquisitionId!!,
                        unloadedStatus(it.id, "Downloaded; not loaded"),
                    )
                }
            } catch (cancelled: CancellationException) {
                languageBuild?.let {
                    statusCoordinator.finishAcquisition(
                        acquisitionId!!,
                        unloadedStatus(it.id, "Download cancelled"),
                    )
                }
                throw cancelled
            } catch (outOfMemory: OutOfMemoryError) {
                languageBuild?.let {
                    statusCoordinator.finishAcquisition(
                        acquisitionId!!,
                        unloadedStatus(it.id, "Download interrupted by memory pressure"),
                    )
                }
                throw outOfMemory
            } catch (error: Throwable) {
                val failure = ModelAcquisitionException(build, error)
                languageBuild?.let {
                    statusCoordinator.finishAcquisition(
                        acquisitionId!!,
                        unloadedStatus(it.id, failure.message.orEmpty()),
                    )
                }
                throw failure
            }
        }
    }

    private fun ModelStoreTransferStage.toArtifactStage(): ArtifactAcquisitionStage = when (this) {
        ModelStoreTransferStage.DOWNLOADING -> ArtifactAcquisitionStage.DOWNLOADING
        ModelStoreTransferStage.VERIFYING -> ArtifactAcquisitionStage.VERIFYING
        ModelStoreTransferStage.INSTALLING -> ArtifactAcquisitionStage.INSTALLING
    }

    private suspend fun loadFirstInstalled(
        onProgress: (Int, String) -> Unit,
    ): LoadedEngine<Engine> {
        val candidates = installedCandidates()
        if (candidates.isEmpty()) {
            val failure = ModelNotInstalledException(preferredBuild)
            publishUnloaded(preferredBuild.id, failure.message.orEmpty())
            throw failure
        }
        val failures = mutableListOf<BackendInitializationException>()

        for (build in candidates) {
            try {
                val created = startInstalled(build, onProgress)
                try {
                    rememberSuccessfulBuild(build)
                    reclaimOtherBuilds(build)
                    statusCoordinator.publishRuntime(EngineStatus(
                        state = EngineState.READY,
                        modelId = build.id,
                        backend = build.backend.name,
                        downloadPercent = 100,
                        detail = "Ready",
                        modelDownloaded = true,
                    ))
                    reportProgress(onProgress, 100, STAGE_READY)
                    return LoadedEngine(build, created)
                } catch (error: Throwable) {
                    runCatching { created.close() }
                    throw error
                }
            } catch (cancelled: CancellationException) {
                publishUnloaded(build.id, "Preparation cancelled")
                throw cancelled
            } catch (outOfMemory: OutOfMemoryError) {
                publishOutOfMemory(build.id)
                throw outOfMemory
            } catch (missing: ModelNotInstalledException) {
                publishUnloaded(build.id, missing.message.orEmpty())
                throw missing
            } catch (backend: BackendInitializationException) {
                Log.w(TAG, "Could not start ${build.id}", backend.cause)
                failures += backend
                // The verified artifact remains installed. Initialization can fail
                // transiently, and deleting it would turn a backend problem into another
                // multi-gigabyte acquisition.
            }
        }

        val failure = NoUsableBackendException(failures)
        statusCoordinator.publishRuntime(EngineStatus(
            state = EngineState.UNSUPPORTED,
            modelId = preferredBuild.id,
            detail = failure.message.orEmpty(),
            modelDownloaded = hasInstalledCandidate(),
        ))
        throw failure
    }

    private suspend fun startInstalled(
        build: ModelBuild,
        onProgress: (Int, String) -> Unit,
    ): Engine {
        if (!store.isInstalled(build)) {
            throw ModelNotInstalledException(preferredBuild)
        }

        statusCoordinator.publishRuntime(EngineStatus(
            state = EngineState.INITIALISING,
            modelId = build.id,
            downloadPercent = 100,
            detail = "Loading ${build.displayName}",
            modelDownloaded = true,
        ))
        reportProgress(onProgress, -1, STAGE_INITIALISING)

        val startInit = SystemClock.elapsedRealtime()
        var initializedBeforeContextReturn: Engine? = null
        val created = try {
            withContext(Dispatchers.IO) {
                val config = EngineConfig(
                    modelPath = store.fileFor(build).absolutePath,
                    backend = build.toBackend(context),
                    cacheDir = context.cacheDir.path,
                )
                initializeOwnedEngine(
                    create = { Engine(config) },
                    initialize = Engine::initialize,
                ).also { initializedBeforeContextReturn = it }
            }
        } catch (cancelled: CancellationException) {
            // withContext can observe cancellation after its block initialized the
            // resource but before it delivers the result. Close that otherwise-lost
            // engine explicitly.
            runCatching { initializedBeforeContextReturn?.close() }
            throw cancelled
        } catch (outOfMemory: OutOfMemoryError) {
            runCatching { initializedBeforeContextReturn?.close() }
            throw outOfMemory
        } catch (error: Throwable) {
            runCatching { initializedBeforeContextReturn?.close() }
            throw BackendInitializationException(build, error)
        }

        val elapsedInit = SystemClock.elapsedRealtime() - startInit
        try {
            _timings.update {
                it.copy(lastInitMillis = elapsedInit, lastInitBackend = build.backend.name)
            }
            Log.i(TAG, "init build=${build.id} backend=${build.backend} tookMs=$elapsedInit")
            return created
        } catch (error: Throwable) {
            runCatching { created.close() }
            throw error
        }
    }

    override fun generate(request: InsightRequest): Flow<String> = flow {
        val startedAt = SystemClock.elapsedRealtime()
        val warm = lifecycle.isReady
        try {
            // Keep the historical timing boundary: prefill begins after preparation, so
            // time spent waiting behind another generation remains visible separately
            // from model load time. A trim between these two calls is still safe; use()
            // will observe the unloaded state and prepare again under the same coordinator.
            prepare()
            val postPrepareAt = SystemClock.elapsedRealtime()
            lifecycle.use(loader = { loadFirstInstalled { _, _ -> } }) { loaded ->
                val config = ConversationConfig(
                    systemInstruction = Contents.of(PromptBuilder.systemInstruction(request)),
                    maxOutputToken = GenerationOutputPolicy.maxOutputTokens(request),
                    // Low temperature and a tight topP keep a small model close to the
                    // supplied facts. Creative sampling is the wrong choice here.
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.25),
                )
                loaded.handle.createConversation(config).use { conversation ->
                    var first = true
                    var fragmentCount = 0
                    emitAll(
                        conversation
                            .sendMessageAsync(PromptBuilder.userMessage(request))
                            .map { it.toString() }
                            .onEach {
                                if (first) {
                                    first = false
                                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                                    val prefill = SystemClock.elapsedRealtime() - postPrepareAt
                                    _timings.update { timings ->
                                        timings.copy(
                                            lastTimeToFirstTokenMillis = elapsed,
                                            lastPrefillMillis = prefill,
                                            lastRequestWasWarm = warm,
                                            lastRequestDownloaded = false,
                                        )
                                    }
                                    Log.i(
                                        TAG,
                                        "ttft warm=$warm downloaded=false " +
                                            "totalMs=$elapsed prefillMs=$prefill",
                                    )
                                }
                                fragmentCount++
                            }
                            .onCompletion {
                                val totalDuration = SystemClock.elapsedRealtime() - startedAt
                                Log.i(
                                    TAG,
                                    "generate completed: fragments=$fragmentCount totalMs=$totalDuration",
                                )
                            },
                    )
                }
            }
        } catch (outOfMemory: OutOfMemoryError) {
            // The coordinator has already closed and forgotten the poisoned native
            // handle. The artifact and the proven-build preference are deliberately kept.
            publishOutOfMemory(status.value.modelId)
            throw outOfMemory
        }
    }.flowOn(Dispatchers.IO)

    @OptIn(ExperimentalApi::class)
    override suspend fun structure(prompt: StructurePrompt): String {
        val startedAt = SystemClock.elapsedRealtime()
        val warm = lifecycle.isReady
        try {
            prepare()
            val postPrepareAt = SystemClock.elapsedRealtime()
            val result = lifecycle.use(loader = { loadFirstInstalled { _, _ -> } }) { loaded ->
                val createConversationStartedAt = SystemClock.elapsedRealtime()
                var createConversationMs = 0L
                val config = ConversationConfig(
                    systemInstruction = Contents.of(prompt.systemInstruction),
                    enableResponseFormat = true,
                    maxOutputToken = GenerationOutputPolicy.structureMaxOutputTokens(prompt.userMessage),
                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                )
                structureConversation.useFresh(
                    engine = loaded.handle,
                    instruction = prompt.systemInstruction,
                    create = {
                        // LiteRT-LM v0.16.1 Engine.kt:136-156 passes
                        // ExperimentalFlags.enableConversationConstrainedDecoding into the native
                        // conversation, while ExperimentalFlags.kt:44-50 defaults it to false.
                        // ResponseFormat.kt:33-44 confirms that json(String) expects a JSON Schema,
                        // and Conversation.kt:119-143 passes the response format on sendMessage.
                        val previousConstrainedDecoding =
                            ExperimentalFlags.enableConversationConstrainedDecoding
                        ExperimentalFlags.enableConversationConstrainedDecoding = true
                        try {
                            loaded.handle.createConversation(config)
                        } finally {
                            ExperimentalFlags.enableConversationConstrainedDecoding =
                                previousConstrainedDecoding
                            createConversationMs =
                                SystemClock.elapsedRealtime() - createConversationStartedAt
                        }
                    },
                ) { conversation ->
                    val responseFormatStartedAt = SystemClock.elapsedRealtime()
                    val responseFormat = ResponseFormat.json(prompt.schema)
                    val responseFormatMs = SystemClock.elapsedRealtime() - responseFormatStartedAt
                    val sendMessageStartedAt = SystemClock.elapsedRealtime()
                    val message = conversation.sendMessage(
                        prompt.userMessage,
                        responseFormat = responseFormat,
                    )
                    val sendMessageMs = SystemClock.elapsedRealtime() - sendMessageStartedAt
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    val prefill = SystemClock.elapsedRealtime() - postPrepareAt
                    _timings.update { timings ->
                        timings.copy(
                            lastTimeToFirstTokenMillis = elapsed,
                            lastPrefillMillis = prefill,
                            lastRequestWasWarm = warm,
                            lastRequestDownloaded = false,
                        )
                    }
                    Log.i(
                        TAG,
                        "structure warm=$warm downloaded=false " +
                            "totalMs=$elapsed prefillMs=$prefill " +
                            "createConversationMs=$createConversationMs " +
                            "responseFormatMs=$responseFormatMs sendMessageMs=$sendMessageMs " +
                            "model=${loaded.build.id}",
                    )
                    message.toString()
                }
            }
            return result
        } catch (outOfMemory: OutOfMemoryError) {
            publishOutOfMemory(status.value.modelId)
            throw outOfMemory
        }
    }

    override suspend fun unload() {
        val previousBuild = activeBuild ?: startupCandidates().firstOrNull(store::isInstalled)
        lifecycle.unload()
        publishUnloaded(previousBuild?.id ?: preferredBuild.id, "Closed")
    }

    override fun close() {
        // AutoCloseable is retained for callers outside a coroutine. Android lifecycle
        // callbacks use the suspend unload path from the application scope, so the main
        // thread never waits for an in-progress native generation.
        runBlocking(Dispatchers.IO) { unload() }
    }

    private fun publishUnloaded(modelId: String?, detail: String) {
        statusCoordinator.publishRuntime(unloadedStatus(modelId, detail))
    }

    private fun unloadedStatus(modelId: String?, detail: String): EngineStatus =
        EngineStatus(
            state = EngineState.MODEL_MISSING,
            modelId = modelId,
            detail = detail,
            modelDownloaded = hasInstalledCandidate(),
        )

    private fun publishOutOfMemory(modelId: String?) {
        statusCoordinator.publishRuntime(EngineStatus(
            state = EngineState.MODEL_MISSING,
            modelId = modelId,
            detail = "Engine released after running out of memory",
            modelDownloaded = hasInstalledCandidate(),
        ))
    }

    private fun rememberSuccessfulBuild(build: ModelBuild) {
        try {
            if (!startupPolicy.recordSuccess(build)) {
                Log.w(TAG, "Could not persist successful build ${build.id}")
            }
        } catch (error: Exception) {
            // Persistence diagnostics must not invalidate an initialized native engine.
            Log.w(TAG, "Could not persist successful build ${build.id}", error)
        }
    }

    private suspend fun reclaimOtherBuilds(build: ModelBuild) {
        runRecoverableCleanup(
            cleanup = { store.pruneExcept(build) },
            onSuccess = { reclaimed ->
                if (reclaimed > 0) {
                    Log.i(TAG, "Reclaimed ${reclaimed / 1_000_000} MB of unused model files")
                }
            },
            onFailure = { error ->
                // A cleanup failure is recoverable and must not discard a proven engine.
                Log.w(TAG, "Could not prune unused model files", error)
            },
        )
    }

    private fun reportProgress(
        callback: (Int, String) -> Unit,
        percent: Int,
        stage: String,
    ) {
        try {
            callback(percent, stage)
        } catch (error: Exception) {
            // Progress is advisory; callback failure cannot own engine lifecycle.
            Log.w(TAG, "Progress callback failed", error)
        }
    }

    private fun ModelBuild.toBackend(context: Context): Backend = when (backend) {
        ModelBackend.NPU -> Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
        ModelBackend.GPU -> Backend.GPU()
        ModelBackend.CPU -> Backend.CPU()
    }

    companion object {
        private const val TAG = "LiteRtEngine"
        const val STAGE_INITIALISING = "initialising"
        const val STAGE_READY = "ready"

        /** Build.SOC_MODEL is available from API 31, which is this app's minimum. */
        fun boardPlatform(): String? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null
        }.getOrNull()

        /** True only when vendor NPU dispatch libraries are bundled in this APK. */
        fun hasNpuDispatchLibraries(context: Context): Boolean = runCatching {
            File(context.applicationInfo.nativeLibraryDir)
                .list()
                .orEmpty()
                .any { it.startsWith("libQnnHtp") || it.startsWith("libLiteRtDispatch") }
        }.getOrDefault(false)
    }
}

/** Cleanup may fail recoverably, but it must never turn caller cancellation into success. */
internal suspend fun <T> runRecoverableCleanup(
    cleanup: suspend () -> T,
    onSuccess: (T) -> Unit,
    onFailure: (Exception) -> Unit,
) {
    try {
        onSuccess(cleanup())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        onFailure(error)
    }
}
