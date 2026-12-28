# OMNEX AR: LIGHTFRONT (Godot)

A self-contained Godot 4 mobile-first first-person sci-fi arena game. It uses procedural meshes, materials, lighting, HUD and gameplay: no downloaded assets or runtime network required. It is an original arena-survival game, not a recreation of another game's art or levels.

## Play

Open `godot/project.godot` in Godot 4.4 or newer (GL Compatibility), press F6/F5. Keyboard: WASD/arrows move, hold right mouse and drag to aim, Space fires. Touch: drag left side to move, drag right side to aim, hold FIRE. Redeploy resets the run.

## Android build

The repository workflow `.github/workflows/godot-android.yml` installs Godot 4.4.1 and matching export templates, exports a debug APK on push/dispatch, and attaches a release APK to version tags. In Godot Editor, install Android build template prerequisites (JDK 17, Android SDK), configure Editor > Manage Export Templates, then add an Android preset and export `godot/build/omnex-lightfront.apk`.

## Scope

This Godot project is a standalone 3D arena game. It does not yet contain a Godot ARCore camera/plane-detection bridge; the existing native Android app in `app/` retains its camera and marker/sensor tracking implementation.
