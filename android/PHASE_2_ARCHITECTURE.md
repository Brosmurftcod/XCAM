# XCAM — Phase 2: Project Foundation & Modular Architecture

## Toolchain Pinning
- **Android Gradle Plugin (AGP):** `8.10.0` (`gradle/libs.versions.toml`)
- **Gradle Wrapper:** `8.11.1` (`gradle/wrapper/gradle-wrapper.properties`)
- **Kotlin:** `2.1.0` (Compose Compiler Gradle plugin)
- **JDK:** 17
- **Compile / Target SDK:** API 36 (Android 16) · **Min SDK:** API 34 (Android 14)

## Dependency Injection & Lifecycle Pattern
XCAM uses a **zero-reflection manual DI container** (`XcamAppContainer` / `DefaultXcamContainer`) instantiated once in `XcamApplication`, paired with `CameraLifecycleObserver` (`DefaultLifecycleObserver`) registered on `MainActivity.lifecycle`.

- **Cold-start speed:** Zero annotation-processing reflection overhead when launching the camera.
- **Deterministic teardown:** `CameraLifecycleObserver` automatically starts the Camera2 `HandlerThread` in `onStart`, flushes any active video recording, stops high-rate IMU sensors, and releases `CameraDevice` inside `onPause`, then tears down the background thread in `onStop`.
- **Testability:** Every UI screen and engine depends on injected collaborators and pure JVM math (`QuaternionMath`, `ZoomClassifier`).

## Package Structure (`com.xcam.camera`)
```text
android/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradle/
│   ├── libs.versions.toml                  # AGP 8.10.0, Kotlin 2.1.0, CameraX, Compose, Perf deps
│   └── wrapper/
│       └── gradle-wrapper.properties       # Gradle 8.11.1 distribution pin
└── app/
    ├── build.gradle.kts                    # SDK 34..36, R8 release signing, Camera2 + Perf deps
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml         # CAMERA, RECORD_AUDIO, HIGH_SAMPLING_RATE_SENSORS, GLES 3.0
        │   └── java/com/xcam/camera/
        │       ├── XcamApplication.kt      # Holds XcamAppContainer singleton
        │       ├── MainActivity.kt         # Edge-to-edge host + lifecycle observer + permissions
        │       ├── di/
        │       │   ├── XcamContainer.kt
        │       │   └── CameraLifecycleObserver.kt
        │       ├── camera/                 # CameraCapabilities, PhysicalCameraManager, CameraManager, UltraWideCameraController, CameraEngine
        │       ├── stabilization/          # QuaternionMath, StabilizationEngine, HorizonLockEngine
        │       ├── gpu/                    # HorizonWarpRenderer (OpenGL ES 3.0)
        │       ├── zoom/                   # ZoomEngine (0.6x–120x computational burst zoom)
        │       ├── tracking/               # SubjectTrackingEngine
        │       ├── imaging/                # ComputationalPhotography, ImageProcessingEngine
        │       ├── video/                  # VideoRecordingEngine (HEVC MediaStore)
        │       ├── data/                   # SettingsManager, GalleryManager, PerformanceMonitor
        │       └── ui/                     # LiquidGlassShaders (AGSL), LiquidGlassUI, CameraScreen, DiagnosticsScreen, GalleryScreen, SettingsScreen
        └── test/java/com/xcam/camera/      # QuaternionMathTest, ZoomEngineTest
```
