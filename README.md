# Minespeed — app tốc độ + giới hạn tốc độ offline (Android / Android Auto)

Hiển thị tốc độ hiện tại và giới hạn tốc độ của con đường đang đi, hoàn toàn offline, từ cơ sở dữ liệu
OpenStreetMap Việt Nam đã tính sẵn. Chạy trên điện thoại, màn hình ô tô (head unit) và Android Auto.

| Trong giới hạn | Vượt giới hạn (chữ đỏ, nhấp nháy + bíp) |
|---|---|
| ![Đi 50 km/h trên đường giới hạn 60 km/h](docs/screenshot-normal.png) | ![Đi 73 km/h trên đường giới hạn 60 km/h, tốc độ hiện màu đỏ](docs/screenshot-over-limit.png) |

![Màn hình cài đặt](docs/screenshot-settings.png)

*Ảnh chụp trên Samsung Galaxy A71 với GPS giả lập (xem [Thử không cần lái xe](#thử-không-cần-lái-xe)).*

## Tính năng
- Tốc độ hiện tại (chữ lớn) + biển giới hạn tốc độ tròn của đoạn đường đang đi.
- Vượt giới hạn từ 1 km/h: số tốc độ chuyển vàng và **nhấp nháy**; vượt quá ngưỡng cài đặt (mặc định 5 km/h):
  chuyển **đỏ** + tiếng bíp lặp lại.
- Biển viền đỏ = giới hạn lấy từ biển báo trên OSM; viền xám = giới hạn suy ra theo loại đường
  (trong/ngoài khu dân cư). Biển nhấp nháy 2 giây khi giới hạn thay đổi.
- Bong bóng tốc độ nổi trên app khác (ví dụ trên Google Maps): kéo để di chuyển, chạm để mở app,
  nhấn giữ để ẩn.
- Android Auto: cùng giao diện trên màn hình xe, nút bật/tắt âm.
- **Ngôn ngữ giao diện: Tiếng Việt (mặc định) hoặc English** — đổi trong ⚙ → "Ngôn ngữ / Language".

## Cách hoạt động

App chỉ đọc file SQLite đã tính sẵn; không xử lý dữ liệu OSM trên máy.

```mermaid
flowchart LR
  subgraph Mac["Trên Mac — chạy lại mỗi khi cập nhật bản đồ"]
    A["File OSM (.pbf)<br/>vietnam-261121, 334 MB"] --> B["build_speed_db.py<br/>lọc đường + tính giới hạn"] --> C["vn_speed.sqlite<br/>đường + ô lưới"]
  end
  subgraph App["App Android — màn hình xe hoặc Android Auto"]
    D["GPS 1 Hz<br/>LocationManager"] --> E["SpeedService<br/>lọc điểm, làm mượt"] --> F["RoadMatcher<br/>chọn đoạn đường"] --> G["Màn hình<br/>tốc độ + biển + bíp"]
  end
  C -- "đóng gói trong APK / USB / adb" --> F
```

```
tools/build_speed_db.py   OSM .pbf -> data/vn_speed.sqlite (schema v3, giới hạn tính sẵn)
tools/route_points.py     sinh điểm cách nhau N m dọc một way (giả lập GPS / kiểm tra)
data/vn_speed.sqlite      build từ vietnam-261121.osm.pbf (211 MB, không commit)
android/                  App Kotlin + Compose, Android Auto (Car App Library)
```

## 1. Build cơ sở dữ liệu (Mac)

`data/vn_speed.sqlite` không có trong repo (211 MB, vượt giới hạn file của GitHub). Tải bản Việt Nam
từ [Geofabrik](https://download.geofabrik.de/asia/vietnam.html) và build trước khi build APK.

```sh
cd tools
python3 -m venv .venv && .venv/bin/pip install osmium     # chỉ cần một lần
.venv/bin/python build_speed_db.py duong/dan/vietnam-latest.osm.pbf ../data/vn_speed.sqlite
```
Mất ~50 giây, ~2,3 GB RAM. Bảng giới hạn mặc định và `URBAN_THRESHOLD` (40) nằm ở đầu script.

## 2. Build APK

```sh
cd android
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew testDebugUnitTest assembleRelease
# -> app/build/outputs/apk/release/app-release.apk (ký bằng debug key, để cài thủ công)
```

APK đóng gói sẵn `data/vn_speed.sqlite` (trong assets, APK ~119 MB). Build lại APK sau khi build lại dữ liệu.

## 3. Cài đặt

```sh
adb install -r android/app/build/outputs/apk/release/app-release.apk
```
Không có adb (màn hình ô tô): chép APK vào USB rồi cài — vậy là xong.
Lần mở đầu tiên và sau mỗi lần cài/cập nhật APK, dữ liệu đóng gói sẽ được giải nén ra
`/sdcard/Android/data/vn.tocdo.app/files/vn_speed.sqlite` (vài giây). Vẫn có thể nạp dữ liệu mới hơn mà không
cần cài lại qua ⚙ → "Nhập file vn_speed.sqlite" (hoặc `adb push`); file này được giữ đến lần cập nhật APK kế tiếp.

Tự mở khi bật xe (head unit): ⚙ → "Tắt tối ưu pin cho app" và "Cho phép tự mở màn hình khi khởi động",
cộng với mục "tự khởi động" riêng của hãng màn hình.

Android Auto: trong app Android Auto trên điện thoại, chạm nhiều lần vào dòng phiên bản → Cài đặt nhà phát triển
→ bật "Nguồn không xác định" (Unknown sources). App xuất hiện như một app dẫn đường.

## Cài đặt trong app (⚙)
| Mục | Ý nghĩa |
|---|---|
| Ngôn ngữ / Language | Tiếng Việt (mặc định) hoặc English, đổi ngay lập tức |
| Báo đỏ + bíp khi vượt quá (km/h) | Ngưỡng vượt để chuyển đỏ + bíp (mặc định 5) |
| Lặp lại tiếng bíp mỗi (giây) | Chu kỳ bíp khi đang vượt (mặc định 10) |
| Âm thanh | Bật/tắt tiếng bíp |
| Ghi log chuyến đi (CSV) | Ghi CSV vào `/sdcard/Android/data/vn.tocdo.app/files/logs/` |
| Tự mở khi khởi động máy | Mở app khi máy/xe khởi động |
| Bong bóng tốc độ nổi trên app khác | Cần quyền "Hiển thị trên các ứng dụng khác"; chọn cỡ bong bóng |

## Thử không cần lái xe

Đẩy các điểm GPS giả dọc một con đường (way 814872308 là Võ Nguyên Giáp, giới hạn 60 km/h; 15 m mỗi giây ≈ 54 km/h):

```sh
adb shell appops set com.android.shell android:mock_location allow
for p in $(python3 tools/route_points.py data/vn_speed.sqlite 814872308 15 | head -30); do
  adb shell "cmd location providers add-test-provider gps 2>/dev/null; \
             cmd location providers set-test-provider-enabled gps true; \
             cmd location providers set-test-provider-location gps --location $p --accuracy 5"
  sleep 1
done
adb shell cmd location providers remove-test-provider gps          # QUAN TRỌNG: trả lại GPS thật
adb shell appops set com.android.shell android:mock_location deny
```
Provider được thêm lại cho mỗi điểm vì một số máy (ví dụ Samsung) tự xoá test provider của adb
khoảng 2 giây sau khi tạo.

## Ghi chú kỹ thuật
- `geom` được mã hoá delta + zigzag-varint (338 MB -> 211 MB) thay vì cặp int32 thô; vẫn giữ tên đường.
- `limit_src` là bitmask (bit0 chiều đi suy ra, bit1 chiều về suy ra). Với giới hạn suy ra, app chọn
  `def_urban`/`def_rural` theo `cell_info` tại vị trí hiện tại của xe (không phải cho cả way), nên một way
  ngoài khu dân cư dài đi qua thị trấn sẽ chuyển sang giới hạn trong khu dân cư ở đoạn đó.
- Bảng giới hạn mặc định theo Thông tư 38/2024/TT-BGTVT — cần đối chiếu với văn bản chính thức.
- Giao diện song ngữ dùng hàm `tr("tiếng Việt", "English")` (`I18n.kt`), lưu lựa chọn trong SharedPreferences.
- **Giới hạn hiển thị chỉ để tham khảo — biển báo thực tế trên đường luôn được ưu tiên.**
