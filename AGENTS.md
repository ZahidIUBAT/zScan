# AGENTS.md — zScan

Read this first. It tells you what this project is, what state it is in, and how to build it.

## What this is

**zScan** — an Android document scanner (Kotlin + Jetpack Compose) for a **Xiaomi Redmi Note 13
Pro 5G running Chinese HyperOS 3**, which may not have Google Play Services. It scans pages with
CameraX, auto-detects/straightens the page with OpenCV, and exports multi-page PDFs on device.
OCR is planned for a later version. There are **no Google Play Services dependencies** and there
must not be any.

- App name: `zScan` · applicationId / namespace: `com.zahid.scan`
- minSdk 26 · targetSdk 34 · compileSdk 34 · JDK 17
- Kotlin 2.0.20 · AGP 8.5.2 · Compose BOM 2024.09.00 · CameraX 1.3.1 · OpenCV `org.opencv:opencv:4.12.0`

## Current state

- v1 is **implemented and compiled successfully** (`BUILD SUCCESSFUL`). A debug APK built from the
  original source is recorded by `build-output/SHA256SUMS.txt` (the binary is not in Git).
- Published to GitHub. `.github/workflows/android.yml` follows the same shape as the owner's Hpic
  and zTube workflows: source-layout guards, version from `BUILD_VERSION.txt`, JDK 17 + Gradle 8.7
  + SDK 34, `assembleDebug assembleRelease testDebugUnitTest`, aapt/apksigner verification,
  renamed APKs with `SHA256SUMS.txt`, a versioned source ZIP, a build log, and a `release` job
  that publishes everything to a GitHub Release on `v*` tags.
- Release APKs are signed with the bundled public sideload key `signing/zscan-ci-keystore.p12`
  (`zscanci` / `zscan`), so every CI/local build installs as an update. Repository secrets can
  override it.
- OCR, manual crop adjustment, and page reordering are **not** implemented (see roadmap).

## Build

```bash
export ANDROID_HOME=/path/to/android-sdk   # platform 34 + build-tools 34.0.0 installed
./gradlew assembleDebug assembleRelease
# -> app/build/outputs/apk/{debug,release}/app-*.apk
```

On a low-RAM machine (≤2 GB), use:

```bash
./gradlew --no-daemon -Dorg.gradle.jvmargs="-Xmx800m -XX:MaxMetaspaceSize=320m -XX:+UseSerialGC -XX:TieredStopAtLevel=1" \
  -Dkotlin.compiler.execution.strategy=in-process -Dkotlin.incremental=false -Dorg.gradle.workers.max=1 assembleDebug
```

Do not push to a remote or add credentials unless the human explicitly asks.

## Key details that are easy to get wrong

1. **OpenCV must be the official Android AAR** (`org.opencv:opencv:4.12.0` from Maven Central). The
   `org.openpnp:opencv` artifact has no Android `.so` files and will fail at runtime. Native loader
   entry point in 4.12.0 is `OpenCVLoader.initLocal()`.
2. **`org.opencv.core.Point` has no `distance()` method.** Use the `dist()` helper in
   `ImageEnhancer.kt`.
3. **Xiaomi's document scanner cannot be reused.** It is internal to `com.miui.camera` with no
   public intent/SDK, and only writes JPGs. `XiaomiScanner.kt` does best-effort intent probing and
   must always degrade gracefully to the built-in engine.
4. **Everything must degrade gracefully without OpenCV** — `ImageEnhancer` falls back to
   `ColorMatrix` processing if the native library fails to load.
5. **`BUILD_VERSION.txt` is the version source of truth** (name on line 1, code on line 2). The
   Gradle build reads it; CI passes `-PappVersionName` / `-PappVersionCode` overrides and checks
   the resulting APK with `aapt dump badging`. Bump it whenever you cut a release.
6. **Don't replace the sideload key.** `signing/zscan-ci-keystore.p12` is public on purpose; a new
   certificate means "App not installed" when users update by sideloading. Use a private keystore
   via secrets/`-PzscanKeystoreFile` only if you intend to change the signing identity.

## Where things are

```
app/src/main/java/com/zahid/scan/
  MainActivity.kt      activities + theme + ZScanApp entry + ShareTargetActivity + share-sheet parsing
  App.kt               Compose UI: page grid, import, PDF creation, Xiaomi button, snackbars
  CameraScanScreen.kt  CameraX preview, permission flow, capture -> processing -> page file
  ImageEnhancer.kt     Canny/contour quad detection, warpPerspective, CLAHE / adaptive threshold
  PdfCreator.kt        PdfDocument -> MediaStore Downloads/zScan (A4/Letter), preview bitmaps
  ScanSession.kt       page list (SnapshotStateList) backed by JPEGs in filesDir/pages
  XiaomiScanner.kt     HyperOS document-mode probing (explicit components, actions, capture fallback)
app/src/main/res/       adaptive icon, colors, strings, theme
.github/workflows/android.yml  Hpic-style CI: guards, versioning, signed APKs, artifacts, release on v* tag
BUILD_VERSION.txt      version name + code, read by Gradle and CI
tools/check_sources.py pre-Gradle layout / no-GMS / wrapper-hash guards
signing/               public CI sideload keystore (PKCS#12)
docs/                  handoff + build verification + research report
build-output/          checksum of the original prebuilt debug APK
```

## Roadmap (in priority order)

1. OCR with Tesseract4Android (`cz.adaptech.tesseract4android`) — fully offline, no GMS — and a
   searchable PDF text layer.
2. Manual crop: draggable corner handles after capture, re-warp on confirm.
3. Page reorder (drag) and per-page filter switching after capture.
4. PDF/A export, multi-document sessions, filename templates.

## License

Undecided by the project owner. If code is reused from FairScan (GPLv3) or OSS-DocumentScanner
(MIT), the license choice is constrained — ask before copying code from those repos.
