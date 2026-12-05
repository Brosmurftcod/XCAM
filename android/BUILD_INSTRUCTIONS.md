# XCAM — Build & Installation Instructions (Phase 13)

## Prerequisites

- **Android Studio:** Meerkat (2024.3.1) or Narwhal (2025.1+)
- **JDK:** 17 or 21 (bundled with Android Studio)
- **Android SDK:** Platform **API 36** (Android 16), Build-Tools `36.0.0` (if building before API 36 SDK is installed locally, temporarily set `compileSdk = 35` and `targetSdk = 35` in `app/build.gradle.kts`)
- **Android Gradle Plugin (AGP):** `8.10.0` (configured in `gradle/libs.versions.toml`)
- **Gradle:** `8.11.1` (pinned in `gradle/wrapper/gradle-wrapper.properties`)
- **Target Device:** Xiaomi 14 running Android 16 / HyperOS with **USB Debugging** enabled

---

## 1. Open & Sync in Android Studio

1. Download or copy the `/android` directory to your workstation.
2. Open Android Studio → **File → Open...** → select the `android/` folder.
3. Wait for Gradle sync to download dependencies listed in `gradle/libs.versions.toml`.
4. Ensure SDK Platform 36 is installed under **Settings → Languages & Frameworks → Android SDK**.

---

## 2. Build Debug APK (Command Line)

From inside the `android/` directory:

```bash
# Generate Gradle wrapper if gradle-wrapper.jar is not present:
gradle wrapper --gradle-version 8.11.1

# Run JVM unit tests (Quaternion 360° Horizon Lock math + Zoom Engine):
./gradlew :app:testDebugUnitTest

# Build Debug APK:
./gradlew :app:assembleDebug
```

Output path:
```
app/build/outputs/apk/debug/app-debug.apk
```

---

## 3. Build Release APK / AAB

1. Create or reuse a keystore (`keytool -genkey -v -keystore xcam-release.jks -keyalg RSA -keysize 4096 -validity 10000 -alias xcam`).
2. Add signing credentials to a **local, uncommitted** `keystore.properties` file in `android/`:
   ```properties
   storeFile=xcam-release.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=xcam
   keyPassword=YOUR_KEY_PASSWORD
   ```
3. Build release:
   ```bash
   ./gradlew :app:assembleRelease
   ```
   Output: `app/build/outputs/apk/release/app-release.apk` (minified with R8 using `app/proguard-rules.pro`).

---

## 4. Install on Xiaomi 14 via ADB

1. On Xiaomi 14: **Settings → About phone → tap OS version 7 times** to unlock Developer Options.
2. Enable **Developer options → USB debugging** (and **Install via USB** if prompted by HyperOS).
3. Connect via USB-C and run:
   ```bash
   adb devices
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
4. Launch **XCAM** and grant Camera, Microphone, and Media permissions.

---

## 5. Implementation Status Matrix (Phases 1–13)

| Phase | Scope | Source Status | On-Device Test Status |
| --- | --- | --- | --- |
| 1 | Device Compatibility & Report | Complete (`COMPATIBILITY_REPORT.md` + runtime inspector) | Requires Xiaomi 14 |
| 2 | Android Project & Gradle Foundation | Complete (`build.gradle.kts`, manifest, DI/lifecycle) | Requires JDK + SDK 36 |
| 3 | Real Camera2 Preview & Physical Lenses | Complete (`CameraManager`, `PhysicalCameraManager`, `DiagnosticsScreen`) | Requires Xiaomi 14 |
| 4 | Optical Liquid Glass UI (AGSL Shaders) | Complete (`LiquidGlassShaders.kt`, `LiquidGlassUI.kt`) | Requires Adreno 750 GPU |
| 5 | Camera Engine (Manual, RAW/DNG, HDR) | Complete (`CameraEngine.kt`) | Requires Xiaomi 14 |
| 6 | Extreme 120x Computational Zoom | Complete (`ZoomEngine.kt` + burst align/merge) | Requires Xiaomi 14 |
| 7 | Hybrid Stabilization & Subject Tracking | Complete (`StabilizationEngine.kt`, `SubjectTrackingEngine.kt`) | Requires Xiaomi 14 |
| 8 | Horizon Lock 360° (Ultra-Wide Only) | Complete (`UltraWideCameraController`, `QuaternionMath`, `HorizonLockEngine`, `HorizonWarpRenderer`) | Requires Xiaomi 14 |
| 9 | AI Computational Photography & 14 Modes | Complete (`ComputationalPhotography.kt`, `ImageProcessingEngine.kt`) | Requires Xiaomi 14 |
| 10 | Video Engine, Audio, Thermal Monitor | Complete (`VideoRecordingEngine.kt`, `PerformanceMonitor.kt`) | Requires Xiaomi 14 |
| 11 | Gallery, EXIF, Presets, Settings | Complete (`GalleryManager`, `SettingsManager`, `GalleryScreen`, `SettingsScreen`) | Requires Xiaomi 14 |
| 12 | Optimization & Unit Tests | JUnit tests authored (`QuaternionMathTest`, `ZoomEngineTest`) | Requires `./gradlew test` + Xiaomi 14 |
| 13 | Final APK | Build config & ProGuard complete — **APK NOT BUILT** (no JDK/Android SDK in container) | Run `./gradlew assembleDebug` locally |
