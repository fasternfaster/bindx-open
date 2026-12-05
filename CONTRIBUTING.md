# Contributing to BindX Open

Thank you for your interest in contributing to the BindX Open SDK and AIDL specification!

## Prerequisites

- Android Studio Ladybug (2024.2+) or higher
- JDK 17
- Android SDK API 36

## Build & Test

```bash
# Run unit tests across :spec, :sdk, and :sdk-ui
./gradlew testDebugUnitTest

# Assemble a reference sample APK (requires the BindX daemon on-device to run inference)
./gradlew :sample-chat:assembleDebug
```

To test on a device or emulator, install the **BindX** runtime daemon (`org.bindx.runtime`) via the [Google Play Closed Beta](https://groups.google.com/g/bindx-testers) or build it from [`fasternfaster/bindx-platform`](https://github.com/fasternfaster/bindx-platform).

## AIDL & IPC Contracts

Changes under `:spec` (`org.bindx.core.*`) define the Binder IPC boundary between third-party apps and the BindX daemon. Any AIDL or parcelable changes must remain synchronized with `fasternfaster/bindx-platform`.

## Submitting Pull Requests

1. Fork the repository and create a branch from `master`.
2. Use Conventional Commits (`feat(...)`, `fix(...)`, `docs(...)`, `refactor(...)`, `test(...)`).
3. Ensure `./gradlew testDebugUnitTest` passes before opening a PR against `master`.

## License & Security

- Contributions are licensed under the **Apache License, Version 2.0** (see [LICENSE](LICENSE), Section 5).
- Please report security vulnerabilities privately—see [SECURITY.md](SECURITY.md).
