# Redmi Note 13 Pro 5G (Chinese HyperOS 3) — Document Scanner App
## Research Report & Build Plan

**Date:** 31 Dec 2026
**Device target:** Xiaomi Redmi Note 13 Pro 5G, Chinese HyperOS 3
**Goal (v1):** Scan documents → multi-page PDF. OCR and extras later.
**Repos reviewed:** [OSS-DocumentScanner](https://github.com/ossappscollective/OSS-DocumentScanner) · [FairScan](https://github.com/pynicolas/FairScan)

---

## TL;DR

1. **You cannot directly "use" Xiaomi's built-in Document mode as a library.** It lives inside the closed `com.miui.camera` app (Camera → More → Documents). There is no public Android SDK/intent for it, and it only saves JPGs — not PDFs. Any attempt to launch it from another app would rely on undocumented internals and break between HyperOS updates.
2. **FairScan is the far better technical base** for an Android-only scanner (native Kotlin + CameraX + OpenCV + PDFBox, clean Gradle build). OSS-DocumentScanner is MIT-licensed but built on a forked NativeScript stack with manually-managed native libs — painful to build in GitHub Actions.
3. **Recommended v1:** Build a fresh native Kotlin app with **pluggable scanner engines**:
   - **Engine A — Google ML Kit Document Scanner** (best quality, returns PDF+JPEG, no camera permission) *if* Google Play Services is present.
   - **Engine B — Own CameraX + OpenCV edge detection** (works on Chinese ROM without GMS) as fallback.
   - PDF generation on-device (Android `PdfDocument` / PDFBox), multi-page, save/share.
4. **GitHub Actions can build the APK** — we just need a repo + (for signed releases) a keystore stored as GitHub Secrets. Debug APKs need no secrets.

---

## 1. The core problem: Xiaomi's Document mode is closed

On HyperOS, the stock Camera app has a document scanner:

> Open Camera → More → Documents. The viewfinder auto-detects page edges, corrects perspective, and saves the result as a JPG [1](https://www.scanner.cam/blog/how-to-scan-documents-on-xiaomi-redmi-phone).

Xiaomi's own support docs describe the same flow: Camera → Document mode → shoot icon, with Original / B&W / Enhanced presets [4](https://www.mi.com/uk/support/faq/details/KA-512730/). Some models also expose a scanner inside Mi Files → Tools → Document scan, but this varies by model and HyperOS version [1](https://www.scanner.cam/blog/how-to-scan-documents-on-xiaomi-redmi-phone).

**Why we can't just call it from our app:**

- It is an internal mode of `com.miui.camera`, not a public API. Xiaomi publishes no intent action, SDK, or Activity contract for third-party apps to invoke "Document mode" and get a result back.
- It saves JPGs to Gallery. PDF conversion today is manual (e.g. Gallery → Share → Print → Save as PDF) [3](https://hyper-os.ru/instrukcii-xiaomi/kak-na-xiaomi-hyperos-otskanirovat-dokyment-i-sohranit-ego-v-pdf/).
- Hacky workarounds (explicit intents to `com.miui.camera` with guessed extras) are fragile, undocumented, and likely to break on HyperOS 3 updates. They also don't reliably return the image to the calling app.

**Conclusion:** We should *replicate* the Xiaomi document-mode experience (auto edge detection, perspective correction, enhancement) inside our own app — not try to embed Xiaomi's closed component. We can optionally *experiment* with launching Xiaomi Camera as a fallback, but it must not be the foundation.

---

## 2. The two repos you shared — head to head

### FairScan — `pynicolas/FairScan`

| Aspect | Detail |
|---|---|
| **License** | **GPLv3** (copyleft — if you distribute a modified version, you must keep it open source under GPLv3) |
| **Stack** | Native **Kotlin + Jetpack Compose**, CameraX 1.6.2, LiteRT 1.4.1 (custom segmentation model for doc detection), OpenCV 4.12.0 (perspective correction + enhancement), Tesseract 4.9.0 (OCR), PDFBox-Android 2.0.27 (PDF) |
| **Build** | Clean Gradle: `./gradlew clean check assembleRelease` / `:app:bundleRelease`. Model `.tflite` auto-downloaded at build time. |
| **Compat** | Android 8.0+ (minSdk 26), targetSdk 37, Kotlin 2.4.21, AGP 9.5.1 |
| **Design** | Simple, private, on-device, minimal permissions, no tracking/ads. Exposes a `SCAN_TO_PDF` intent for other apps. |
| **Maturity** | Actively maintained, on F-Droid + Play Store. |

**Verdict:** Excellent *reference architecture* and the fastest path to a working scanner if GPLv3 is acceptable. But note: FairScan has its **own** CameraX scanner — it does not use Xiaomi's camera. Forking it means inheriting GPLv3 obligations.

### OSS-DocumentScanner — `ossappscollective/OSS-DocumentScanner`

| Aspect | Detail |
|---|---|
| **License** | **MIT** (permissive — easiest to fork/reuse, even closed-source) |
| **Stack** | **NativeScript** (TypeScript, forked `@akylas/nativescript` 9.2.3 + forked CLI) + Svelte Native, OpenCV + Tesseract native libs |
| **Build** | Complex: forked NativeScript + forked CLI, `yarn` with `portal:` protocol, OpenCV/Tesseract libs **not in git** (manual download/build), `.env` files, dual-app (DocumentScanner + CardWallet) via env vars |
| **Compat** | Android + iOS (cross-platform) |
| **Maturity** | Single-maintainer project, sponsor-funded. |

**Verdict:** MIT is attractive, but the build is fragile and maintainer-specific. Reproducing it in GitHub Actions (forked CLI, native lib fetching, yarn portals) is high-effort and brittle. Only worth it if you specifically want iOS support from day one.

### Comparison summary

| Criteria | FairScan | OSS-DocumentScanner |
|---|---|---|
| License friendliness | ⚠️ GPLv3 copyleft | ✅ MIT |
| Android-only simplicity | ✅ Native Kotlin | ❌ Cross-platform NativeScript |
| GitHub Actions build | ✅ One Gradle command | ❌ Forked toolchain + manual native libs |
| Scanner quality (own camera) | ✅ ML segmentation + OpenCV | ✅ OpenCV + Tesseract |
| PDF output | ✅ PDFBox | ✅ (via native libs) |
| Maintenance risk | Low (active, F-Droid) | Medium (single maintainer) |
| Uses Xiaomi camera? | ❌ Own CameraX | ❌ Own camera |

---

## 3. The official Android way: Google ML Kit Document Scanner

Google ships a complete on-device document scanner as a free SDK — the same engine used by Google Drive and Pixel Camera:

- Dependency: `com.google.android.gms:play-services-mlkit-document-scanner:16.0.0` (~300 KB app-size impact; models/UI downloaded via Play Services) [1](https://developers.google.com/ml-kit/vision/doc-scanner/android)
- Features: auto-capture, edge detection, crop/rotate, filters, shadow/stain/finger removal, returns **PDF + JPEG URIs** [3](https://developers.google.com/ml-kit/vision/doc-scanner)
- **No camera permission needed** — Play Services handles the camera in its own process; your app just receives the files [2](https://android-developers.googleblog.com/2024/02/ml-kit-document-scanner-api.html)
- Requires Android 5+ (API 21+) [2](https://android-developers.googleblog.com/2024/02/ml-kit-document-scanner-api.html)

```kotlin
val options = GmsDocumentScannerOptions.Builder()
    .setGalleryImportAllowed(false)
    .setPageLimit(20)
    .setResultFormats(RESULT_FORMAT_JPEG, RESULT_FORMAT_PDF)
    .setScannerMode(SCANNER_MODE_FULL)
    .build()
val scanner = GmsDocumentScanning.getClient(options)
scanner.getStartScanIntent(activity)
    .addOnSuccessListener { intentSender -> /* launch via ActivityResult */ }
```

**Catch for your phone:** ML Kit Document Scanner **requires Google Play Services**. Chinese-ROM Redmi Note 13 Pro does **not** come with Google Services pre-installed [1](https://www.acciyo.com/xiaomi-redmi-note-13-pro-china-specifications-features-and-global-rom-warnings/). You *can* usually enable it via Settings → Accounts & sync → Basic Google services, then install Play Store from GetApps [3](https://www.itechguides.com/how-to-install-the-google-play-store-on-xiaomi-phones/), but this is not guaranteed on every HyperOS 3 build. So ML Kit alone is not a safe single foundation — we need a GMS-free fallback.

---

## 4. Recommended architecture (v1)

Fresh native Kotlin app (inspired by FairScan's proven stack, but our own codebase + license choice):

```
┌─────────────────────────────────────────────────┐
│  Our App (Kotlin + Compose, minSdk 26)          │
│                                                 │
│  ┌──────────────┐   ┌───────────────────────┐   │
│  │ Scanner UI   │──▶│ Engine Router         │   │
│  │ (Compose)    │   │  1. ML Kit (if GMS)   │   │
│  └──────────────┘   │  2. CameraX+OpenCV    │   │
│         ▲           └──────────┬────────────┘   │
│         │                      │ JPEG pages     │
│         │              ┌───────▼────────────┐   │
│         │              │ PDF Builder        │   │
│         │              │ (PdfDocument /     │   │
│         │              │  PDFBox)           │   │
│         │              └───────┬────────────┘   │
│         │                      │ PDF URI        │
│         └──────────────────────┘                │
│              Save / Share / Preview             │
└─────────────────────────────────────────────────┘
```

**v1 scope:**
- Scan flow with page limit, gallery import toggle
- Multi-page PDF generation, file naming, save to Downloads/Documents + share sheet
- Engine auto-selection: ML Kit if GMS available, else CameraX+OpenCV
- Settings: scanner engine preference, PDF page size (A4/Letter), image quality

**v2+ (later, as you said):**
- OCR: ML Kit Text Recognition (needs GMS) or Tesseract (offline, like FairScan/OSS)
- Searchable PDF (OCR text layer), filters (B&W / Enhance / Original), crop editor, cloud backup

**Why not fork FairScan directly?** Forking is fastest, but GPLv3 means any distributed build stays GPLv3, and we'd inherit their UX/product decisions. A fresh app lets us choose our own license (e.g. MIT/Apache-2.0) and tailor to HyperOS. We can still *learn from* FairScan's code patterns (CameraX + OpenCV + PDFBox) without copying GPL code. If you prefer speed over license flexibility, forking FairScan is a valid alternative — your call.

---

## 5. GitHub Actions build plan

**What Actions will do (on every push / tag):**
1. Checkout → setup JDK 17 + Android SDK
2. `./gradlew assembleDebug` → upload APK as workflow artifact (no secrets needed)
3. On tag (e.g. `v0.1.0`): `./gradlew assembleRelease` with signing → publish GitHub Release APK

**What I need from you:**
- GitHub username + repo name (public or private — your choice)
- For **debug** builds: nothing else. You can install the APK directly.
- For **signed release** builds: a keystore file + 4 passwords stored as **GitHub Secrets** (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`). ⚠️ **Never paste these in chat** — add them in Repo → Settings → Secrets yourself, or I can generate a keystore and walk you through it.
- Optional: app name + package ID (e.g. `com.yourname.redmiscanner`). I can propose defaults.

**Important:** I can't push to your GitHub from here without access. The flow will be: I build the project in this workspace → you create the repo → I give you the files / a zip / or you grant access and I push via a token you provide through GitHub's secure flow. We'll sort the exact handoff when you're ready.

---

## 6. Risks & open questions

| Risk | Mitigation |
|---|---|
| Xiaomi Document mode can't be embedded | Replicate its UX with ML Kit / CameraX+OpenCV instead |
| Chinese ROM may lack GMS → ML Kit fails | CameraX+OpenCV fallback engine (no GMS needed) |
| GPLv3 if we fork FairScan | Fresh codebase with our own license (recommended) |
| HyperOS 3 camera quirks (watermark, AI enhancement) | Disable watermark in test; use Original preset guidance |
| Play Store / signing complexity | Start with GitHub Release APKs (sideload), Play later |

---

## 7. Next steps

1. **Decide the base:** fresh Kotlin app (recommended) vs fork FairScan vs fork OSS.
2. **Confirm GMS status** on your phone: Settings → Accounts & sync → is "Basic Google services" available? Is Play Store installed?
3. **Pick app name + package ID.**
4. I scaffold the project + GitHub Actions workflow here, you create the repo, we push and get your first APK.

---

---

## 8. Decisions taken (and what was built)

| Decision | Choice |
|---|---|
| Base | Fresh native Kotlin app — not a fork |
| Engine | CameraX + OpenCV document detection (no Google dependency) |
| Xiaomi scanner | Experimental intent probing only, never required |
| GMS | Stays disabled on the phone; app has zero GMS dependencies |
| App | **zScan**, package `com.zahid.scan`, minSdk 26 / targetSdk 34 |
| PDF | `android.graphics.pdf.PdfDocument` → `Downloads/zScan` (A4 / Letter) |
| Build | GitHub Actions → `assembleDebug` APK artifact; optional signed release via secrets |

**Status:** project scaffolded at `/home/user/zScan`, compiled successfully
(`BUILD SUCCESSFUL`, 16m 3s on a 2-core sandbox) and a debug APK is at
`zScan/build-output/zScan-0.1.0-debug.apk` (51 MB, arm64-v8a + armeabi-v7a). Source zip:
`zScan-source.zip`. Not yet pushed to GitHub — needs the repo from the user.

Two corrections found during the build: OpenCV is consumed as the official Android AAR
`org.opencv:opencv:4.12.0` from Maven Central (the openpnp bundle has no Android natives), and
`OpenCVLoader.initLocal()` is the loader entry point in that version.

### Sources
- Xiaomi HyperOS document scanning (Camera → Documents, JPG output): [Scanner.cam guide](https://www.scanner.cam/blog/how-to-scan-documents-on-xiaomi-redmi-phone) · [Xiaomi support FAQ](https://www.mi.com/uk/support/faq/details/KA-512730/) · [HyperOS PDF via Print](https://hyper-os.ru/instrukcii-xiaomi/kak-na-xiaomi-hyperos-otskanirovat-dokyment-i-sohranit-ego-v-pdf/)
- ML Kit Document Scanner API: [Google docs](https://developers.google.com/ml-kit/vision/doc-scanner/android) · [Android Developers Blog](https://android-developers.googleblog.com/2024/02/ml-kit-document-scanner-api.html)
- Chinese ROM GMS: [Acciyo guide](https://www.acciyo.com/xiaomi-redmi-note-13-pro-china-specifications-features-and-global-rom-warnings/) · [Install Play Store on Xiaomi](https://www.itechguides.com/how-to-install-the-google-play-store-on-xiaomi-phones/)
- Repos: [FairScan](https://github.com/pynicolas/FairScan) · [OSS-DocumentScanner](https://github.com/ossappscollective/OSS-DocumentScanner)
