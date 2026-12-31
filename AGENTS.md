# AGENTS.md — colorCrop

Native Kotlin port of the colorCrop photo editor (source of truth: `../../antigravity/softseed/MIGRATION_SPEC.md`,
canonical maths: `../../antigravity/softseed/shared/shaders/*.glsl`, canonical params: `app/src/main/assets/tools.json`
vendored from `../../antigravity/softseed/shared/spec/tools.json`).

Read `MIGRATION_SPEC.md` first, then `PROGRESS.md` (last handoff state + 33-tool matrix).

## Hard rules

- **Pure Kotlin + Jetpack Compose + Material 3.** No NDK, no CMake, no RenderScript, no Kotlin/JS wrappers,
  no heavyweight image-processing SDKs, no Android Studio project files, no emulators/AVDs.
- `compileSdk = 36`, `targetSdk = 36`, `minSdk = 33`. AGSL `RuntimeShader` + `RenderEffect` is the rendering core.
- Keep the Gradle heap at **`-Xmx2048m`** (8 GB machine). Never raise it above 2 GB.
  Global limits live in `%USERPROFILE%\.gradle\gradle.properties`; do not override them above that.
- If the scaffold uses **AGP 9.x**, Kotlin is built in — do **not** apply `org.jetbrains.kotlin.android`.
- The Expo app in `../../antigravity/softseed` is **read-only reference**. Never edit, move or delete anything there.
  Verify `git -C ../../antigravity/softseed status` stays clean.
- Never reuse the names "Snapseed"/"Google" or their assets. The app is **colorCrop** (`app.colorcrop.editor`).
- Zero dead sliders / zero silent passthroughs: every control must visibly change preview and export pixels.
- Zero storage or `INTERNET` permissions: import via `PickVisualMedia`, export via `MediaStore`.

## Build / test / run

Run from `C:\Users\saron\Documents\Code\android\colorCrop`. **Never pipe build output**
(e.g. no `| Select-Object -Last`): Gradle inherits the pipe handle and the shell hangs forever.
Run commands unpiped in the foreground.

```powershell
.\gradlew.bat :app:testDebugUnitTest --console=plain
.\gradlew.bat :app:assembleDebug --console=plain        # or: android build :app@debug
.\gradlew.bat :app:assembleRelease --console=plain      # or: android build :app@release
```

`:\app` targets are required because the root project `colorCrop` has no application plugin
(a bare `android build` fails looking for `:assembleDebug` on root).

## Device (OPPO A74 5G, Android 13 / API 33, wireless ADB)

Serial is usually `adb-ba010f09-tqBr2c._adb-tls-connect._tcp` — confirm with `adb devices`.
`android run :app` has returned silently on the mDNS device before; use adb directly:

```powershell
adb -s <serial> uninstall app.colorcrop.editor          # only if signature conflict with an old install
adb -s <serial> install -r app\build\outputs\apk\release\app-release.apk
adb -s <serial> shell monkey -p app.colorcrop.editor -c android.intent.category.LAUNCHER 1
adb -s <serial> logcat -d -s AndroidRuntime:E
android layout --pretty
android screen capture --annotate --output=ui_check.png   # delete the PNG afterwards
```

- Installed SDK packages are only platform-tools, `platforms/android-36`, `build-tools/36.0.0`.
- Ignore the harmless `:app:stripDebugDebugSymbols` notice for `libandroidx.graphics.path.so` (NDK intentionally omitted).
- Judge smoothness and image quality on **release** builds on the phone screen, not via scrcpy.

## End of every session

```powershell
.\gradlew.bat --stop
```

Frees the Gradle daemon (~1–2 GB) on this 8 GB machine.
Update `PROGRESS.md`'s **Current Handoff State** block and commit after each verified milestone.

## Working style

- Never leave the tree non-building between milestones; commit after each milestone.
- Verify before claiming: run the build/tests and read the output. Report real numbers, not expectations.
- Keep the non-destructive model: layers → immutable snapshots → O(1) undo/redo (cap 50) and instant before/after.
- No per-frame allocations in the render path; update uniforms only.
- No placeholders, no TODO-only functions, no fake sliders. If something is an approximation
  (healing, expand smart fill, portrait, head pose), implement it on-device and document the limitation.
- On-device only: no analytics, no network, no INTERNET permission.
