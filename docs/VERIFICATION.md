# OMNEX AR ENGINE — verification record

Date: 2026-12-28

## Verified in this workspace

- **Build:** `testDebugUnitTest assembleDebug` completed successfully with Gradle 8.9, AGP
  8.7.3, Kotlin 2.0.21, JDK 21, Android SDK 35.
- **Release build:** `assembleRelease` completed successfully. The local release variant falls
  back to debug signing because no release keystore is included in this deliverable.
- **Unit tests:** Gradle's `testDebugUnitTest` task completed successfully (existing game math,
  simulation, motion detector, and network/protocol suites).
- **Device install and process start:** the debug APK installed on a connected realme RMX2040
  running Android 11/API 30, and Android reported the app's `MainActivity` displayed. No
  `FATAL EXCEPTION`/`AndroidRuntime` crash was present in the sampled logcat.
- **Device camera/AR result:** not validated. Runtime camera permission was not granted; an
  adb shell permission grant was rejected by the OEM permission service. The handset's
  installed ARCore package is an OEM version-0 stub and the earlier installer check reported
  unsupported. No marker detection, live camera session, frame rate, or ARCore pose claim is
  made from this run.

## Artifact paths

Built APKs:

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

Build evidence from the terminal run:

```text
BUILD SUCCESSFUL — testDebugUnitTest assembleDebug
BUILD SUCCESSFUL — assembleRelease
```

## Research boundary

Repository/API reconnaissance covered Android Camera2, OpenCV, AprilTag, OpenXR, Filament,
Godot, RTAB-Map, ORB-SLAM3, OpenVINS, Basalt, stella_vslam, Bullet, Box2D, and related mobile
rendering/game frameworks. Camera2's API level and OpenCV 4.11.0 AAR contents were directly
checked. OpenCV's AAR was inspected for `objdetect.ArucoDetector`, native ARM ABIs, and
`DICT_4X4_50`/`solvePnP` APIs. GitHub rate limiting prevented a complete metadata-plus-source
audit of 30 repositories; the wider repository comparison is therefore a shortlist, not a
30-repository verified compatibility claim.

## Not verified / next bench checks

1. Grant camera permission on the handset and verify Camera2 preview + concurrent YUV output.
2. Point the camera at a `DICT_4X4_50` marker of known physical side length and verify returned
   marker ID, pose sign/axis convention, reprojection error, and staleness behavior.
3. Exercise gameplay, firing, hit registration, and LAN match flow on-device.
4. Measure sustained frame rate, thermals, camera/IMU timing, and marker reacquisition on the
   Narzo 10.
5. Run API 24 emulator/device checks. The configured minSdk is 24, but this session only
   exercised the API 30 handset's main activity launch.
6. Confirm production signing, license bundle, and release distribution metadata.

