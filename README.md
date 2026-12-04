# BindX Open SDK & Specification

Open-source client library and AIDL contracts for **BindX: Model Binder** on Android.

## Overview

BindX allows Android applications to perform fast, on-device AI inference (text, vision, audio/TTS) through a local system daemon via Binder IPC.

- **:spec**: The AIDL protocol definition (org.bindx.core.IBindXService) defining IPC messages, streaming callbacks, and error handling.
- **:sdk**: Official Kotlin client library (org.bindx.client.BindXClient) providing coroutine-friendly Flow streams, automatic service reconnection, and lifecycle management.
- **:sample-chat**: Minimal reference chat application.

## Quickstart

### 1. Add Dependency

```kotlin
dependencies {
    implementation("org.bindx:client:1.0.0")
}
```

### 2. Connect & Stream Inference

```kotlin
val client = BindXClient(context)

lifecycleScope.launch {
    client.connect().collect { state ->
        when (state) {
            is ServiceConnectionState.Connected -> {
                // Stream tokens directly from local Model Binder
                client.promptStream(
                    prompt = "Explain quantum computing in one sentence.",
                    modelId = null // Default active model
                ).collect { token ->
                    print(token)
                }
            }
            is ServiceConnectionState.Disconnected -> { /* Handle disconnect */ }
            is ServiceConnectionState.Binding -> { /* Connecting */ }
        }
    }
}
```

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) for details.
