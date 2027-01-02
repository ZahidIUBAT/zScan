# zScan

On-device document scanner for **Xiaomi Redmi Note 13 Pro 5G (HyperOS 3, Chinese ROM)** — scan pages with the camera, straighten and clean them up, then export a multi-page **PDF**. No cloud, no accounts, no Google Play Services required.

Package: `com.zahid.scan` · minSdk 26 (Android 8.0) · targetSdk 34 · Kotlin + Jetpack Compose

---

## Download the APK

Every push to `main` builds debug + release APKs in GitHub Actions, and every
`v*` tag publishes them as a GitHub Release:

```
zScan-<version>-release.apk     signed release build — install this one
zScan-<version>-debug.apk       debug build (versionName suffixed "-debug")
zScan-v<version>-Source.zip     full source archive, builds as-is
SHA256SUMS.txt                  checksums of the APKs
```

Grab the latest from the [Releases page](https://github.com/ZahidIUBAT/zScan/releases),
or from any workflow run's **Artifacts** section. Install with
`adb install -r zScan-<version>-release.apk`, or copy it to the phone and tap it
(allow "Install unknown apps" for your file manager). Release APKs are signed with
a stable key, so each new version installs as an update over the previous one.

## What it does (v1)

| Feature | Status |
|---|---|
| Camera scanning with a full-screen CameraX viewfinder | ✅ |
| **Live** page-edge detection overlay on the preview (640px analysis stream) | ✅ |
| Auto-capture when the detected page is steady and aligned (toggleable) | ✅ |
| Automatic perspective correction (OpenCV quad detection + warp) | ✅ |
| Manual crop editor — drag the corners, live warped preview, reset to detected quad | ✅ |
| Enhancement modes: Original / Enhance (shadow flattening + CLAHE) / B&W (adaptive threshold) / Gray | ✅ |
| Per-page tone: brightness, contrast, details (sharpening), rotation, reordering | ✅ |
| Torch and rule-of-thirds grid toggles in the viewfinder | ✅ |
| Import existing images from gallery | ✅ |
| "Scan with zScan" share-sheet target for images | ✅ |
| Multi-page PDF export to `Downloads/zScan` + share sheet | ✅ |
| A4 / Letter page size | ✅ |
| Experimental "Xiaomi mode" button (probes HyperOS camera for document-scan entry points) | ✅ best-effort |
| OCR (offline Tesseract, English + Bengali) with searchable PDF text layer | ✅ toggleable, on the Create-PDF screen |
| Multiple named documents (library screen: new/open/rename/delete) | ✅ |
| Ink annotations + signatures drawn on the page (black/red/blue pen) | ✅ in the page editor |
| Export rendered pages as JPGs to `Pictures/zScan` | ✅ |
| PDF/A-1b archival export (XMP metadata + sRGB OutputIntent) | ✅ toggleable |

## Why it doesn't just "use" the Xiaomi scanner

HyperOS's document scanner lives inside `com.miui.camera` (Camera → More → Documents). Xiaomi publishes no intent, SDK or content-provider contract for it, and it only writes JPGs. zScan therefore does its own scanning (CameraX + OpenCV) and additionally *probes* the Xiaomi camera for a document entry point at runtime — if HyperOS ever exposes one, "Xiaomi mode" will use it; otherwise it reports that it's unavailable and you scan with the built-in engine.

Deeper background: see [`docs/Redmi-Scanner-Research-Report.md`](docs/Redmi-Scanner-Research-Report.md).

## Documentation

| File | Contents |
|---|---|
| `AGENTS.md` | entry point for AI agents / new contributors: state, build, gotchas |
| `docs/HANDOFF.md` | full handoff: requirement, decisions, what works, what's next |
| `docs/BUILD-VERIFICATION.md` | build result, tooling versions, bugs found and fixed |
| `docs/Redmi-Scanner-Research-Report.md` | research on HyperOS scanner, ML Kit, FairScan vs OSS-DocumentScanner |

## Project layout

```
app/src/main/java/com/zahid/scan/
  MainActivity.kt      # activity setup, theme, ZScanApp entry, ShareTargetActivity
  App.kt               # Compose UI: page list, import, PDF creation, Xiaomi button
  CameraScanScreen.kt  # CameraX preview + capture + processing
  ImageEnhancer.kt     # OpenCV quad detection, warp, enhancement (with graceful fallback)
  PdfCreator.kt        # PdfDocument -> MediaStore Downloads/zScan
  ScanSession.kt       # page list + non-destructive edits, persisted (raw + rendered JPEGs)
  XiaomiScanner.kt     # best-effort HyperOS document-mode intent probing
  QuadGeometry.kt      # normalized quad geometry (pure Kotlin, unit-tested)
  EdgeDetector.kt      # OpenCV page detection: stills + live viewfinder frames
  PageEditorScreen.kt  # crop editor: draggable corners, live preview, tone controls
app/src/test/java/com/zahid/scan/
  PdfPageSizeTest.kt   # JVM unit tests (run by CI via testDebugUnitTest)
  QuadGeometryTest.kt  # quad ordering/rotation/area math
BUILD_VERSION.txt      # version name (line 1) + version code (line 2) — bump here
signing/               # bundled public CI sideload key (see "Release signing")
```

## Build locally

Requirements: JDK 17, Android SDK with platform 34 + build-tools 34.0.0.

The version lives in `BUILD_VERSION.txt` (version name on line 1, version code on
line 2) — bump both there; CI and local builds read it, and CI may override with
`-PappVersionName` / `-PappVersionCode`.

```bash
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew assembleDebug
# APK -> app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk

./gradlew assembleRelease   # signed with the bundled CI key (see below)
# APK -> app/build/outputs/apk/release/app-release.apk
```

## GitHub Actions & releases

`.github/workflows/android.yml` (same shape as HotPic Browser's) runs on every
push to `main`, on `v*` tags, on pull requests touching the app, and on manual
dispatch (with optional version overrides). Each run:

1. resolves the version from `BUILD_VERSION.txt` (a `v*` tag wins for the name),
2. verifies the Gradle wrapper JAR checksum,
3. builds `assembleDebug assembleRelease testDebugUnitTest`,
4. verifies each APK with `aapt` (package + version) and `apksigner`
   (signature), and checks OpenCV's `libopencv_java4.so` shipped for arm64-v8a,
5. renames the APKs to `zScan-<version>-{debug,release}.apk`, writes
   `SHA256SUMS.txt`, and packs `zScan-v<version>-Source.zip` — all uploaded as
   run artifacts. On a `v*` tag, a second job attaches them to a GitHub Release.

To publish a release: bump `BUILD_VERSION.txt`, then
`git tag v0.4.0 && git push --tags`.

### Release signing

Release builds are signed with a stable key so versions install as updates.
Two options, in priority order:

1. **Repository secrets** (private key) — Settings → Secrets and variables →
   Actions:

   | Secret | Value |
   |---|---|
   | `ZSCAN_KEYSTORE_BASE64` | base64 of your `.p12`/`.jks` keystore |
   | `ZSCAN_KEYSTORE_PASSWORD` | keystore password |
   | `ZSCAN_KEY_ALIAS` | key alias (default `zscan`) |
   | `ZSCAN_KEY_PASSWORD` | key password (default: keystore password) |

   Create one once with
   `keytool -genkeypair -v -keystore zscan-release.p12 -storetype PKCS12 -alias zscan -keyalg RSA -keysize 2048 -validity 10000`,
   then `base64 -w0 zscan-release.p12`. Never commit a private keystore —
   `.gitignore` already excludes `*.jks` / `*.keystore`.
   Locally, the same key is picked up via
   `-PzscanKeystoreFile=… -PzscanKeystorePassword=… -PzscanKeyAlias=… -PzscanKeyPassword=…`.

2. **Bundled CI key** (default) — with no secrets set, CI signs with
   `signing/zscan-ci-keystore.p12` (alias `zscan`, password `zscanci`), the same
   pattern as HotPic Browser's sideload key. Every build then shares one
   signature and installs as an update — but the key is public by design, so
   anyone could sign a malicious update. Fine for sideloading your own build;
   set the secrets above before distributing to other people.

## Notes for the Chinese HyperOS ROM

- No Google Play Services needed: nothing in zScan depends on GMS. Leave it disabled.
- OpenCV natives are bundled for `arm64-v8a` and `armeabi-v7a` (Redmi Note 13 Pro 5G is arm64), which is why the APK is ~51 MB.
- If the "Xiaomi mode" button reports unavailable, that's expected on current HyperOS 3 builds — use the built-in camera scanner.

## Roadmap

1. ~~OCR (Tesseract4Android, fully offline, no GMS) + searchable PDF text layer~~ ✅ (English + Bengali)
2. ~~Manual crop corner adjustment and page reorder~~ ✅
3. ~~Per-page filter switching after capture~~ ✅
4. ~~Multi-document sessions, filename templates~~ ✅
5. ~~Export to PDF/A~~ ✅ (PDF/A-1b)
