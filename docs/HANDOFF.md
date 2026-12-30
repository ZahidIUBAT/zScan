# Handoff — zScan

Written for whoever picks this project up next (human or AI agent). Everything you need is in this
folder; no prior conversation is required.

## 1. The requirement

Build an Android app for a **Xiaomi Redmi Note 13 Pro 5G running Chinese HyperOS 3** that:

- uses the phone's built-in camera document/scanner mode *where possible*,
- converts captured pages into **PDFs**,
- adds **OCR** and other features later,
- builds via **GitHub Actions**.

The owner's Google Play Services is present but **disabled**, so the app must work without GMS.

## 2. The one finding that shapes everything

HyperOS's scanner (Camera → More → Documents) is **internal to `com.miui.camera`**. Xiaomi
publishes no intent action, SDK, or content-provider contract for it, and it only saves JPGs (converting
to PDF is a manual Gallery → Print → Save-as-PDF flow). Third-party apps therefore cannot "reuse" it.

Decision taken with the owner:

| Decision | Choice |
|---|---|
| Base | Fresh native Kotlin app (not a fork of FairScan/OSS-DocumentScanner) |
| Scanning engine | CameraX + OpenCV (no Google dependency) |
| Xiaomi scanner | Experimental intent probing only, never required |
| PDF | `android.graphics.pdf.PdfDocument`, A4/Letter, saved to `Downloads/zScan` |
| CI | GitHub Actions, debug APK artifact, optional signed release via secrets |

Why not fork the alternatives (researched in `docs/Redmi-Scanner-Research-Report.md`):
**FairScan** is a great Kotlin/CameraX/OpenCV reference but is **GPLv3**; **OSS-DocumentScanner** is
MIT but a NativeScript fork with manually managed native libs — painful in CI.

## 3. Current state — implemented and verified

`./gradlew assembleDebug` completed with **BUILD SUCCESSFUL** on this exact source. The resulting
APK is included at `build-output/zScan-0.1.0-debug.apk` (51 MB; `arm64-v8a` + `armeabi-v7a`,
contains `libopencv_java4.so`, 4 dex files). See `docs/BUILD-VERIFICATION.md` for details.

Implemented:

- Full-screen CameraX viewfinder + capture, runtime camera permission flow
- OpenCV page detection (Canny → contours → `approxPolyDP` → `warpPerspective`) with automatic
  corner ordering and a graceful no-OpenCV fallback
- Three output modes applied at capture time: Original, Enhance (CLAHE on L channel), B&W
  (adaptive Gaussian threshold)
- Gallery import (multi-select), image share-sheet target (`SEND` / `SEND_MULTIPLE`)
- Page grid with thumbnails and delete, page count
- Multi-page PDF export, A4 or Letter, then system share sheet
- "Xiaomi mode" button: probes explicit components, then document-scan actions, then plain stock
  capture — reports "not available" instead of crashing

Not implemented: OCR, manual crop adjustment, page reorder, post-capture filter changes, PDF/A.

## 4. How to build

Requirements: JDK 17, Android SDK platform 34, build-tools 34.0.0.

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
```

Low-RAM machines (≤2 GB) need constrained settings — see `AGENTS.md` or
`docs/BUILD-VERIFICATION.md`. Expect a first build of 10–20 minutes on 2 cores (dependency download
plus D8 over the 113 MB OpenCV AAR).

CI: pushing to `main` runs `.github/workflows/android.yml` → artifact `zScan-debug`. For signed
releases, add repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`; tagging `v*` attaches APKs to a GitHub Release.

## 5. Version pins (do not bump casually)

| Component | Version | Note |
|---|---|---|
| AGP | 8.5.2 | `kotlinOptions` DSL still works |
| Kotlin | 2.0.20 | with `org.jetbrains.kotlin.plugin.compose` |
| Compose BOM | 2024.09.00 | |
| CameraX | 1.3.1 | |
| OpenCV | `org.opencv:opencv:4.12.0` | official Android AAR; contains jniLibs for 4 ABIs |
| Gradle | 8.7 | wrapper committed |

## 6. Gotchas the next agent will hit

1. `org.opencv:opencv` — **not** `org.openpnp:opencv` (that one ships desktop natives only).
2. `OpenCVLoader.initLocal()` is the 4.12 loader; `initDebug()` is deprecated.
3. `Point` has no `distance()`; the project defines `dist(a, b)` in `ImageEnhancer.kt`.
4. `abiFilters` is limited to `arm64-v8a` + `armeabi-v7a` to keep the APK near 51 MB. Dropping to
   arm64 only roughly halves it.
5. Kotlin's `getParcelableArrayListExtra` needs an explicit expected type (`ArrayList<Uri>?`) or it
   fails type inference.
6. Capture writes a raw JPEG to `cacheDir`, processes it on `Dispatchers.Default`, then writes the
   page into `filesDir/pages` — the raw file is deleted. Bitmaps are recycled; the identity check
   `if (bitmap !== processed)` matters because the fallback path can return the input bitmap.
7. `MediaStore.Downloads` is used on API 29+; API 26–28 falls back to app-specific external files.
   This means a `Uri.fromFile` on old devices — add a `FileProvider` if sharing breaks there.

## 7. Suggested next steps

1. OCR: add `cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0`, bundle
   `eng.traineddata` in `assets/tessdata`, run recognition per page, and inject a text layer when
   building the PDF (PDFBox-Android gives you more control than `PdfDocument` here — mixing the two
   means rewriting `PdfCreator`).
2. Manual crop with draggable corners (keep the detected quad as the initial state).
3. Post-capture filter switching: store the raw page and re-run `ImageEnhancer` on demand.
4. Page reorder via `ScanSession.move` (already implemented, not wired to UI).

## 8. Files

| Path | Purpose |
|---|---|
| `AGENTS.md` | short entry point for agents |
| `docs/HANDOFF.md` | this document |
| `docs/BUILD-VERIFICATION.md` | what was built, with what tooling, and the exact result |
| `docs/Redmi-Scanner-Research-Report.md` | device/ROM/repo/API research behind the decisions |
| `README.md` | user-facing readme (features, install, publishing) |
| `build-output/zScan-0.1.0-debug.apk` | prebuilt, installable debug APK |
