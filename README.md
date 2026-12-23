# Space Tracker 3D

A realtime 3D map of objects in Earth orbit — native **Kotlin + OpenGL ES 2.0**, no WebView.
Inspired by [whatsin.space](https://whatsin.space/).

## What it does
- **Rotating 3D Earth** (textured sphere, atmosphere rim, star field) you can drag to spin and pinch to zoom
- **Every tracked object** from the CelesTrak catalogue (~11,000 payloads, rocket bodies and debris) drawn as a live point cloud
- **Real positions**, not a list: each object is propagated with **SGP4/SDP4** from its TLE and converted to Earth-fixed geodetic coordinates
- **Tap any dot** for its details — NORAD ID, international designator, object type, TLE epoch, apogee, perigee, inclination, period, live altitude, velocity, latitude and longitude
- Filters: All objects / ISS / Starlink
- **Your location**: tap ◎ to centre the globe on you (GPS/network fix), then see which satellites are above your horizon right now — elevation, height, speed and azimuth, updating every second
- **Ground track**: tap any overhead satellite to draw its next 90 minutes of track on the globe
- **English + Hindi** UI (follows the phone language)
- Catalogue cached on disk, so the last download still renders when the network is down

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

## How the positions are computed
```
CelesTrak 3LE text (gp.php?GROUP=active&FORMAT=TLE)  ->  TLE line 1/2  ->  sgp4.SGP4.sgp4(rec, tsince)  ->  TEME r (km)
                   ->  rotate by GMST  ->  Earth-fixed XYZ  ->  geodetic lat / lon / altitude
```
Propagation runs on a background thread once a second for the whole catalogue; the renderer only
re-uploads the point buffer when a new snapshot arrives.

## Project layout
```
app/src/main/java/sgp4/            SGP4/SDP4 implementation (public domain, Vallado port by aholinch)
app/src/main/java/com/spacetracker/threed/
    MainActivity.kt                UI, gestures, detail sheet
    GlobeRenderer.kt               OpenGL ES renderer, camera, picking
    SatelliteRepository.kt         catalogue download, cache, propagation loop
    OrbitMath.kt                   TEME -> Earth-fixed / geodetic conversions
app/src/main/res/                  layouts, drawables, strings (values + values-hi)
app/src/main/assets/earth.jpg      Earth texture (NASA Blue Marble, via three.js)
```

## Observer geometry
The overhead list is a plain elevation/azimuth/range calculation: the observer is placed on the
Earth-fixed sphere at their latitude/longitude, and each satellite's elevation is the angle between
the observer's local vertical and the line of sight. Objects below the horizon are dropped.

## Accuracy
- The SGP4 implementation reproduces the official CSSI/Vallado verification output (`tcppver.out`) — typical error ≈ 0.0067 mm in position.
- Cross-checked against the independent Python `sgp4` library on the verification TLEs: worst difference 0.001 m in position, 0.000003° in latitude/longitude, 0.4 m in altitude.

## Notes and limitations
- Positions are computed from the TLE that CelesTrak publishes; freshness depends on that feed.
- The GP JSON format carries OMM mean elements but no TLE lines, so the app reads the 3LE text feed instead.
- The catalogue download is roughly 700 KB on first launch (cached afterwards, so the globe still draws offline).
- Launcher icon and a splash screen (AndroidX SplashScreen) are included.
- Deep-space objects (GEO, Molniya, navigation constellations) use the SDP4 path of the same implementation.
- CelesTrak availability and rate limits are outside this app's control. No API key or Firebase project is needed.

The original upload is kept in this repository as `SpaceTracker3D_Android_Kotlin_XML.zip`.
