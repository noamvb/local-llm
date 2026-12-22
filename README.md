# LocalLLM

LocalLLM is a personal Android app that holds an on-device language model and lends it
to the owner's other apps. Cannsheet Mobile and Poop Schedule send it statistics they
have already calculated, and it sends back a short written summary. No data leaves the
phone, and the model runs with no network connection once it has been downloaded.

- Application ID: `com.noamv.localllm`
- Minimum Android version: Android 12 (API 31)
- Target SDK: Android 16 / API 36
- Runtime: [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) 0.16.1
- Model: Gemma 4 E2B instruction-tuned, Apache 2.0

Dictation (v3):
- Runtime: whisper.cpp (vendored under `third_party/whisper.cpp` at da54572) for audio transcription; resident LiteRT-LM for JSON structuring
- Models: Whisper base.en (default), small.en; resident Gemma 4 E2B
- Structuring: resident Gemma 4 E2B via LiteRT-LM constrained JSON
- Contract: `IDictationServiceV3` for transcription and structuring (see `docs/API_CONTRACT.md`)

## Why this exists as a separate app

A 2 GB model cannot be bundled into each tracker app. Hosting it once and exposing it
over a bound service means one download, one copy in memory, and one place to change the
model. It also keeps the tracker apps free of any inference dependency.

## How the pieces fit

```
Poop Schedule    ──┐
Cannsheet Mobile ──┼── AIDL bound service ──▶ LocalLLM ──┬──▶ LiteRT-LM ──▶ Gemma 4 E2B
Inbox (dictation)──┘   (signature-gated)                 │                (on-device)
                                                         └──▶ whisper.cpp ──▶ Whisper base.en
                                                                              (on-device)
```

Clients send **facts**, never rows. Every number is computed by the client before the
request is made; the model's only job is to turn those facts into sentences. See
`docs/API_CONTRACT.md` for the reasoning and the full request shape.

## Model storage

The owner downloads the model explicitly from the LocalLLM manager screen. The visible tap
starts a private `dataSync` foreground service, which owns the actual transfer even if the
manager screen closes. Its default policy requires the same validated, internet-capable,
unmetered Wi-Fi network for the entire transfer. A confirmation permits mobile or metered
data for that transfer only; it is never saved as a global bypass. The approved Android
`Network` is pinned into OkHttp; a lease-bound call factory atomically fences every HTTP
call and synchronously cancels registered calls when eligibility is lost. A network change
therefore stops the run while preserving resumable partial bytes. A retained complete
partial can still be verified and atomically promoted without requiring a network.

Client status, prewarm, self-test, and generation paths use installed artifacts only and
never initiate or resume a network transfer; a client request made before installation
receives `MODEL_NOT_READY`. The foreground service is non-sticky and stops after SHA-256
verification and atomic installation, so process death cannot silently restart a download.
Cancellation retains foreground/session ownership until ModelStore reports exact terminal
disk state; Android's `dataSync` timeout additionally forces that exact service session to
stop after a two-second app watchdog. A process-monotonic session ID fences any later disk
settlement from a newly recreated service.
Loading the installed model is a separate network-free manager/client action.
The artifact comes from a fixed revision of the public, ungated
[litert-community](https://huggingface.co/litert-community) HuggingFace repositories and is
verified against a known SHA-256 before it is used. It is stored in internal app storage
under `files/models`, is excluded from backup, and is removed when the app is uninstalled.

| Build | Size | Backend |
| --- | --- | --- |
| `gemma-4-E2B-it-gpu` | 2.01 GB | GPU, portable |
| `gemma-4-E2B-it-npu-sm8750` | 3.02 GB | NPU, Snapdragon 8 Elite only |
| `gemma-4-E2B-it` | 2.59 GB | CPU |
| `gemma-4-E4B-it-gpu` | 2.97 GB | GPU, larger and slower |

The app picks the NPU build automatically when it detects a matching chipset, and the
portable GPU build otherwise.

## Releases

Signed APKs are published as releases on this repository for installation through
Obtainium. Publishing in-repo means the built-in `GITHUB_TOKEN` is sufficient and no
personal access token is involved; the repository is public so Obtainium can read them.
This differs from Poop Schedule and Cannsheet, which keep private source and publish to a
separate public releases repository.

Publication is triggered only by pushing a `v*` tag, and `release-apk.yml` refuses to
publish unless the exact tagged commit already has a completed, successful **push-to-main**
run of "LocalLLM PR checks" with both jobs green. A green pull-request run does not
qualify. The tag must also be the current tip of `main`, `versionName` must equal the tag
with `v` stripped, and `versionCode` must exceed the published release's.

The signing keystore lives only in the `RELEASE_KEYSTORE_BASE64` repository secret and on
the owner's machine. It is never committed. Losing it means LocalLLM can never be updated
in place again.

## Build

Requires JDK 17 and Android SDK Platform 36.1.

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew assembleDebug
```

## Integrating a client app

LocalLLM owns the canonical version-one client. Copy it with the checked procedure rather
than selecting files by hand:

```bash
bash scripts/localllm_v1_client.sh copy /absolute/path/to/client-repository
bash scripts/localllm_v1_client.sh check /absolute/path/to/client-repository
```

The command replaces the whole client tree (v1, v2 and v3 AIDL, client and contract
subtrees, so every consumer carries identical bytes), copies this script into the
consumer's `scripts/`, and writes `app/localllm-v1-client.provenance` with the LocalLLM
commit and canonical source digest. It refuses to copy when the canonical source, checked
digest, or host-side copies differ from `HEAD`.
Consumer CI runs `bash scripts/localllm_v1_client.sh verify`, which fails offline when the
vendored files no longer hash to the provenance digest (a hand edit), and
`bash scripts/localllm_v1_client.sh behind <LocalLLM clone>`, which only warns when
LocalLLM main has moved on. Cannsheet, Poop Schedule and Inbox are wired this way. LocalLLM itself
runs `check-local` in CI so its service-side AIDL/contract copy and checked
`client/V1_SOURCE_SHA256` cannot drift. The consuming module also needs `aidl = true` in
its `buildFeatures` and the permission and `<queries>` entry described at the top of
`client/src/main/java/com/noamv/localllm/client/LocalLlmClient.kt`.

Use `LocalLlmClient.generateEvents()` for typed `Progress`, replaceable `Draft`, terminal
`Complete`, and terminal `Failure` events. The terminal `Complete.text` is authoritative.
The deprecated `generate()` wrapper deliberately emits only that terminal text, exactly
once, so existing Cannsheet and Poop Schedule collectors that append strings remain safe
when they vendor the hardened client. The helper authenticates the LocalLLM release
signing lineage and the pinned `com.noamv.localllm.service.InferenceService` component
before every bind, then negotiates the API version on that same connection. The canonical
tree is compiled at the oldest current consumer level, API 24; on Android versions below
the host's API-31 minimum it fails closed as unavailable before using newer signing APIs.

The inference permission uses `signature|knownSigner`, so a client is granted access if
it is signed either by LocalLLM's own key or by a certificate listed in
`app/src/main/res/values/known_signers.xml`. The three apps in this family are signed by
three different keys, so that list is what makes the permission work at all — adding a new
client means adding its certificate digest and shipping a new LocalLLM.

The service also maintains an exact runtime package-plus-signer allowlist. Adding a client
therefore requires both its published certificate and its production application ID; a
self-declared request `clientId` never grants access.

**LocalLLM must be installed before the clients**, because Android only grants a
signature-level permission if the app defining it is already present.
