# zScan

On-device document scanner for **Xiaomi Redmi Note 13 Pro 5G (HyperOS 3, Chinese ROM)** — scan pages with the camera, straighten and clean them up, then export a multi-page **PDF**. No cloud, no accounts, no Google Play Services required.

Package: `com.zahid.scan` · minSdk 26 (Android 8.0) · targetSdk 34 · Kotlin + Jetpack Compose

---

## Get the APK

Every push is built by GitHub Actions; tagged versions are published on the
[Releases page](https://github.com/ZahidIUBAT/zScan/releases). Download
`zScan-<version>-release.apk` (signed with the bundled sideload key) or
`zScan-<version>-debug.apk`; both are ~51 MB with OpenCV natives for
`arm64-v8a` + `armeabi-v7a`, and `SHA256SUMS.txt` is attached next to them.

```bash
adb install -r zScan-0.1.0-release.apk
```

Or copy the APK to the phone and tap it (allow "Install unknown apps" for your file manager).
Android will warn about an unknown developer — that is expected for a sideloaded app.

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

## Versioning

`BUILD_VERSION.txt` in the repository root is the single source of truth: version name on line 1,
version code on line 2. Gradle reads it on every build; CI can override it with
`-PappVersionName` / `-PappVersionCode` (or the workflow-dispatch inputs). To cut a release, bump
that file, commit, and push the matching `v*` tag.

## Build locally

Requirements: JDK 17, Android SDK with platform 34 + build-tools 34.0.0.

```bash
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew assembleDebug assembleRelease
# APKs -> app/build/outputs/apk/{debug,release}/app-*.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release APK is signed with the bundled `signing/zscan-ci-keystore.p12` sideload key (password
`zscanci`, alias `zscan`), the same key CI uses, so local and CI builds install as updates. This key
is deliberately public and **must never be used to publish to an app store**. To use your own key,
pass `-PzscanKeystoreFile=... -PzscanKeystorePassword=... -PzscanKeyAlias=... -PzscanKeyPassword=...`.

## Build with GitHub Actions

`.github/workflows/android.yml` mirrors the Hpic / zTube build workflows. Every push and pull
request runs `tools/check_sources.py` (source layout, no-GMS/ML Kit rule, wrapper SHA-256),
resolves the version, sets up JDK 17 + Gradle 8.7 + Android SDK 34, and builds
`assembleDebug assembleRelease testDebugUnitTest`. APKs are verified with `aapt dump badging` and
`apksigner verify`, renamed to `zScan-<version>-{debug,release}.apk`, and published as run
artifacts together with `SHA256SUMS.txt`, a versioned source ZIP and a build log.

Pushing a `v*` tag additionally runs the `release` job, which creates the GitHub Release and
attaches both APKs, the checksums and the source archive:

```bash
# after bumping BUILD_VERSION.txt to 0.1.0
git tag v0.1.0
git push origin v0.1.0
```

```bash
# or trigger a build with a version override, no tag needed
gh workflow run android.yml -R ZahidIUBAT/zScan -f version_name=0.1.0 -f version_code=1
```

### Optional release signing override

The bundled sideload key is enough for sideloading. If you want CI to sign with a private key
instead, create a PKCS#12 keystore and add these **repository secrets** (Settings → Secrets and
variables → Actions):

```bash
keytool -genkeypair -v -keystore release.p12 -storetype PKCS12 -alias zscan \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 release.p12 > release.p12.b64   # macOS: base64 -i release.p12 -o release.p12.b64
```

| Secret | Value |
|---|---|
| `ZSCAN_KEYSTORE_BASE64` | contents of `release.p12.b64` |
| `ZSCAN_KEYSTORE_PASSWORD` | keystore password |
| `ZSCAN_KEY_ALIAS` | `zscan` |
| `ZSCAN_KEY_PASSWORD` | key password |

The older `KEYSTORE_BASE64` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` names still work
as fallbacks. Never commit a private keystore — `.gitignore` excludes `*.jks` and `*.p12` by
pattern except for the intentionally public CI key, which is tracked explicitly.

## Notes for the Chinese HyperOS ROM

- No Google Play Services needed: nothing in zScan depends on GMS. Leave it disabled.
- OpenCV natives are bundled for `arm64-v8a` and `armeabi-v7a` (Redmi Note 13 Pro 5G is arm64), which is why the APK is ~51 MB.
- If the "Xiaomi mode" button reports unavailable, that's expected on current HyperOS 3 builds — use the built-in camera scanner.

## Roadmap

1. OCR (Tesseract4Android, fully offline, no GMS) + searchable PDF text layer
2. Manual crop corner adjustment and page reorder
3. Per-page filter switching after capture
4. Export to PDF/A, multi-document sessions, filename templates
