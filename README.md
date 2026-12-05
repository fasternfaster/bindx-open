# BindX Open SDK & Specification

Open-source client library, Compose UI helpers, and AIDL contracts for **BindX**, the shared on-device AI runtime for Android.

- **Website & Developer Guide:** [www.bindx.dev](https://www.bindx.dev/) · [www.bindx.dev/developers](https://www.bindx.dev/developers)
- **Runtime Daemon & Apps:** [fasternfaster/bindx-platform](https://github.com/fasternfaster/bindx-platform) (GPL-3.0)

## Modules

| Module | Maven Central Coordinate | Description |
| :--- | :--- | :--- |
| `:spec` | `dev.bindx:spec:1.0.0` | AIDL protocol (`org.bindx.core.IBindXService`) and parcelable contracts |
| `:sdk` | `dev.bindx:client:1.0.0` | Kotlin coroutine & `Flow` client (`org.bindx.client.BindXClient`) with auto-reconnection |
| `:sdk-ui` | `dev.bindx:client-ui:1.0.0` | Jetpack Compose onboarding, capability check, and audio/image playground helpers |
| `:sdk-vad` | — | On-device Silero VAD helper (`org.bindx.client.vad.SileroVad`) |
| `:sample-chat` | — | Reference text & vision chat app with live context gauge |
| `:sample-image` | — | Reference on-device image generation app |
| `:sample-stt` | — | Reference batch, file, and streaming speech-to-text app |
| `:sample-tts` | — | Reference neural text-to-speech app |

## Prerequisites (Install BindX Runtime)

Apps using `BindXClient` talk over Binder IPC to the **BindX** runtime daemon (`org.bindx.runtime`) installed on the user's Android device:

1. **Join the Google Play Closed Beta:**
   - Join the [`bindx-testers` Google Group](https://groups.google.com/g/bindx-testers) (required to unlock Play beta access).
   - Opt in & install on Google Play: [BindX](https://play.google.com/apps/testing/org.bindx.runtime) · [BindX Manager](https://play.google.com/apps/testing/org.bindx.manager) · [Spoke Chat](https://play.google.com/apps/testing/org.bindx.chat).
2. **Or build from source:** Follow [`bindx-platform`](https://github.com/fasternfaster/bindx-platform) to build and sideload `:bindx-service` and `:bindx-ui`.

## Quickstart

### 1. Add Dependencies

Ensure `mavenCentral()` is in your repositories, then add:

```kotlin
dependencies {
    implementation("dev.bindx:client:1.0.0")

    // Optional: Jetpack Compose onboarding & missing-service helpers
    implementation("dev.bindx:client-ui:1.0.0")
}
```

### 2. Declare `<queries>` for Android 11+ (`1.0.0`)

For `dev.bindx:client:1.0.0`, add package visibility to your app's `AndroidManifest.xml` so Android 11+ (API 30+) can detect and bind to BindX:

```xml
<queries>
    <package android:name="org.bindx.runtime" />
    <package android:name="org.bindx.manager" />
</queries>
```

### 3. Connect & Stream Inference

```kotlin
import org.bindx.client.BindXClient
import org.bindx.core.Modality

val connection = BindXClient.connect(
    context = this,
    requestedModalities = setOf(Modality.TEXT_LLM),
    onReady = { client ->
        lifecycleScope.launch {
            client.prompt(
                text = "Explain quantum computing in one sentence."
            ).collect { token ->
                print(token)
            }
        }
    },
    onError = { error ->
        // Handle missing BindX runtime or connection errors
    },
)

// When tearing down (e.g. onDestroy):
// (connection as? BindXClient.Companion.ReconnectingServiceConnection)?.unbind()
```

For Jetpack Compose apps, `:sdk-ui` provides `rememberBindXConnection(...)` and onboarding helpers—see [`sample-chat`](sample-chat/src/main/kotlin/org/bindx/sample/chat/MainActivity.kt) for a complete example.

## Security & License

- **Security:** Please report vulnerabilities privately—see [SECURITY.md](SECURITY.md).
- **License:** Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) for details.
