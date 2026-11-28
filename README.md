# Tốc Độ — offline speed + speed-limit app (Android / Android Auto)

Implements `../ke-hoach-app-toc-do.md`.

![Architecture: OSM .pbf -> build_speed_db.py -> vn_speed.sqlite -> Android app (GPS -> SpeedService -> RoadMatcher -> screen)](docs/architecture.png)

```
source/
  tools/build_speed_db.py   OSM .pbf -> data/vn_speed.sqlite (schema v3, limits pre-computed)
  tools/route_points.py     points every N m along a way (GPS simulation / checks)
  data/vn_speed.sqlite      built from vietnam-261121.osm.pbf (211 MB)
  android/                  Kotlin + Compose app, Android Auto (Car App Library)
```

## 1. Build the database (Mac)

`data/vn_speed.sqlite` is not in the repo (211 MB, over GitHub's file limit). Build it from the
Vietnam extract on [Geofabrik](https://download.geofabrik.de/asia/vietnam.html) before building the APK.

```sh
cd source/tools
python3 -m venv .venv && .venv/bin/pip install osmium     # once
.venv/bin/python build_speed_db.py ../../vietnam-261121.osm.pbf ../data/vn_speed.sqlite
```
~50 s, ~2.3 GB RAM. Default-limit table and `URBAN_THRESHOLD` (40) are at the top of the script.

## 2. Build the APK

```sh
cd source/android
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
loaded without reinstalling via ⚙ → "Nhập file vn_speed.sqlite" (or `adb push`); it is kept until the next APK update.

Head unit autostart: ⚙ → "Tắt tối ưu pin" and "Cho phép tự mở màn hình khi khởi động",
plus the vendor's own "auto start" setting.

Android Auto: in the Android Auto app on the phone tap the version line repeatedly → Developer
settings → enable "Unknown sources". The app appears as a navigation app.

## Test without driving

```sh
adb shell appops set com.android.shell android:mock_location allow
adb shell cmd location providers add-test-provider gps
adb shell cmd location providers set-test-provider-enabled gps true
for p in $(python3 tools/route_points.py data/vn_speed.sqlite 483470434 25 | head -20); do
  adb shell cmd location providers set-test-provider-location gps --location $p --accuracy 5; sleep 1; done
adb shell cmd location providers remove-test-provider gps          # IMPORTANT: restore real GPS
```
Trip log: ⚙ → "Ghi log chuyến đi" writes CSV to `/sdcard/Android/data/vn.tocdo.app/files/logs/`.

## Notes / deviations from the plan
- `geom` is delta + zigzag-varint encoded (338 MB -> 211 MB) instead of raw int32 pairs; names kept.
- `limit_src` is a bitmask (bit0 fwd inferred, bit1 bwd inferred). For inferred limits the app picks
  `def_urban`/`def_rural` from `cell_info` at the car's current position (not per whole way), so a long
  rural way passing through a town switches to the urban limit there.
- The default-limit table follows Thông tư 38/2024 as written in the plan — verify against the official text.
