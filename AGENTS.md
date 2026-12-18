# AGENTS.md — SoftseedKotlin

Native Kotlin port of the Softseed photo editor (source of truth: `../softseed/MIGRATION_SPEC.md`).
Read `MIGRATION_SPEC.md` first; it is the approved spec for tools, maths, palette and behaviour.

## Hard rules

- **Pure Kotlin + Jetpack Compose + Material 3.** No NDK, no CMake, no RenderScript, no Kotlin/JS wrappers,
  no heavyweight image-processing SDKs, no Android Studio project files, no emulators/AVDs.
- `compileSdk = 36`, `targetSdk = 36`, `minSdk = 33`. AGSL `RuntimeShader` is the rendering core.
- Keep the Gradle heap at **`-Xmx2048m`** (8 GB machine). Never raise it above 2 GB.
  Global limits live in `%USERPROFILE%\.gradle\gradle.properties`; do not duplicate or override them here.
- If the scaffold uses **AGP 9.x**, Kotlin is built in — do **not** apply `org.jetbrains.kotlin.android`.
- The Expo app in `../softseed` is **read-only reference**. Never edit, move or delete anything there.
- Never reuse the names "Snapseed"/"Google" or their assets. The app is **Softseed**.

## Build / run / test

```powershell
android build :app                  # debug build (root has no application plugin, so target :app)
android build :app -- :app:assembleRelease   # release build (R8 + shrinkResources)
android build :app:testDebugUnitTest
android run :app                   # install + launch on the connected device
android layout --pretty            # inspect the current screen
android screen capture --annotate --output=ui_check.png
```

Do not pipe `android build` through `Select-Object`: the Gradle daemon inherits the pipe handle and
keeps the shell waiting after the build has finished. Let it print directly (or use `cmd /c ... > file`).

Fallback if a CLI flag differs: `.\gradlew.bat assembleDebug`, `.\gradlew.bat testDebugUnitTest`,
`.\gradlew.bat assembleRelease`.

Device: physical OPPO A74 5G (Android 13 / API 33) over wireless debugging. Use `adb devices` first.
Installed SDK packages are only platform-tools, `platforms/android-36`, `build-tools/36.0.0` — do not
require anything else.

## End of every session

```powershell
.\gradlew.bat --stop
```

Frees the Gradle daemon (~1–2 GB) on this 8 GB machine.

## Working style

- Never leave the tree non-building between milestones; commit after each milestone.
- Verify before claiming: run the build/tests and read the output. Report real numbers, not expectations.
- Keep the non-destructive model: layers → immutable snapshots → O(1) undo/redo and instant before/after.
- No per-frame allocations in the render path; update uniforms only.
- No placeholders, no TODO-only functions, no fake sliders. If something is an approximation
  (healing, expand, portrait, head pose), implement it on-device and document the limitation.
- On-device only: no analytics, no network, no INTERNET permission.
