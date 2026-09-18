# AGENTS.md (bindx-open)

Behavioral guidelines for working in the open-source client SDK and AIDL specification repository.

## Project Scope

`bindx-open` is the open-source Apache 2.0 repository providing:
1. **`:spec`** (`org.bindx.core`):
   - AIDL interface definitions (`IBindXService.aidl`, `IInferenceCallback.aidl`, `InferenceRequest.aidl`).
   - Core parcelable and data models (`ModelInfo`, `BindXError`, `RouteType`, `ModelTier`, `ExecutionMode`).
2. **`:sdk`** (`org.bindx.client`):
   - High-level Android client library (`BindXClient`).
   - Structured events (`InferenceEvent`: `Token`, `Routing`, `ConsentRequired`, `Complete`, `Error`).
   - Route evaluation & hardware tier mapping (`ClientOptimizationTier`, `RouteEvaluation`).
3. **`:sample-chat`**:
   - Reference consumer application showing minimal client integration.

## Relationship to `bindx-platform`

`bindx-platform` (`../bindx-platform`) consumes `bindx-open` via Gradle Composite Build:
```kotlin
includeBuild("../bindx-open") {
    dependencySubstitution {
        substitute(module("org.bindx:spec")).using(project(":spec"))
        substitute(module("org.bindx:client")).using(project(":sdk"))
    }
}
```

### Critical Rules
- **Contract Parity**: Do NOT change AIDL signatures or parcelable fields in `bindx-open` without updating the daemon implementation in `bindx-platform/bindx-service` (and vice-versa).
- **Public API Stability**: The client SDK (`BindXClient`) is the public developer-facing surface. Keep APIs ergonomic, backward-compatible, and coroutine-friendly (Kotlin `Flow`).
- **Git Separation**: Commit and verify changes independently in `bindx-open` using `git status` and git commands within `c:/Users/levst/source/repos/bindx-open`.
