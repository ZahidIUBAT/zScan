#!/usr/bin/env python3
"""Fast, dependency-free guards for the zScan build workflow.

Runs before Gradle on every push/PR. The project targets a Chinese HyperOS ROM
with no Google Play Services, and its source/version/signing inputs must all be
present, so a typo here should fail in seconds rather than in the compile step.
"""
from __future__ import annotations

import hashlib
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCES = [
    "app/src/main/java/com/zahid/scan/MainActivity.kt",
    "app/src/main/java/com/zahid/scan/App.kt",
    "app/src/main/java/com/zahid/scan/CameraScanScreen.kt",
    "app/src/main/java/com/zahid/scan/ImageEnhancer.kt",
    "app/src/main/java/com/zahid/scan/PdfCreator.kt",
    "app/src/main/java/com/zahid/scan/ScanSession.kt",
    "app/src/main/java/com/zahid/scan/XiaomiScanner.kt",
]
REQUIRED = [
    "BUILD_VERSION.txt",
    "gradle/wrapper/gradle-wrapper.jar",
    "gradle/wrapper/gradle-wrapper.properties",
    "gradlew",
    "signing/zscan-ci-keystore.p12",
    "app/build.gradle.kts",
    "app/src/main/AndroidManifest.xml",
    *SOURCES,
]
WRAPPER_SHA256 = "cb0da6751c2b753a16ac168bb354870ebb1e162e9083f116729cec9c781156b8"
FORBIDDEN = re.compile(r"com\.google\.android\.gms|play-services|google\.mlkit|mlkit", re.I)

errors: list[str] = []

for rel in REQUIRED:
    if not (ROOT / rel).is_file():
        errors.append(f"missing required file: {rel}")

version = (ROOT / "BUILD_VERSION.txt").read_text(encoding="utf-8-sig").split()
if len(version) < 2 or not re.fullmatch(r"\d+\.\d+\.\d+", version[0]) or not version[1].isdigit():
    errors.append("BUILD_VERSION.txt needs versionName then versionCode on separate lines")
else:
    print(f"version: {version[0]} ({version[1]})")

wrapper = ROOT / "gradle/wrapper/gradle-wrapper.jar"
if wrapper.is_file():
    digest = hashlib.sha256(wrapper.read_bytes()).hexdigest()
    if digest != WRAPPER_SHA256:
        errors.append(f"gradle wrapper JAR sha256 is {digest}, expected {WRAPPER_SHA256}")
    else:
        print(f"wrapper: {digest}")

checked = 0
for rel in [
    "app/build.gradle.kts",
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradle/libs.versions.toml",
    *SOURCES,
]:
    path = ROOT / rel
    if not path.is_file():
        continue
    checked += 1
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if FORBIDDEN.search(line):
            errors.append(f"Google Play Services / ML Kit dependency in {rel}:{number}: {line.strip()}")

print(f"checked {checked} build/source files for GMS and ML Kit dependencies")

if errors:
    for error in errors:
        print(f"::error::{error}")
    sys.exit(1)
print("source layout OK")
