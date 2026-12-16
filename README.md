# Canon EOS Connect

Chuyển ảnh/video từ máy ảnh Canon EOS sang **Android** hoặc **macOS** qua cáp USB-C (giao thức PTP).

| | Thư mục | Công nghệ |
|---|---|---|
| Android | `android/` | Kotlin + Jetpack Compose, USB Host API, tự cài PTP client (`ptp/`) |
| macOS | `macos/` | Swift + SwiftUI, ImageCaptureCore |

## Dùng
1. Trên máy ảnh: menu kết nối USB → chế độ **Photo import / PTP** (không dùng chế độ Remote/EOS Utility).
2. Cáp USB-C ↔ USB-C (điện thoại hỗ trợ OTG/USB host). Android sẽ hỏi quyền USB, app tự mở.
3. Chọn ảnh → Tải. Android lưu vào `Pictures/Canon Connect`; macOS lưu vào thư mục đã chọn.

## Build
- Android: mở `android/` bằng Android Studio (sẽ tự tạo Gradle wrapper) → Run.
- macOS: `brew install xcodegen && cd macos && xcodegen && open CanonConnect.xcodeproj`.

> Trạng thái: bản khởi tạo (MVP), **chưa được build/test trên thiết bị thật**. Mã được viết trong môi trường Linux không có Android SDK/Xcode.
