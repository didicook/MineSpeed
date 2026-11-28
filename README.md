# Minespeed — offline speed + speed-limit app (Android / Android Auto)

Shows your current speed and the speed limit of the road you're on, fully offline, from a
pre-computed OpenStreetMap database of Vietnam. Runs on phones, car head units and Android Auto.

| Within the limit | Over the limit (red, blinking + beep) |
|---|---|
| ![Driving at 50 km/h on a 60 km/h road](docs/screenshot-normal.png) | ![Driving at 73 km/h on a 60 km/h road, speed shown in red](docs/screenshot-over-limit.png) |

![Settings dialog](docs/screenshot-settings.png)

*Screenshots from a Samsung Galaxy A71 with simulated GPS (see [Test without driving](#test-without-driving)).*

## How it works

The app only reads a pre-computed SQLite file; it never parses OSM data on the device.

```mermaid
flowchart LR
  subgraph Mac["On a Mac — re-run whenever the map data is updated"]
    A["OSM file (.pbf)<br/>vietnam-261121, 334 MB"] --> B["build_speed_db.py<br/>filter roads + compute limits"] --> C["vn_speed.sqlite<br/>ways + grid cells"]
  end
  subgraph App["Android app — car screen or Android Auto"]
    D["GPS 1 Hz<br/>LocationManager"] --> E["SpeedService<br/>filter fixes, smoothing"] --> F["RoadMatcher<br/>pick the road segment"] --> G["Screen<br/>speed + sign + beep"]
  end
  C -- "bundled in APK / USB / adb" --> F
```

```
tools/build_speed_db.py   OSM .pbf -> data/vn_speed.sqlite (schema v3, limits pre-computed)
tools/route_points.py     points every N m along a way (GPS simulation / checks)
data/vn_speed.sqlite      built from vietnam-261121.osm.pbf (211 MB, not committed)
android/                  Kotlin + Compose app, Android Auto (Car App Library)
```

## 1. Build the database (Mac)

`data/vn_speed.sqlite` is not in the repo (211 MB, over GitHub's file limit). Download the Vietnam
extract from [Geofabrik](https://download.geofabrik.de/asia/vietnam.html) and build it before building the APK.

```sh
cd tools
python3 -m venv .venv && .venv/bin/pip install osmium     # once
.venv/bin/python build_speed_db.py path/to/vietnam-latest.osm.pbf ../data/vn_speed.sqlite
```
~50 s, ~2.3 GB RAM. The default-limit table and `URBAN_THRESHOLD` (40) are at the top of the script.

## 2. Build the APK

```sh
cd android
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew testDebugUnitTest assembleRelease
# -> app/build/outputs/apk/release/app-release.apk (signed with the debug key, for sideloading)
```

The APK bundles `data/vn_speed.sqlite` (assets, ~119 MB APK). Rebuild the APK after rebuilding the database.

## 3. Install

```sh
adb install -r android/app/build/outputs/apk/release/app-release.apk
```
Without adb (car head unit): copy the APK to a USB stick and install it — that's all.
On first launch and after every APK install/update the bundled database is extracted to
`/sdcard/Android/data/vn.tocdo.app/files/vn_speed.sqlite` (a few seconds). A newer database can still be
loaded without reinstalling via ⚙ → "Import vn_speed.sqlite file" (or `adb push`); it is kept until the next APK update.

Head unit autostart: ⚙ → "Disable battery optimization" and "Allow opening the screen on boot",
plus the vendor's own "auto start" setting.

Android Auto: in the Android Auto app on the phone tap the version line repeatedly → Developer
settings → enable "Unknown sources". The app appears as a navigation app.

## Test without driving

Feed mock GPS points along a road (way 814872308 is Võ Nguyên Giáp, limit 60 km/h; 15 m per second ≈ 54 km/h):

```sh
adb shell appops set com.android.shell android:mock_location allow
for p in $(python3 tools/route_points.py data/vn_speed.sqlite 814872308 15 | head -30); do
  adb shell "cmd location providers add-test-provider gps 2>/dev/null; \
             cmd location providers set-test-provider-enabled gps true; \
             cmd location providers set-test-provider-location gps --location $p --accuracy 5"
  sleep 1
done
adb shell cmd location providers remove-test-provider gps          # IMPORTANT: restore real GPS
adb shell appops set com.android.shell android:mock_location deny
```
The provider is re-added for every point because some phones (e.g. Samsung) drop an adb test provider
about 2 s after it is created.

Trip log: ⚙ → "Trip log (CSV)" writes CSV to `/sdcard/Android/data/vn.tocdo.app/files/logs/`.

## Implementation notes
- `geom` is delta + zigzag-varint encoded (338 MB -> 211 MB) instead of raw int32 pairs; names kept.
- `limit_src` is a bitmask (bit0 fwd inferred, bit1 bwd inferred). For inferred limits the app picks
  `def_urban`/`def_rural` from `cell_info` at the car's current position (not per whole way), so a long
  rural way passing through a town switches to the urban limit there.
- The default-limit table follows Vietnam's Circular 38/2024/TT-BGTVT — verify against the official text.
- Displayed limits are for reference only; real road signs always take priority.
