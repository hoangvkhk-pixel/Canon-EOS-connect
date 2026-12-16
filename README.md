# Camera Connect

Chuyển ảnh/video từ máy ảnh **Canon, Nikon, Sony, Fujifilm** (mọi máy hỗ trợ PTP/MTP) sang **Android** hoặc **macOS** qua cáp USB-C (giao thức PTP).

| | Thư mục | Công nghệ |
|---|---|---|
| Android | `android/` | Kotlin + Jetpack Compose, USB Host API, tự cài PTP client (`ptp/`) |
| macOS | `macos/` | Swift + SwiftUI, ImageCaptureCore |

## Dùng
1. Trên máy ảnh: đặt USB sang **PTP / MTP** (không dùng Mass Storage hay chế độ Remote/Tether). Chi tiết từng hãng: `Brand.kt`.
2. Cáp USB-C ↔ USB-C (điện thoại hỗ trợ OTG/USB host). Android sẽ hỏi quyền USB, app tự mở.
3. Chọn ảnh → Tải. Android lưu vào `Pictures/Camera Connect`; macOS lưu vào thư mục đã chọn.

## Build
- Android: mở `android/` bằng Android Studio (sẽ tự tạo Gradle wrapper) → Run.
- macOS: (tạm dừng, ưu tiên Android)

> Trạng thái: bản khởi tạo (MVP), **chưa được build/test trên thiết bị thật**. Mã được viết trong môi trường Linux không có Android SDK/Xcode.

## Phiên bản
- **2.0** — `dist/CameraConnect-2.0-debug.apk` (tag `v2.0`): đa hãng, bộ nhớ đệm, gắn vị trí GPX, 7 ngôn ngữ.
- **3.0** — `dist/CameraConnect-3.0-debug.apk`: thêm **điều khiển từ xa riêng cho Canon EOS** (chụp, ISO, khẩu độ, tốc độ màn trập, bù sáng, cân bằng trắng, chọn Picture Style có sẵn). Chưa có: chỉnh chi tiết Picture Style, nạp file .pf2/.pf3, xem trực tiếp (live view). Chưa kiểm tra trên máy thật.
- **3.1** — `dist/CameraConnect-3.1-debug.apk`: sửa danh sách EV/ISO/khẩu độ/tốc độ (đọc đúng và sắp xếp từ nhỏ đến lớn), thêm xem ảnh phóng to (chạm ảnh để mở, vuốt qua lại, nhấn đúp để zoom, ô vuông góc phải để chọn), chỉnh cân bằng trắng theo Kelvin, chế độ P/Tv/Av/M chỉ chọn được nếu máy cho phép.
- **3.2** — `dist/CameraConnect-3.2-debug.apk`: mục Picture Style riêng, chọn kiểu có sẵn bằng một chạm. Nạp .pf2/.pf3 chưa làm (chưa có giao thức xác thực, xem ghi chú trong lịch sử trò chuyện).
- **3.3** — `dist/CameraConnect-3.3-debug.apk`: tự dò thuộc tính Picture Style theo từng máy, thêm mục Chẩn đoán trong màn hình điều khiển.
- **3.4** — `dist/CameraConnect-3.4-debug.apk`: xóa ảnh/video đã chọn (khỏi thẻ nhớ máy ảnh và/hoặc bản đã lưu trên điện thoại, có hộp thoại xác nhận), zoom bằng hai ngón (1–8 lần), kéo để di chuyển, nhấn đúp để phóng to/thu về.
- **3.5** — `dist/CameraConnect-3.5-debug.apk`: sửa mã thuộc tính Picture Style (0xD110), thêm kiểu chụp (đơn/liên tiếp/hẹn giờ, có chỉnh thời gian bấm giữ cho chụp liên tiếp), chế độ AF (One Shot/AI Servo/AI Focus), chế độ đo sáng; nhật ký chẩn đoán ghi mọi thay đổi thuộc tính.
- **3.6** — `dist/CameraConnect-3.6-debug.apk`: sau mỗi lệnh đổi thông số, kiểm tra máy đã đổi chưa; nếu chưa thì yêu cầu máy báo lại và thử lệnh PTP chuẩn; nhật ký ghi thêm các sự kiện lạ.
- **3.7** — `dist/CameraConnect-3.7-debug.apk`: báo rõ trên màn hình khi máy từ chối một giá trị (ví dụ AI Servo).
- **3.8** — `dist/CameraConnect-3.8-debug.apk`: phiên điều khiển từ xa không còn tự chết khi một lần đọc sự kiện lỗi (thử lại, tự vào lại phiên, ghi lỗi vào nhật ký); báo lỗi rõ nếu phiên đã kết thúc.
- **3.9** — `dist/CameraConnect-3.9-debug.apk`: sửa lỗi zoom ảnh bị đen khi nhấc ngón tay.
- **3.10** — `dist/CameraConnect-3.10-debug.apk`: sửa nhấn đúp để về vừa khung khi đang zoom (gộp xử lý chạm/bóp/kéo); thêm mục "Vùng AF (thử nghiệm)" cho EOS-1D X.
- **3.11** — `dist/CameraConnect-3.11-debug.apk`: mục Chẩn đoán có nút xóa nhật ký và ô ghi chú để đánh dấu thao tác trên máy ảnh.
- **3.12** — `dist/CameraConnect-3.12-debug.apk`: chọn chế độ chụp P/Tv/Av/M/Bulb/C1 từ app (qua thuộc tính 0xD138 trên EOS-1D X); bỏ mục "Vùng AF (thử nghiệm)" vì nhận nhầm.
- **3.13** — `dist/CameraConnect-3.13-debug.apk`: nhật ký chẩn đoán so cả khối dữ liệu dài của thuộc tính và ghi khi danh sách lựa chọn đổi (để dò vùng AF).
- **4.0** — `dist/CameraConnect-4.0-debug.apk`: xem trực tiếp (Live View) trong màn hình điều khiển và lấy nét tay từng bước (gần/xa, 3 mức mỗi hướng) cho Canon EOS; nhật ký ghi thêm nội dung khối dữ liệu khi chất lượng ảnh đổi. Chưa kiểm tra trên máy thật.
- **4.1** — `dist/CameraConnect-4.1-debug.apk`: giới hạn bộ nhớ đệm trong RAM (300 ảnh thu nhỏ, 4 ảnh xem to) và trên đĩa (200 MB); dọn dữ liệu USB sót sau lỗi đọc/ghi và tự thử lại các lệnh chỉ đọc; xem trực tiếp giảm tốc độ khung hình.
- **4.2** — `dist/CameraConnect-4.2-debug.apk`: thêm mục Giới thiệu (About) có tên tác giả, phiên bản, mô tả (mở từ menu ngôn ngữ ở thanh trên).
- **4.3** — `dist/CameraConnect-4.3-debug.apk`: chọn chất lượng ảnh (JPEG L/M/S Fine/Normal, RAW, M-RAW, S-RAW, RAW+JPEG) từ màn hình điều khiển, cấu trúc giải mã từ dữ liệu thật của Canon 7D; tên tác giả đổi thành Lê Nguyễn Hoàng.
- **4.4** — `dist/CameraConnect-4.4-debug.apk`: khi máy từ chối một giá trị (ví dụ chế độ AF trên 7D), mục đó chuyển thành chỉ xem kèm giải thích, không bắt thử lại vô ích.
