# Contributing to Lecturn

Thanks for your interest! Bug reports, ideas and pull requests are all welcome.

## Reporting bugs

Open an issue using the bug report template. It helps a lot to include the app version, your device and the book format and source (Grimmory, an OPDS server or an imported file).

Please don't post passwords, tokens or private server addresses in issues.

## Building

You need JDK 17 or newer and the Android SDK (compileSdk 36).

```sh
./gradlew :app:assembleDebug
```

Debug builds install alongside release builds as `com.zakjholt.lecturn.debug`.

## Pull requests

- Keep changes focused: one fix or feature per PR.
- Match the existing Kotlin style (`kotlin.code.style=official`).
- CI builds a debug APK for every pull request; make sure it passes.
- By contributing, you agree that your contributions are licensed under the GPL-3.0, the same license as the project.
