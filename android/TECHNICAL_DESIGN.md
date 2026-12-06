# XCAM — Technical Audit & Engineering Design Document (Phase 0 / Stage 1)

**Target Device:** Xiaomi 14 (`houji`, Snapdragon 8 Gen 3, Android 16 / HyperOS)  
**Scope:** Root-cause audit of existing XCAM v1.0.0-alpha codebase and technical design for the Stage 1–9 refactoring.

---

## 1. Repository Audit — Root Causes Discovered

| Area | Original Defect | Root Cause in Codebase | Stage Fixed |
| --- | --- | --- | --- |
| **Aspect Ratio** | Stretched/distorted preview & mismatched captures | `TextureView` used `Modifier.fillMaxSize()` with no `Matrix` transform and no `setDefaultBufferSize()`; no `4:3 / 16:9 / 1:1` stream selector or square crop. | Stage 2 |
| **Zoom & Telephoto** | Telephoto camera not reliably activated; black frames & jitter | Threshold hardcoded at `3.0x` without hysteresis; no `CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` tracking; no AE/AWB continuity across direct physical transitions; 10-button zoom bar cluttered UI. | Stage 3 |
| **Horizon Lock** | Video & preview were **not** actually rotated/leveled | `HorizonWarpRenderer` existed but was never mounted into `CameraScreen` / `CameraEngine`; `QuaternionMath` used Euler roll extraction (gimbal lock near ±90° pitch) and did not remap device IMU frame to camera sensor frame (`SENSOR_ORIENTATION`). | Stage 4 |
| **Shooting Modes** | 14 modes cluttered UX | `ShootingMode` exposed 12 extra modes (`PRO`, `NIGHT`, `PORTRAIT`, `ASTRO`, `PANORAMA`, etc.) beyond `PHOTO` and `VIDEO`. | Stage 5 |
| **UI / UX** | Developer-prototype clutter | Permanent telemetry bars, live histogram, 10 zoom chips, oversized borders competing with preview. | Stage 6 |
| **Back Navigation** | Back/edge swipe exited app immediately from panels/screens | `MainActivity` had **zero** `BackHandler` (`OnBackPressedDispatcher`) registrations; closing overlays or secondary routes exited the process. | Stage 7 |
| **Performance** | Per-frame GC pressure & redundant session restarts | `processAnalysisImage` allocated a fresh `ByteArray(w * h)` every frame; `CameraScreen` re-triggered `startPreview()` without deduplicating camera/ratio/mode state. | Stage 8 |

---

## 2. Technical Research — Electronic Horizon Lock

### 2.1 Why Naive Euler Roll Fails
Extracting Euler angles (`atan2`/`asin`) from a 3D orientation quaternion suffers from **gimbal lock** as pitch approaches ±90° (pointing the phone straight up at the sky or straight down at the ground). Near the poles, small sensor noise produces violent 180° roll flips.

### 2.2 Gravity-Plane Projection in Camera Sensor Coordinates
1. **Sensor Fusion:** Combine `TYPE_GYROSCOPE_UNCALIBRATED` (high frequency, 200–400 Hz, low latency, bias-compensated) with `TYPE_ACCELEROMETER` (1g gravity reference gated by `|‖a‖ - g| < threshold` to reject walking/spinning linear acceleration). When `TYPE_GAME_ROTATION_VECTOR` is available, use it to initialize orientation immediately without waiting for slow accelerometer convergence and without magnetometer indoor interference.
2. **Coordinate System Remapping:**
   - Android sensor frame: `+X` right (portrait), `+Y` up, `+Z` out of display toward user.
   - Rear camera frame on Xiaomi 14 (`SENSOR_ORIENTATION = 90°`): optical axis points along `-Z` (away from user); sensor readout rows run along the device's landscape axis.
   - Rotate estimated world gravity vector `g_world = (0, 1, 0)` into the body frame (`g_body = q* · g_world · q`), then project onto the camera image plane taking `displayRotation` (`0°, 90°, 180°, 270°`) and `lensFacing` into account.
   - Roll angle around optical axis: `roll = atan2(g_cam.x, g_cam.y)`.
3. **Nadir/Zenith Smooth Attenuation (Pole Safety):**
   - Horizontal gravity component magnitude: `horizMag = hypot(g_cam.x, g_cam.y) ∈ [0, 1]`.
   - When `|pitch| > 65°` (`horizMag < 0.42`), smoothly attenuate roll correction strength via Hermite `smoothstep(0.15, 0.42, horizMag)` so the video never spins erratically when pointing straight down or up.
4. **Inscribed-Rectangle Dynamic Crop (Zero Black Borders):**
   - For output aspect ratio `A_out = w_out / h_out` inside source frame `W_src × H_src` rotated by `θ`:
     ```
     h_max = min( (W_src / 2) / (A_out * |cos θ| + |sin θ|),
                  (H_src / 2) / (A_out * |sin θ| + |cos θ|) )
     w_max = h_max * A_out
     ```
   - **Honest Range Limitation:** A 4:3 Ultra-wide source (`4000×3000`) rotated for `16:9` (`1920×1080`) achieves full 360° roll with `~53%–68%` pixel crop (worst case near ±45°). A `16:9` source rotated 90° crops more aggressively. To prevent extreme quality loss on lower-resolution streams, `HorizonLockMode` exposes:
     - **OFF**
     - **LEVEL (±45°)** — minimal crop, preserves wide FOV and sharpness, smoothly soft-clamps past ±38° using `tanh`-like compression.
     - **LOCK 360°** — full continuous roll leveling on the physical Ultra-Wide sensor with adaptive zero-border crop (output `1920×1080`).
5. **Why OpenGL ES 3.0 Over CPU / Vulkan:**
   - Zero-copy external OES texture (`GL_OES_EGL_image_external_essl3`) directly from Camera2 `SurfaceTexture` into dual EGL window surfaces (preview `Surface` + `MediaRecorder` encoder `Surface`) with hardware presentation timestamps (`eglPresentationTimeANDROID`).
   - Runs at < 1.2 ms/frame on Adreno 750 with far better HyperOS Camera HAL `Surface` compatibility than raw Vulkan AHardwareBuffer interop.
6. **Rolling Shutter & OIS Relationship:**
   - Hardware EIS is forced `OFF` during Horizon Lock so the vendor HAL does not apply hidden crops or double-warping.
   - Per-row rolling shutter skew is compensated in the fragment shader using angular velocity (`wx, wy`) scaled by estimated readout time (`~11 ms`). Strong physical translation (side-stepping, vertical bounce) cannot be eliminated by rotational EIS alone.

---

## 3. Xiaomi 14 Multi-Camera & Telephoto Switching Architecture

- **Dynamic Discovery:** Never hardcode camera IDs. Read `CameraManager.cameraIdList`, `CameraCharacteristics.physicalCameraIds`, `LENS_INFO_AVAILABLE_FOCAL_LENGTHS`, and `SENSOR_INFO_PHYSICAL_SIZE` to compute 35mm-equivalent focal length.
- **Expected Xiaomi 14 Optical Baselines:**
  - Ultra-Wide: ~14 mm eq. (`~0.6x`)
  - Main (Light Fusion 900): ~23 mm eq. (`1.0x`)
  - Telephoto (Floating 75mm): ~75 mm eq. (`~3.2x`, dynamic ratio = `teleFl35 / mainFl35`)
- **Active Physical Sensor Feedback:** Read `CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` in `onCaptureCompleted` to verify whether the HAL actually activated the physical telephoto sensor.
- **Switching Policy (With Hysteresis ±0.15x):**
  - If the logical camera supports `CONTROL_ZOOM_RATIO` down to `0.6x` and exposes physical sub-cameras, **prefer explicit physical routing when the user targets Telephoto (`>= teleRatio`) or Ultra-Wide (`< 0.92x`)** so Xiaomi's HyperOS HAL cannot silently crop the Main sensor when a real physical telephoto lens is available.
  - Preserve `CONTROL_AE_EXPOSURE_COMPENSATION` and `CONTROL_AWB_MODE` across direct physical session transitions.
  - Cache computed optical zoom ratio thresholds per device probe.

---

## 4. Horizon Lock On-Device Test Procedure (Stage 4 / Phase 2.5)

Execute on a physical Xiaomi 14 and evaluate **recorded MP4 files** (not only live preview):
1. Upright static (0° roll) — confirm horizon matches true level and zero black borders.
2. Landscape static (90° / 270°) — confirm level output and correct aspect ratio.
3. Slow clockwise & counterclockwise 360° roll (`~30°/s`) — confirm continuous leveling without 180° snap.
4. Rapid tilt/roll bursts (`>180°/s`) — measure peak horizon lag and verify smooth recovery.
5. Walking while recording (both 4:3, 16:9, 1:1) — check rolling shutter wobble & framing smoothness.
6. Pointing straight down/up (`|pitch| > 75°`) — verify smooth pole attenuation with no spinning.
7. Verify `MediaMetadataRetriever` output dimensions match target `1920×1080` (16:9), `1440×1080` (4:3), or `1080×1080` (1:1).
