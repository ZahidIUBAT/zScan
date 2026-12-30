# zScan

On-device document scanner for **Xiaomi Redmi Note 13 Pro 5G (HyperOS 3, Chinese ROM)** — scan pages with the camera, straighten and clean them up, then export a multi-page **PDF**. No cloud, no accounts, no Google Play Services required.

Package: `com.zahid.scan` · minSdk 26 (Android 8.0) · targetSdk 34 · Kotlin + Jetpack Compose

---

## Prebuilt APK

A debug APK compiled from this exact source is included:

```
build-output/zScan-0.1.0-debug.apk      51 MB · arm64-v8a + armeabi-v7a
```

Install it with `adb install -r build-output/zScan-0.1.0-debug.apk`, or copy it to the phone and tap it (allow "Install unknown apps" for your file manager). It is debug-signed, so Android will warn about an unknown developer — that is expected.

## What it does (v1)

| Feature | Status |
|---|---|
| Camera scanning with a full-screen CameraX viewfinder | ✅ |
| Automatic page-edge detection + perspective correction (OpenCV) | ✅ |
| Enhancement modes: Original / Enhance (CLAHE) / B&W (adaptive threshold) | ✅ |
| Import existing images from gallery | ✅ |
| "Scan with zScan" share-sheet target for images | ✅ |
| Multi-page PDF export to `Downloads/zScan` + share sheet | ✅ |
| A4 / Letter page size | ✅ |
| Experimental "Xiaomi mode" button (probes HyperOS camera for document-scan entry points) | ✅ best-effort |
| OCR / searchable PDF | 🔜 planned |

## Why it doesn't just "use" the Xiaomi scanner

HyperOS's document scanner lives inside `com.miui.camera` (Camera → More → Documents). Xiaomi publishes no intent, SDK or content-provider contract for it, and it only writes JPGs. zScan therefore does its own scanning (CameraX + OpenCV) and additionally *probes* the Xiaomi camera for a document entry point at runtime — if HyperOS ever exposes one, "Xiaomi mode" will use it; otherwise it reports that it's unavailable and you scan with the built-in engine.

Deeper background: see `../Redmi-Scanner-Research-Report.md`.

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
  ScanSession.kt       # in-memory page list backed by JPEG files
  XiaomiScanner.kt     # best-effort HyperOS document-mode intent probing
```

## Build locally

Requirements: JDK 17, Android SDK with platform 34 + build-tools 34.0.0.

```bash
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew assembleDebug
# APK -> app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Publish to GitHub

```bash
cd zScan
git init -b main
git add .
git commit -m "zScan 0.1.0: CameraX + OpenCV document scanner with PDF export"
git remote add origin git@github.com:<your-user>/zScan.git
git push -u origin main
```

Pushing triggers `.github/workflows/android.yml` automatically; grab the APK from the run's **Artifacts** section. Tagging (`git tag v0.1.0 && git push --tags`) also attaches the APK to a GitHub Release.

### Optional release signing

Create a keystore once:

```bash
keytool -genkeypair -v -keystore release.jks -alias zscan \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 release.jks > release.jks.b64   # macOS: base64 -i release.jks -o release.jks.b64
```

Then add these **repository secrets** (Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | contents of `release.jks.b64` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | `zscan` |
| `KEY_PASSWORD` | key password |

Never commit `release.jks` — `.gitignore` already excludes it. Without these secrets the workflow still builds and uploads a **debug** APK.

## Notes for the Chinese HyperOS ROM

- No Google Play Services needed: nothing in zScan depends on GMS. Leave it disabled.
- OpenCV natives are bundled for `arm64-v8a` and `armeabi-v7a` (Redmi Note 13 Pro 5G is arm64), which is why the APK is ~51 MB.
- If the "Xiaomi mode" button reports unavailable, that's expected on current HyperOS 3 builds — use the built-in camera scanner.

## Roadmap

1. OCR (Tesseract4Android, fully offline, no GMS) + searchable PDF text layer
2. Manual crop corner adjustment and page reorder
3. Per-page filter switching after capture
4. Export to PDF/A, multi-document sessions, filename templates
