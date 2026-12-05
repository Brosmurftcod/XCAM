# XCAM — Phase 1: Xiaomi 14 Device Compatibility Report

**Target Device:** Xiaomi 14 (`houji`)  
**SoC:** Qualcomm Snapdragon 8 Gen 3 (SM8650-AB, Adreno 750 GPU, Hexagon NPU)  
**Target OS:** Android 16 (API 36) / Xiaomi HyperOS  
**Verification Status:** **STATIC SPECIFICATION BASELINE** — No physical Xiaomi 14 device is connected in the build container. Runtime capability probing MUST be executed on-device via XCAM's `DiagnosticsScreen` (`CameraCapabilities.inspectAll(context)`).

---

## 1. Environment & Build Toolchain Status

| Check | Container State | Impact |
| --- | --- | --- |
| JDK (`java` / `javac`) | **Not installed** | Cannot run Gradle or compile Kotlin in this sandbox |
| Kotlin Compiler (`kotlinc`) | **Not installed** | Kotlin files are authored and verified statically, not compiled to bytecode here |
| Android SDK (API 36) | **Not installed** | Cannot package or sign APK in this sandbox |
| ADB / Physical Xiaomi 14 | **Not connected** | Cannot probe live `CameraCharacteristics` or validate real sensor streams here |

> **Honest Deliverable Note:** Because no JDK/Android SDK exists in this container, **no APK has been generated**. All native Android source code, Gradle build scripts, OpenGL ES 3.0 shaders, AGSL Liquid Glass shaders, and JUnit tests are provided in `/android/` ready to open and build in Android Studio (Meerkat / Narwhal+).

---

## 2. Expected Xiaomi 14 Camera Hardware Baseline

*(Reference hardware specifications — XCAM NEVER hardcodes camera IDs; `PhysicalCameraManager` queries `CameraManager.cameraIdList` and `CameraCharacteristics.physicalCameraIds` dynamically at runtime.)*

| Module | Sensor (Reference) | Focal Length (35mm eq.) | Aperture | Hardware OIS | Expected Role |
| --- | --- | --- | --- | --- | --- |
| Main (Wide) | Light Fusion 900 (OVX9000, 1/1.31", 50MP) | ~23 mm | f/1.6 | Yes | Primary photo/video, 1x–2x sensor crop |
| Ultra-Wide | Samsung JN1 (1/2.76", 50MP, 115° FOV) | ~14 mm | f/2.2 | No (Fixed Focus) | 0.6x & **EXCLUSIVE source for Horizon Lock 360°** |
| Telephoto | Samsung JN1 (Floating focus, 75mm, 32MP effective / 50MP sensor) | ~75 mm | f/2.0 | Yes | 3.2x optical, telephoto macro, high zoom |
| Front | OV32B (32MP) | ~22 mm | f/2.0 | No | Selfie photo/video |

---

## 3. HyperOS / Camera2 Exposure & Known Vendor Restrictions

Xiaomi HyperOS applies strict vendor-package allowlists to certain auxiliary camera streams and Xiaomi Camera HAL extensions:

1. **Logical vs. Physical Camera IDs**
   - Public third-party apps typically see rear logical multi-camera ID `"0"` (`REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA`) and front `"1"`.
   - Depending on the specific HyperOS Android 16 build, auxiliary physical cameras (Ultra-wide and Telephoto) may be exposed as:
     - **Case A (Best):** Standalone top-level IDs in `cameraIdList` (e.g., `"2"`, `"3"`, `"4"`).
     - **Case B (Logical-to-Physical):** Sub-cameras inside `logicalCamera.physicalCameraIds` addressable via `OutputConfiguration.setPhysicalCameraId(id)`.
     - **Case C (Restricted):** Hidden from `cameraIdList` and blocked by HAL for non-whitelisted package names.
   - **XCAM Policy:** `UltraWideCameraController` inspects Case A first, then Case B (selecting the shortest 35mm-equivalent focal length rear sensor with FOV ≥ 100° or ≤ 18 mm eq.). If HyperOS enforces Case C and blocks the physical Ultra-wide sensor, **Horizon Lock 360° refuses to start and displays an explicit diagnostic banner** rather than silently falling back to the Main lens.

2. **Full 50MP Remosaic vs. Binned 12.5MP Output**
   - Without Xiaomi's private vendor tags, Camera2 typically exposes 4-in-1 binned output (~4096×3072, 12.5MP) on the Main/Ultra-wide sensors.
   - If `CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION` (API 31+ `ULTRA_HIGH_RESOLUTION_SENSOR`) is exposed on Android 16, XCAM unlocks it in **High Resolution** mode automatically.

3. **RAW (`RAW_SENSOR` / DNG) Support**
   - Checked per-camera via `REQUEST_AVAILABLE_CAPABILITIES_RAW`. On HyperOS, Main usually supports 10/12/14-bit `RAW_SENSOR`, while Ultra-wide and Telephoto may disable RAW for third-party apps. XCAM dynamically hides the RAW toggle on any lens that does not report `RAW_SENSOR`.

4. **OIS + EIS Concurrency**
   - Camera2 exposes `LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION` and `CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES` (`OFF`, `ON`, `PREVIEW_STABILIZATION`).
   - On Qualcomm Camera HAL, enabling `CONTROL_VIDEO_STABILIZATION_MODE_ON` simultaneously with `LENS_OPTICAL_STABILIZATION_MODE_ON` can be rejected or silently override one mode.
   - **XCAM Policy:** In `HorizonLockEngine`, hardware EIS is **forced OFF** so the HAL does not apply opaque cropping or warping on top of XCAM's quaternion GPU homography warp. On Main/Telephoto video, `StabilizationEngine` checks supported modes and prefers OIS + XCAM IMU stabilization when EIS conflicts.

5. **10-bit HDR Video & Concurrent Cameras**
   - Inspected dynamically via `REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT` and `DynamicRangeProfiles.HLG10` / `HDR10_PLUS`.
   - Concurrent camera sets inspected via `CameraManager.concurrentCameraIds`.

6. **Android 16 (API 36) Specific Considerations**
   - Edge-to-edge enforcement is active by default on targetSdk 36 (`enableEdgeToEdge()`).
   - Night Mode Camera2/CameraX extension indicators (`EXTENSION_NIGHT_MODE_INDICATOR`) and `CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION` supported where advertised by HAL.
   - Scoped Storage / MediaStore `MediaStore.Images` & `MediaStore.Video` used for all saved captures (no legacy `WRITE_EXTERNAL_STORAGE`).
   - Predictive back gesture compatibility enabled.
   - `AGSL RuntimeShader` (API 33+) + `RenderEffect.createBlurEffect` available natively for optical Liquid Glass refraction on Adreno 750.
   - Gyroscope/Accelerometer `SENSOR_DELAY_FASTEST` requires `HIGH_SAMPLING_RATE_SENSORS` permission in `AndroidManifest.xml` (included).

---

## 4. On-Device Verification Checklist (Requires Physical Xiaomi 14)

Once built and installed via Android Studio:
1. Open **Diagnostics** from the top bar in XCAM.
2. Export or record the JSON dump of `CameraCapabilities.inspectAll()`.
3. Confirm physical Ultra-wide camera ID is detected (Case A or Case B) and verify its `focalLength35mmEq` is ~13–15 mm.
4. Confirm `HIGH_SAMPLING_RATE_SENSORS` delivers `TYPE_GYROSCOPE_UNCALIBRATED` at ≥ 200 Hz and `SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME` (`SystemClock.elapsedRealtimeNanos()`).
5. Run Horizon Lock 360° validation matrix: slow 360°, fast 360°, walking, mirror recording, low-light, and check thermal status after 5 minutes of 1080p60 encoding.
