# OMNEX AR ENGINE

Android AR laser-tag prototype built on Camera2 and OpenGL ES 2.0. The app has an API 24
minimum. Google ARCore is optional; unsupported devices use the independent OMNEX marker +
sensor backend, and a sensor/joystick arena remains available when marker vision is absent.

## Godot game build: OMNEX AR: LIGHTFRONT

The `godot/` directory contains a standalone Godot 4.4 mobile-first 3D sci-fi arena game built
with procedural geometry, materials, lighting, first-person shooting, waves, score, touch controls,
and a HUD. It has no downloaded assets and no runtime network requirement. Open
`godot/project.godot` in Godot 4.4+ to play, or run `.github/workflows/godot-android.yml` to
export `omnex-lightfront-debug.apk` for Android (arm64-v8a). This Godot build is currently a
standalone 3D arena game; the ARCore/camera tracking implementation remains in the native
Android project below.

## Tracking tiers

| Tier | Pose source | Positional claim |
|---|---|---|
| ARCore | Optional ARCore session | ARCore-reported 6DoF, only on supported/installable devices |
| OMNEX marker + sensors | OpenCV ArUco `DICT_4X4_50`, `solvePnP`, Android rotation sensors | Metric camera pose relative to a visible, measured marker; not marker-free SLAM |
| Sensor arena | Android orientation sensors, user-controlled joystick | Orientation only; virtual movement, no measured world translation |

Marker tracking consumes Camera2 Y-plane frames on a dedicated worker. The marker side length
defaults to 0.16 m. Camera intrinsics use the Android calibration when exposed (API 28+); older
devices use a focal-length/sensor-size estimate. The HUD reports marker ID, confidence, and
reprojection error while a pose is fresh. Tracking expires 450 ms after the last accepted pose.

## Build

Requirements: JDK 17+, Android SDK Platform 35, Android build-tools 35.0.0, and network access
for the first Gradle dependency resolution. This checkout's local SDK path is in
`local.properties`; edit it for another machine.

```sh
./gradlew testDebugUnitTest
./gradlew assembleDebug assembleRelease
```

GitHub Actions runs the same tests and builds both APKs on pushes, pull requests, and manual
dispatches. Download `omnex-ar-apks-*` from the workflow run's **Artifacts** section. Pushing
a version tag such as `v1.0.1` also publishes the APKs and `SHA256SUMS` as a GitHub Release.

The AAR includes OpenCV native libraries for ARM64 and ARMv7 (the configured app ABI filter).
No NDK is needed to consume the AAR. Debug APK uses the standard debug signing key. Release
uses the configured release keystore when `keystore/keystore.properties` exists, otherwise
Gradle's debug signing key; the latter is for local verification, not store distribution.

## Install

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p dev.omnex.ar.debug 1
```

Grant camera permission at the Android prompt for the live camera backdrop and marker path.
With camera permission denied, sensor-arena gameplay remains available without camera video.

## Source map

- `app/src/main/java/dev/omnex/ar/camera/CameraController.kt` — Camera2 preview and luma frames.
- `app/src/main/java/dev/omnex/ar/vision/ArucoMarkerTracker.kt` — ArUco detection and calibrated pose.
- `app/src/main/java/dev/omnex/ar/tracking/MarkerSensorTrackingBackend.kt` — marker/sensor tier.
- `app/src/main/java/dev/omnex/ar/render/SceneRenderer.kt` — GLES scene and camera background.
- `app/src/main/java/dev/omnex/ar/engine/` — game state, math, and bot.
- `app/src/main/java/dev/omnex/ar/net/` — local match protocol and LAN transport.
- `docs/VERIFICATION.md` — observed build/test/device results and unresolved checks.

## Privacy and runtime limits

Camera frames are processed on-device; this code does not upload or persist camera images.
The project does include internet/LAN permissions for multiplayer. Marker pose is not a
replacement for persistent SLAM: when the tag leaves view, the app falls back to sensor
orientation and joystick-driven movement rather than claiming a locked world map.

## Third-party components

- OpenCV Android AAR 4.11.0 — Apache-2.0.
- ARCore 1.58.0 — optional Android dependency; consult Google's distribution terms.
- AndroidX, Kotlin, Room, DataStore, and kotlinx.coroutines — see their upstream license notices.

