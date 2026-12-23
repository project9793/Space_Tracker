# Space Tracker

Professional dark-space themed Android app in **Kotlin + XML** (native Android UI, no WebView).

## What it does
- Satellite list from CelesTrak public GP JSON feeds
- Categories: All objects, ISS, Starlink
- Loading, network-error and empty states
- English + Hindi UI (follows the phone's language)
- Internet permission and Gradle project structure

## Build the APK with GitHub Actions
The workflow `.github/workflows/android-build.yml` builds the debug APK on every push to `main` (and on manual dispatch).

1. Open the **Actions** tab → **Android Build** → latest run.
2. Download the artifact `space-tracker-debug-apk` (contains `app-debug.apk`).
3. On the phone, allow "install from unknown sources" for the file manager/browser, then tap the APK.

## Build locally
Requirements: JDK 17 and the Android SDK (platform 35, build-tools 35.0.0).

```bash
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

Open the project in Android Studio, or set `sdk.dir` in a `local.properties` file (not committed).

## Project layout
```
build.gradle.kts          root build file (AGP 8.7.3, Kotlin 2.0.21)
settings.gradle.kts       repositories + :app module
app/build.gradle.kts      compileSdk 35, minSdk 23, targetSdk 35
app/src/main/java/...     MainActivity.kt (list + CelesTrak fetch)
app/src/main/res/         layout, drawables, colors, strings (values + values-hi)
```

## Important limitations
This is a working starter, not a complete replica of whatsIn.space. The globe area is a designed preview panel; it is not an interactive 3D Earth. Satellite rows show public catalog metadata, not calculated live latitude/longitude/altitude/speed. For true live positions, integrate SGP4 propagation with fresh TLE/OMM data and a 3D globe renderer (e.g. OpenGL/SceneView). CelesTrak availability and rate limits are outside this app's control.

No API key or Firebase project is required for the included public catalog feed.

The original upload is kept in this repository as `SpaceTracker3D_Android_Kotlin_XML.zip`.
