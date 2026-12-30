# Build verification — zScan 0.1.0

## Result

```
BUILD SUCCESSFUL in 16m 3s
36 actionable tasks: 16 executed, 20 up-to-date
```

Output (`app/build/outputs/apk/debug/app-debug.apk`), copied to
`build-output/zScan-0.1.0-debug.apk`:

- 51 MB, debug-signed by AGP's debug keystore (installable, not for distribution)
- 532 zip entries, `AndroidManifest.xml` present
- dex: `classes.dex`, `classes2.dex`, `classes3.dex`, `classes4.dex`
- native libs per ABI:
  - `lib/arm64-v8a/libopencv_java4.so`
  - `lib/arm64-v8a/libc++_shared.so`
  - `lib/arm64-v8a/libimage_processing_util_jni.so`
  - `lib/arm64-v8a/libandroidx.graphics.path.so`
  - the same four under `lib/armeabi-v7a/`

## Environment used

| Item | Value |
|---|---|
| OS | Debian 13 (sandbox), 2 vCPU, 2 GB RAM |
| JDK | OpenJDK 21 (`javac` target 17 via AGP) |
| Android SDK | cmdline-tools 11076708, platform 34, build-tools 34.0.0, platform-tools |
| Gradle | 8.7 (wrapper, downloaded) |
| Network | Google Maven + Maven Central + Gradle distributions |

## Command that worked

The sandbox had ~600 MB free RAM, so the default `-Xmx2048m` caused the Gradle daemon to be killed
during `compileDebugKotlin`. The successful invocation was:

```bash
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=/path/to/gradle-home    # keep caches off small tmpfs mounts

./gradlew --no-daemon --console=plain --offline \
  -Dorg.gradle.jvmargs="-Xmx800m -XX:MaxMetaspaceSize=320m -XX:+UseSerialGC -XX:TieredStopAtLevel=1" \
  -Dkotlin.compiler.execution.strategy=in-process \
  -Dkotlin.incremental=false \
  -Dorg.gradle.workers.max=1 \
  assembleDebug
```

Notes:

- `--offline` is only valid once dependencies have been fetched by a prior run.
- A 992 MB `/tmp` tmpfs filled up while installing the SDK; put SDK and caches on a real disk.
- On a normal CI runner (4 GB+) none of this is needed — `./gradlew assembleDebug` is enough.

## Bugs found and fixed during verification

1. **Wrong OpenCV artifact.** First tried `org.openpnp:opencv:4.9.0-0`, which packages desktop
   natives only. Switched to `org.opencv:opencv:4.12.0` (official Android AAR on Maven Central,
   contains `jni/<abi>/libopencv_java4.so`). Verified with `OpenCVLoader` present in `classes.jar`
   and `initLocal()` in its method table.
2. **`Point.distance()` does not exist** in `org.opencv.core.Point`. Replaced with a `hypot`-based
   `dist()` helper in `ImageEnhancer.kt` (would have been a compile error).
3. **Type inference failure** on `getParcelableArrayListExtra` in `ShareTargetActivity`. Fixed by
   declaring the expected type explicitly: `val list: ArrayList<Uri>? = ...`.
4. **Unused experimental import** (`PullToRefreshBox`) removed — it is not in stable Material3
   for this Compose BOM.

## Re-verification of the packaged zip

The final `zScan-complete.zip` was extracted to a clean directory and built again. The extracted
copy configured Gradle, resolved every dependency from cache, and **compiled all Kotlin sources
successfully** (`compileDebugKotlin` passed with two deprecation warnings and zero errors):
`LocalLifecycleOwner` from `androidx.compose.ui.platform` is deprecated in favour of
`androidx.lifecycle.compose` — harmless, but worth migrating when convenient.

The re-run then died in `dexBuilderDebug` because the sandbox ran out of RAM (the kernel killed the
Gradle daemon). That is an environment limit, not a project defect: the same sources produced a
complete APK in the previous run. Nothing in the zip is missing or truncated.

## What was not verified

- No device or emulator run: camera capture, OpenCV processing, and PDF export are compiled but
  have not been executed on hardware. First install on the Redmi Note 13 Pro 5G is the real test.
- GitHub Actions: `.github/workflows/android.yml` now runs the same build on `ubuntu-24.04` with
  pinned `checkout@v4`, `setup-java@v5`, `gradle/actions/setup-gradle@v4`, `upload-artifact@v4`
  and `download-artifact@v4`, plus aapt/apksigner verification of both APKs. The first runs on this
  repository were created but GitHub never assigned a hosted runner (they sat in `queued`), so
  there is **no successful CI build recorded yet** — see the Actions tab. The workflow YAML and
  all its shell scripts were syntax-checked locally, `tools/check_sources.py` passes, and the
  Gradle wrapper JAR and sideload key are checksum/format verified.
- Lint was not run (`assembleDebug` does not run it).
