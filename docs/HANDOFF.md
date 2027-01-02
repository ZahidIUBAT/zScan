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
| CI | GitHub Actions (HotPic-style): debug + signed release APKs, checksums, source zip; GitHub Release on `v*` tag; private key via `ZSCAN_KEYSTORE_*` secrets, bundled public CI key as fallback |

Why not fork the alternatives (researched in `docs/Redmi-Scanner-Research-Report.md`):
**FairScan** is a great Kotlin/CameraX/OpenCV reference but is **GPLv3**; **OSS-DocumentScanner** is
MIT but a NativeScript fork with manually managed native libs — painful in CI.

## 3. Current state — implemented and verified

`./gradlew assembleDebug` completed with **BUILD SUCCESSFUL** on this exact source (~51 MB APK;
`arm64-v8a` + `armeabi-v7a`, contains `libopencv_java4.so`, 4 dex files). No prebuilt APK is kept
in the repo — GitHub Actions builds and publishes them (see §4). See
`docs/BUILD-VERIFICATION.md` for the original verification details.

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

Since refined to v0.2.0 (Genius-Scan-style, inspired by OpenScanner's feature set but
implemented independently — that project is GPL-3.0): live edge-detection overlay with
stability-based auto-capture, draggable-corner crop editor with live warped preview,
non-destructive per-page edits (quad/rotation/filter/brightness/contrast/details)
persisted across restarts, shadow-flattening quality enhancement, EXIF-fixed decoding,
and offline OCR (Tesseract4Android, `eng` LSTM bundled) producing searchable PDFs.

v0.3.0 completes the remaining feature list: multi-document sessions (named
documents under `filesDir/docs/<id>/`, legacy layout auto-migrated), ink
annotations + signatures in the editor (strokes normalized to the rendered
page, burned in at render), Bengali OCR (`ben.traineddata` bundled,
initialized as `eng+ben`), and JPG export to `Pictures/zScan`. The PDF file
name now embeds the sanitized document title.

v0.4.0 adds the last roadmap item, PDF/A-1b export: `PdfAWriter` appends an
incremental update to the PdfDocument bytes with XMP metadata
(`pdfaid:part=1`, conformance B), a synced Info dictionary, and a sRGB
OutputIntent (embedded ICC profile). The upgrade is structural — it cannot
fix non-embedded resources — but PdfDocument's output (JPEG images, subset
embedded OCR font) already satisfies the content rules. Formal validation is
automated in CI: `.github/workflows/pdfa-validation.yml` runs veraPDF 1.30.4
(flavour 1b) on a sample upgraded by the app's own `PdfAWriter` from the
fixture in `app/src/test/resources/pdfa-base.pdf` (regenerate with
`tools/make-pdfa-fixture.py`). The first veraPDF run (0.4.1 fixes) caught
three issues: PDF/A-1 requires the OutputIntent ICC profile to be version
< 3.0, so the embedded profile is now a hand-built ICC v2.1 sRGB profile
(1016 bytes, colorimetrically identical to the lcms v4 one); Info
`/Creator` must be mirrored by XMP `xmp:CreatorTool`; and stream framing
needs an EOL before `endstream` (rule 6.1.7 — Skia complies, the ReportLab
test fixture originally did not and is now normalized by the generator).

That completes the roadmap: nothing from it remains unimplemented.

## 4. How to build

Requirements: JDK 17, Android SDK platform 34, build-tools 34.0.0.

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
```

Low-RAM machines (≤2 GB) need constrained settings — see `AGENTS.md` or
`docs/BUILD-VERIFICATION.md`. Expect a first build of 10–20 minutes on 2 cores (dependency download
plus D8 over the 113 MB OpenCV AAR).

CI mirrors the owner's other projects (HotPic Browser / zTube): pushing to `main` runs
`.github/workflows/android.yml` → artifacts `zScan-<version>-{debug,release}.apk` +
`SHA256SUMS.txt` + `zScan-v<version>-Source.zip`; tagging `v*` additionally publishes a GitHub
Release with the same files. The version comes from `BUILD_VERSION.txt`. Signing: set repository
secrets `ZSCAN_KEYSTORE_BASE64`, `ZSCAN_KEYSTORE_PASSWORD`, `ZSCAN_KEY_ALIAS`, `ZSCAN_KEY_PASSWORD`
for a private key — without them CI signs with the bundled public sideload key
`signing/zscan-ci-keystore.p12` (alias `zscan`, password `zscanci`) so builds install as updates.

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
| `BUILD_VERSION.txt` | version name + version code (single source of truth) |
| `signing/zscan-ci-keystore.p12` | bundled public CI signing key (fallback; see §4) |
