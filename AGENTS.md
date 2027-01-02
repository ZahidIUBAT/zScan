# AGENTS.md — zScan

Read this first. It tells you what this project is, what state it is in, and how to build it.

## What this is

**zScan** — an Android document scanner (Kotlin + Jetpack Compose) for a **Xiaomi Redmi Note 13
Pro 5G running Chinese HyperOS 3**, which may not have Google Play Services. It scans pages with
CameraX, auto-detects/straightens the page with OpenCV, and exports multi-page PDFs on device
(searchable via offline OCR, or as PDF/A-1b archival files). There are **no Google Play
Services dependencies** and there must not be any.

- App name: `zScan` · applicationId / namespace: `com.zahid.scan`
- minSdk 26 · targetSdk 34 · compileSdk 34 · JDK 17
- Kotlin 2.0.20 · AGP 8.5.2 · Compose BOM 2024.09.00 · CameraX 1.3.1 · OpenCV `org.opencv:opencv:4.12.0`

## Current state

- **v0.4.0 is released** (see `BUILD_VERSION.txt`); the full roadmap below is
  implemented. APKs are produced by GitHub Actions — there is no prebuilt APK
  in the repo. Historical build notes: `docs/BUILD-VERIFICATION.md`.
- `.github/workflows/android.yml` follows the owner's other projects (HotPic
  Browser / zTube): version from `BUILD_VERSION.txt`, debug + signed-release
  build, `aapt`/`apksigner` verification, `SHA256SUMS.txt`, versioned source
  zip, and a GitHub Release on every `v*` tag.
- v0.2.0 adds the full Genius-Scan-style editing model: live edge-detection overlay +
  stability-based auto-capture (`CameraScanScreen`/`EdgeDetector`), a draggable-corner
  crop editor with live warped preview (`PageEditorScreen`), per-page filter +
  brightness/contrast/details + rotation + reorder, and shadow-flattening quality
  enhancement (`ImageEnhancer`). Pages are **non-destructive**: a raw capture is kept
  (`<id>_raw.jpg`) and the rendered JPEG is re-created from raw + edits on every change;
  edits persist in `filesDir/pages/index.json` and survive process death.
- OCR is implemented offline with Tesseract4Android 4.9.0 (OpenMP, via JitPack —
  see `settings.gradle.kts`): `OcrEngine` word boxes become an invisible text
  layer in `PdfCreator` when the **Searchable PDF (OCR)** toggle is on. English
  + Bengali (`eng`/`ben` LSTM traineddata, from tessdata_fast) ship in assets
  and are initialized together (`eng+ben`). OCR is best-effort — failures never
  block PDF creation.
- v0.4.0 adds **PDF/A-1b export**: `PdfAWriter` (pure JVM, unit-tested)
  appends an incremental update to the `PdfDocument` output — XMP metadata
  (`pdfaid:part=1`, conformance B, dc:title synced with the Info dict), Info
  dictionary, and a GTS_PDFA1 OutputIntent with an embedded sRGB ICC profile.
  Toggleable on the home screen; failures fall back to the plain PDF.
- v0.3.0 adds: **multi-document sessions** — `DocumentsStore` (`documents.json`)
  manages named documents, each with its own `ScanSession` under
  `filesDir/docs/<id>/pages` (the legacy `filesDir/pages` layout migrates into
  the `default` document on first run); **ink annotations + signatures** —
  freehand strokes drawn over the editor preview, stored normalized in
  `PageEdits.strokes` and burned into the rendered page by `ImageEnhancer`;
  and **JPG export** — `PdfCreator.exportJpgs` copies rendered pages to
  `Pictures/zScan`.

## Build

```bash
export ANDROID_HOME=/path/to/android-sdk   # platform 34 + build-tools 34.0.0 installed
./gradlew assembleDebug assembleRelease testDebugUnitTest
# -> app/build/outputs/apk/debug/app-debug.apk
# -> app/build/outputs/apk/release/app-release.apk  (signed, see Signing below)
```

The app version comes from `BUILD_VERSION.txt` (line 1: version name, line 2:
version code) — bump it there; `-PappVersionName` / `-PappVersionCode` override
for CI dispatch. A missing/malformed file fails the build on purpose.

On a low-RAM machine (≤2 GB), use:

```bash
./gradlew --no-daemon -Dorg.gradle.jvmargs="-Xmx800m -XX:MaxMetaspaceSize=320m -XX:+UseSerialGC -XX:TieredStopAtLevel=1" \
  -Dkotlin.compiler.execution.strategy=in-process -Dkotlin.incremental=false -Dorg.gradle.workers.max=1 assembleDebug
```

Do not push to a remote or add credentials unless the human explicitly asks.

## Signing

Release signing mirrors HotPic Browser: pass `-PzscanKeystoreFile`,
`-PzscanKeystorePassword`, `-PzscanKeyAlias`, `-PzscanKeyPassword` (CI does this
from the `ZSCAN_KEYSTORE_*` repository secrets), or nothing happens and the
build falls back to the **bundled public CI key**
`signing/zscan-ci-keystore.p12` (alias `zscan`, password `zscanci`) so every
build shares one signature and installs as an update. That key is public by
design — never present it as a private release key, and never commit a real
private keystore (`.gitignore` excludes `*.jks`/`*.keystore`).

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
5. **CI pins the Gradle wrapper JAR by SHA-256** (`cb0da675…156b8`, checked in
   `.github/workflows/android.yml`). Regenerating the wrapper means updating that
   checksum in the same commit, or CI fails before building.
6. **Quads are normalized** (`QuadNorm`, 0..1 in raw-image space, after the page's
   quarter-turn rotation). Detection, the live overlay, the crop editor and `index.json`
   all use these coords — never raw pixels. The live overlay maps them through the
   PreviewView FILL_CENTER scale/crop of the rotated analysis frame.
   Rotation is *baked* into the rendered JPEG at render time, so PDF export
   just reads rendered files.
7. **EXIF orientation is applied at decode** (`ImageEnhancer.loadScaled`). CameraX
   stores rotation in EXIF; skipping it makes portrait scans sideways. The raw file
   persisted for a page is already EXIF-fixed.
8. Feature concepts (live detection, non-destructive quad/tone edits) follow
   OpenScanner/Genius Scan, but all code here is our own — OpenScanner is GPL-3.0,
   do not copy its code into this repo.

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
  QuadGeometry.kt      normalized Pt/QuadNorm geometry + ordering/rotation (pure, unit-tested)
  EdgeDetector.kt      OpenCV quad detection (Canny + Otsu fallback, scoring, sub-pixel refine)
  PageEditorScreen.kt  crop-corner editor: drag quad, live preview, filter/tone/rotate/reorder
app/src/main/res/       adaptive icon, colors, strings, theme
app/src/test/           JVM unit tests (PdfPageSizeTest)
BUILD_VERSION.txt       version name + version code (single source of truth)
signing/                bundled public CI sideload key (fallback signing)
.github/workflows/android.yml  debug+release build, verify, checksum, source zip; release on tag
docs/                  handoff + build verification + research report
```

## Roadmap (in priority order)

All roadmap items are implemented (as of v0.4.0):

1. ~~OCR with Tesseract4Android (`cz.adaptech.tesseract4android`) — fully offline, no GMS — and a
   searchable PDF text layer.~~ ✅ English + Bengali (v0.2.0 / v0.3.0)
2. ~~Manual crop: draggable corner handles after capture, re-warp on confirm.~~ ✅ (v0.2.0)
3. ~~Page reorder (drag) and per-page filter switching after capture.~~ ✅ (v0.2.0)
4. ~~PDF/A export, multi-document sessions, filename templates.~~ ✅ (v0.3.0–v0.4.0;
   PDF/A-1b output is validated in CI by `.github/workflows/pdfa-validation.yml`,
   which runs veraPDF on a PdfAWriterTest-generated sample)

## License

Undecided by the project owner. If code is reused from FairScan (GPLv3) or OSS-DocumentScanner
(MIT), the license choice is constrained — ask before copying code from those repos.
