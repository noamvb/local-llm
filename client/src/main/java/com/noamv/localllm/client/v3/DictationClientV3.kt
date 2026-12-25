package com.noamv.localllm.client.v3

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.noamv.localllm.client.LocalLlmClient
import com.noamv.localllm.client.TrustedServiceResolver
import com.noamv.localllm.contract.v3.DictationCapabilities
import com.noamv.localllm.contract.v3.DictationContractV3
import com.noamv.localllm.contract.v3.DictationRequest
import com.noamv.localllm.contract.v3.DictationResultFields
import com.noamv.localllm.contract.v3.StructureRequest
import com.noamv.localllm.contract.v3.StructureResultFields
import com.noamv.localllm.v3.IDictationCallbackV3
import com.noamv.localllm.v3.IDictationServiceV3
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

typealias DictationResult = DictationResultFields

class DictationClientV3(
    context: Context,
    private val servicePackageName: String = "com.noamv.localllm",
    private val bindTimeoutMillis: Long = 5_000L,
    // Covers bind + a cold service start + model load + decoding; measured 16 Sep 2026
    // on a Z Fold 7: base.en needs ~3 s for 11 s of audio after a ~1 s cold start.
    private val requestTimeoutMillis: Long = 45_000L,
) {
    private val appContext = context.applicationContext ?: context
    private val resolver by lazy { TrustedServiceResolver(appContext) }

    class Unavailable(message: String, cause: Throwable? = null) : Exception(message, cause)
    class DictationFailed(val code: Int, message: String, val retryable: Boolean) : Exception(message)

    suspend fun transcribe(
        wavFile: File,
        model: String = "whisper-base-en",
    ): DictationResult = withTimeout(requestTimeoutMillis) {
        withService { service ->
            if (service.apiVersion != DictationContractV3.VERSION) {
                throw Unavailable("Incompatible dictation API version: ${service.apiVersion}")
            }
            val descriptor = try {
                ParcelFileDescriptor.open(wavFile, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (error: Exception) {
                throw Unavailable("Could not open WAV file", error)
            }
            suspendCancellableCoroutine { continuation ->
                val terminal = AtomicBoolean(false)
                val requestId = AtomicReference<String?>(null)
                val callback = object : IDictationCallbackV3.Stub() {
                    override fun onProgress(requestId: String?, percent: Int, stage: String?) = Unit

                    override fun onComplete(requestId: String?, resultJson: String?) {
                        if (!terminal.compareAndSet(false, true)) return
                        try {
                            if (resultJson == null) throw Unavailable("LocalLLM returned no dictation result")
                            continuation.resume(
                                DictationContractV3.json.decodeFromString(
                                    DictationResultFields.serializer(),
                                    resultJson,
                                ),
                            )
                        } catch (error: Throwable) {
                            continuation.resumeWithException(error)
                        }
                    }

                    override fun onError(requestId: String?, errorCode: Int, message: String?, retryable: Boolean) {
                        if (!terminal.compareAndSet(false, true)) return
                        continuation.resumeWithException(
                            DictationFailed(errorCode, message ?: "Dictation failed", retryable),
                        )
                    }
                }
                try {
                    requestId.set(
                        service.transcribe(
                            descriptor,
                            DictationContractV3.json.encodeToString(
                                DictationRequest.serializer(),
                                DictationRequest(model = model),
                            ),
                            callback,
                        ),
                    )
                } catch (error: Throwable) {
                    if (terminal.compareAndSet(false, true)) continuation.resumeWithException(Unavailable("Failed to start dictation", error))
                    return@suspendCancellableCoroutine
                } finally {
                    // The service has its own copy of the descriptor once the call returns.
                    runCatching { descriptor.close() }
                }
                continuation.invokeOnCancellation {
                    if (terminal.compareAndSet(false, true)) {
                        requestId.get()?.let { runCatching { service.cancel(it) } }
                    }
                }
            }
        }
    }

    suspend fun capabilities(): DictationCapabilities = withTimeout(bindTimeoutMillis) {
        withService { service ->
            if (service.apiVersion != DictationContractV3.VERSION) {
                throw Unavailable("Incompatible dictation API version: ${service.apiVersion}")
            }
            DictationContractV3.json.decodeFromString(
                DictationCapabilities.serializer(),
                service.capabilitiesJson,
            )
        }
    }

    suspend fun structure(text: String): StructureResultFields = withTimeout(requestTimeoutMillis) {
        withService { service ->
            if (service.apiVersion != DictationContractV3.VERSION) {
                throw Unavailable("Incompatible dictation API version: ${service.apiVersion}")
            }
            suspendCancellableCoroutine { continuation ->
                val terminal = AtomicBoolean(false)
                val requestId = AtomicReference<String?>(null)
                val callback = object : IDictationCallbackV3.Stub() {
                    override fun onProgress(requestId: String?, percent: Int, stage: String?) = Unit

                    override fun onComplete(requestId: String?, resultJson: String?) {
                        if (!terminal.compareAndSet(false, true)) return
                        try {
                            if (resultJson == null) throw Unavailable("LocalLLM returned no structure result")
                            continuation.resume(
                                DictationContractV3.json.decodeFromString(
                                    StructureResultFields.serializer(),
                                    resultJson,
                                ),
                            )
                        } catch (error: Throwable) {
                            continuation.resumeWithException(error)
                        }
                    }

                    override fun onError(requestId: String?, errorCode: Int, message: String?, retryable: Boolean) {
                        if (!terminal.compareAndSet(false, true)) return
                        continuation.resumeWithException(
                            DictationFailed(errorCode, message ?: "Dictation failed", retryable),
                        )
                    }
                }
                try {
                    requestId.set(
                        service.structure(
                            DictationContractV3.json.encodeToString(
                                StructureRequest.serializer(),
                                StructureRequest(text = text),
                            ),
                            callback,
                        ),
                    )
                } catch (error: Throwable) {
                    if (terminal.compareAndSet(false, true)) continuation.resumeWithException(Unavailable("Failed to start structure", error))
                    return@suspendCancellableCoroutine
                }
                continuation.invokeOnCancellation {
                    if (terminal.compareAndSet(false, true)) {
                        requestId.get()?.let { runCatching { service.cancel(it) } }
                    }
                }
            }
        }
    }

    private suspend fun <T> withService(block: suspend (IDictationServiceV3) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val unbound = AtomicBoolean(false)
            val work = BoundServiceWork()
            lateinit var connection: ServiceConnection
            fun cleanup() {
                if (unbound.compareAndSet(false, true)) runCatching { appContext.unbindService(connection) }
            }
            connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    try {
                        // Checked again, in case the package was replaced while binding.
                        verifyHost()
                        if (name?.packageName != servicePackageName) {
                            throw Unavailable("The connected dictation service changed")
                        }
                    } catch (error: Throwable) {
                        cleanup()
                        if (continuation.isActive) continuation.resumeWithException(error)
                        return
                    }
                    val service = binder?.let(IDictationServiceV3.Stub::asInterface)
                    if (service == null) {
                        cleanup()
                        if (continuation.isActive) continuation.resumeWithException(Unavailable("Dictation service returned no Binder"))
                        return
                    }
                    work.start(continuation, ::cleanup) { block(service) }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    cleanup()
                    if (continuation.isActive) continuation.resumeWithException(Unavailable("Dictation service disconnected"))
                }

                override fun onNullBinding(name: ComponentName?) {
                    cleanup()
                    if (continuation.isActive) continuation.resumeWithException(Unavailable("Dictation service returned a null binding"))
                }

                override fun onBindingDied(name: ComponentName?) {
                    cleanup()
                    if (continuation.isActive) continuation.resumeWithException(Unavailable("Dictation service binding died"))
                }
            }
            val intent = Intent("com.noamv.localllm.v3.action.BIND_DICTATION").apply {
                component = ComponentName(servicePackageName, "com.noamv.localllm.service.InferenceService")
            }
            try {
                verifyHost()
            } catch (error: Throwable) {
                continuation.resumeWithException(error)
                return@suspendCancellableCoroutine
            }
            val bound = try {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            } catch (error: Throwable) {
                cleanup()
                continuation.resumeWithException(Unavailable("Failed to bind dictation service", error))
                return@suspendCancellableCoroutine
            }
            if (!bound) {
                cleanup()
                continuation.resumeWithException(Unavailable("bindService returned false for dictation service"))
                return@suspendCancellableCoroutine
            }
            work.cancelWith(continuation, ::cleanup)
        }

    /** Refuses to talk to a service that is not LocalLLM, before any audio or text is sent. */
    private fun verifyHost() {
        val trusted = try {
            isDictationHostTrusted(
                servicePackageName = servicePackageName,
                isPinnedLocalLlm = {
                    resolver.resolve()
                    true
                },
                isSignedLikeCaller = {
                    appContext.packageManager.checkSignatures(appContext.packageName, it) ==
                        PackageManager.SIGNATURE_MATCH
                },
            )
        } catch (error: Exception) {
            throw Unavailable(error.message ?: "Could not verify the dictation service", error)
        }
        if (!trusted) throw Unavailable("The dictation service signature is not trusted")
    }
}

/**
 * The released LocalLLM must be signed with its pinned key. A caller that names another package,
 * as a sandbox build does, gets it only if that package is signed with the caller's own key.
 */
internal fun isDictationHostTrusted(
    servicePackageName: String,
    isPinnedLocalLlm: () -> Boolean,
    isSignedLikeCaller: (String) -> Boolean,
): Boolean = if (servicePackageName == LocalLlmClient.LOCALLLM_PACKAGE) {
    isPinnedLocalLlm()
} else {
    isSignedLikeCaller(servicePackageName)
}

/**
 * The work done while the service is bound. It runs in its own scope, so it must be cancelled
 * with the caller; only then does the cancel reach the service.
 */
internal class BoundServiceWork {
    private val job = Job()

    fun <T> start(caller: CancellableContinuation<T>, onDone: () -> Unit, block: suspend () -> T) {
        CoroutineScope(Dispatchers.Default + job).launch {
            try {
                val value = block()
                if (caller.isActive) caller.resume(value)
            } catch (error: Throwable) {
                if (caller.isActive) caller.resumeWithException(error)
            } finally {
                onDone()
            }
        }
    }

    fun <T> cancelWith(caller: CancellableContinuation<T>, cleanup: () -> Unit) {
        caller.invokeOnCancellation {
            job.cancel()
            cleanup()
        }
    }
}
