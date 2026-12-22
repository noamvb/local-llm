# Architecture

This document describes the shipped version-one summary host. The accepted, staged
version-two private-assistant target is specified separately in
`ASSISTANT_ARCHITECTURE.md`; its interfaces, history, providers, and UI must not be treated
as implemented until their feature and release gates complete.

## Processes

```
┌─ Poop Schedule ────────┐        ┌─ LocalLLM ─────────────────────────┐
│ Room (local records)   │        │ InferenceService (AIDL, exported,  │
│ EntryAnalytics         │        │   signature permission)            │
│   .summarize()         │        │ LocalLlmApplication                │
│        ↓               │ bind   │   holds LlmEngine for process life │
│ FactMapper (pure)      │───────▶│ LiteRtEngine → LiteRT-LM 0.16.1    │
│ LocalLlmClient         │◀───────│ ModelStore ← private transfer FGS  │
│ Insight card (Compose) │ tokens │   (download + SHA-256, ~2 GB)      │
└────────────────────────┘        └────────────────────────────────────┘
        Cannsheet Mobile ─── same client tree, same service
```

Three separate processes. LocalLLM holds the model; the trackers hold the data. Neither
tracker gains an inference dependency, and the 2 GB model exists once on the device.

## Why a bound service

| Option | Verdict |
| --- | --- |
| **AIDL bound service** | Chosen. Typed, streamable via a `oneway` callback, gated by a signature permission, and the client can be told when the service dies. |
| ContentProvider | `call()` is request/response only. Streaming a generation through it means polling. |
| Broadcasts / intents | No stream, no back-pressure, awkward correlation of request to reply. |
| localhost HTTP server | Any app on the phone can reach a localhost socket. It would need its own auth, and a resident socket is worse for battery. |
| `sharedUserId` | Deprecated, and it fuses the apps' storage and identity — far more coupling than this needs. |

## Security model

Access is controlled by one custom permission declared with
`android:protectionLevel="signature|knownSigner"` plus an `android:knownCerts` array.
Android grants it to apps signed by LocalLLM's own key **or** by any certificate whose
SHA-256 digest appears in `app/src/main/res/values/known_signers.xml`.

The permission is necessary but not sufficient. `InferenceService` authorizes every AIDL
transaction using `Binder.getCallingUid()`: the UID must map only to one exact approved
package whose Android-authenticated signing lineage contains its pinned published
certificate. This prevents a different app signed with an otherwise known certificate
from inheriting inference access. The host declares visibility for only those two package
names so signing information is queryable even before Android's bound-service interaction
[makes a caller automatically visible](https://developer.android.com/training/package-visibility/automatic).
The request's self-declared `clientId` is never trusted.

Authentication also runs in the other direction. Before every bind, the canonical client
directly inspects the pinned `com.noamv.localllm.service.InferenceService` component and
verifies the installed LocalLLM package's current certificate or a legitimate rotated
descendant of its pinned release lineage. It re-checks that exact component after
connection. A same-package APK with an unrelated signer, or a wrong service class inside
the right package, is therefore not allowed to receive client facts.

A plain `signature` permission does not work here, and assuming it did was a real defect.
The three apps are signed by three different keys — Poop Schedule with its own release
keystore, Cannsheet Mobile with a debug certificate, LocalLLM with its own — so a plain
signature check would have been granted to none of them. `knownSigner` requires API 31,
which is this app's minimum.

Three consequences worth remembering:

1. **Install order matters.** A signature permission is granted only if the app that
   *defines* it is already installed. Install or update LocalLLM before the clients.
2. **Adding a client is a LocalLLM change.** Its certificate digest must be added to the
   array and a new LocalLLM shipped; an installed one cannot learn a new digest.
3. **Package visibility.** From Android 11, a client cannot even see the service unless
   it declares `<queries><package android:name="com.noamv.localllm" /></queries>`.
   Without it `bindService` returns `false` and nothing else explains why.
4. **Package names are not authentication.** Both directions verify package and signing
   lineage. Adding or rotating an approved identity is a reviewed resource change backed
   by a published artifact.
5. **A bind is intentionally inert.** The broad manifest permission can admit another
   package signed by a known certificate, so model prewarm starts only after an exact
   caller check succeeds on `getApiVersion()` (or preparation begins on an authorized
   generation request).

## Lifecycle and memory

`Engine.initialize()` takes several seconds and the loaded model occupies a large,
contiguous allocation. Two decisions follow:

- The engine lives on `LocalLlmApplication`, not on the service, so it survives unbind
  and rebind. Otherwise every app switch would pay a reload.
- The canonical client's `warmup()` performs package/signing verification and a bounded,
  authorized version transaction. That transaction may start non-downloading prewarm;
  merely acquiring a service binding never does.
- One lifecycle coordinator owns the native handle and serializes preparation,
  generation, unload, close and critical trim. A trim request waits for active native
  inference to finish before closing the handle; it never races `Engine.initialize()` or
  `Engine.close()` against generation.
- A process-owned scheduler bounds admission before that coordinator: one generation is
  active and at most two wait, across both Binder requests and the manager self-test.
  Priority affects only waiting order and never pre-empts a native call. Current v1
  requests all use the deterministic open-screen lane because the frozen request has no
  trusted execution-context field.
- Each callback Binder and in-flight record exists before scheduler submission.
  Cancellation or Binder death before/during synchronous registration either prevents
  admission or removes the admitted entry; terminal scheduler state releases that record
  and its death recipient exactly once.
- `onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)` first invalidates the process-work epoch,
  then reaches and cancels the foreground service's registered transfer Job, preserving
  resumable partial bytes, and finally cancels installed-only prewarm. A pre-trim
  preparation ticket cannot construct the engine afterward; coordinated unload remains
  conditional on an engine already existing. Paying a reload is better than having the
  process killed mid-generation.

Engine preparation and model acquisition are separate types. `LlmEngine.prepare()` and
`generate()` inspect only compatible artifacts already installed on disk. The Binder
service, authorized prewarm, status calls, and manager self-test hold only that interface,
so none can reach `ModelStore.ensureAvailable()`. Missing artifacts fail immediately as
frozen v1 `MODEL_NOT_READY`, without entering the transfer mutex or waiting behind an
owner download.

Only the manager's explicit action can start the private foreground transfer service. The
service owns the actual acquisition Job, coalesces repeated starts without widening their
network policy, and downloads at most the preferred artifact when no compatible artifact
exists. It stops after verified atomic promotion; installed-only loading remains a separate
action and acquisition does not iterate the backend fallback list.

Every service instance draws session IDs from one process-wide monotonic source. A started
transfer retains its session, foreground notification, and status collector after ordinary
owner, policy, or trim cancellation until ModelStore releases file ownership and publishes
an exact terminal storage snapshot. Cancellation and verified promotion share a commit
arbiter: cancellation that claims first prevents promotion; promotion that claims first
finishes as committed or failed and cannot be relabelled cancelled.

The ID of the last build that initialized successfully is persisted in private app
preferences. On process recreation, a still-installed compatible proven fallback is tried
before other installed compatible candidates. Missing candidates are excluded from engine
preparation entirely. A missing artifact is not a backend failure and can never become
`UNSUPPORTED_DEVICE`; a backend failure may fall through only to another already-installed
compatible artifact. Neither failure starts a fallback download.

A fresh `Conversation` is created per request. Conversations are cheap and this keeps
state from leaking between the two client apps. Its LiteRT configuration has a hard
service-owned output-token ceiling, followed by terminal word-count validation; prompt
instructions are not treated as enforcement.

## Why inference is not a foreground service

Generation is **not** wrapped in a foreground service. Promoting the bound inference
service is denied whenever the calling
client is itself in the background, because the system evaluates the *binding client's*
eligibility and then throws `ForegroundServiceStartNotAllowedException` into *this*
process, where the client cannot catch it. The `BIND_AUTO_CREATE` binding only makes this
process rank at least as high as its client, so while the client is in the background Android
can freeze or kill it in the middle of a request. A client that wants a guarantee runs its
own foreground service around the call, and that state propagates over the binding.

Model transfer is different: it begins only from the owner's visible LocalLLM action, uses
a separate non-exported `foregroundServiceType="dataSync"` service, and stops immediately
after verified atomic promotion. It never hosts generation or model initialization. See
`docs/DECISIONS.md`.

## Model selection

`ModelCatalog.defaultFor(board)` inspects `Build.SOC_MODEL`. A chipset-specific NPU build
is preferred when it matches, because it is both faster and easier on the battery than
the GPU path; otherwise the portable GPU build is used. Every build is pinned to a
SHA-256 taken from the HuggingFace LFS metadata and verified after download.

## Model acquisition durability

Acquisition is an explicit owner-started manager action. The visible tap immediately starts
a non-exported `dataSync` foreground service; its service scope owns the real acquisition
Job, so closing or recreating the screen does not cancel it. Repeated starts share the
active run and cannot turn a Wi-Fi-only run into a metered one. `START_NOT_STICKY`, null or
retry intent rejection, and a five-hour app deadline ensure process death or Android 15's
data-sync timeout never restarts hidden network work. The service stops after verified
atomic promotion and does not keep the data-sync lifetime open for model initialization.
On a platform `dataSync` timeout it first requests normal exact-settlement cancellation,
then forces foreground/session cleanup after a fixed two-second grace if that same session
is still active. The process-wide session ID and ModelStore mutex fence late callbacks and
file work from a recreated service. Ordinary cancellation has no watchdog and waits for
ModelStore's terminal snapshot.

Default admission requires one exact active Android `Network` with `VALIDATED`, `INTERNET`,
`NOT_METERED`, and Wi-Fi transport. The one-run override relaxes only the final two checks.
OkHttp uses that network's socket factory and DNS with transparent retry disabled. The
one-way lease revalidates each bounded 200/206 operation and atomically registers each
created call under the same fence; invalidation synchronously cancels every call registered
by the run. Default-network or capability loss therefore cannot create a later request or
transparently migrate the active request. A retained complete partial takes a local-only
verification/promotion path and does not acquire a network lease. Reconnection never
resumes automatically; a later explicit owner action uses ModelStore's partial.

Critical trim first invalidates the preparation epoch, then synchronously cancels the
service-owned Job through a process registry, and finally cancels installed-only prewarm.
This keeps transfer ownership out of application scope while preserving the existing
preparation epoch fence.

One coroutine-owned transfer coordinator serializes download, deletion, and pruning
mutations. Cancelling a transfer immediately cancels its active OkHttp call, including a
blocked connection or body read, then retains every safely written partial byte. A delete
request cancels the matching transfer, waits for file ownership to be released, and only
then removes the installed and partial artifacts; concurrent requests cannot write the
same partial independently.

Pruning is best-effort for ordinary filesystem failures, but never for coroutine
cancellation. Cancellation while pruning waits for ownership propagates through engine
preparation, which closes the just-created native engine instead of publishing a cancelled
load as ready.

Resume requests pin and validate `Content-Range`, accept multiple bounded 206 chunks with
strict forward progress, recover once from HTTP 416, and cap both response count and total
bytes. Space checks charge only the bytes still missing plus fixed headroom. Network,
HTTP/range, storage, incomplete body, checksum, and promotion failures remain separate
typed causes for later service-level classification. Progress is coalesced to changed
integer percentages while retaining monotonic initial and terminal states. UI progress and
retained-file length are distinct from cumulative transfer cost: every successfully read
HTTP response-body byte is counted, even if a later size check rejects it, the partial is
rolled back, or a server ignores `Range` and truncates before redownloading.

A complete partial is SHA-256 verified before promotion. Promotion uses an atomic
same-volume replacement, so the previous known-good target remains installed until its
replacement is both complete and verified. Cancellation or out-of-memory during
verification/promotion preserves the recoverable partial and never converts an
`OutOfMemoryError` into an ordinary acquisition failure.
The installed-target existence/length postcondition is inside the promotion commit fence,
so a no-op or malformed promoter is a storage failure rather than a false completion.

Public status has two explicit owners. Native runtime status is durable; active owner
acquisition is a temporary overlay while the runtime is unloaded. A concurrent client
missing-model failure therefore cannot erase download progress, and acquisition completion
after atomic promotion cannot overwrite `INITIALISING` or `READY` published by a client
that already observed the new artifact.

## What is deliberately absent from version one

- No chat UI. LocalLLM is infrastructure; its screen manages the model.
- No analytics computation. Clients compute their own statistics.
- No network use beyond the model download.
- No storage of prompts or generated text. Nothing is persisted between requests.
