# Lite Browser (Android - Kotlin)

Trình duyệt web nhẹ viết bằng **Kotlin + XML**, sử dụng **Mozilla GeckoView** (`geckoview-omni`, MPL-2.0) thay cho `WebView` hệ thống để tương thích với các ROM thiếu Android System WebView. Dự án bật ABI splits cho `armeabi-v7a` và `arm64-v8a` (tắt universal APK) và tự động hóa build qua GitHub Actions.

## Tính năng chính
- **Thanh địa chỉ thông minh:** Tự nhận diện URL hoặc từ khóa tìm kiếm (Google Search).
- **Điều hướng đầy đủ:** Tiến, lùi, tải lại, nút Trang chủ, xử lý scheme ngoài qua `Intent` và trang báo lỗi khi tải thất bại.
- **Dịch trang web 1 chạm:** Mở trang hiện tại qua Google Translate Web sang Tiếng Việt.
- **Mở tệp tải về & Download Manager:** Mở liên kết tải bằng `Intent` ngoài và mở kho tải xuống qua `DownloadManager.ACTION_VIEW_DOWNLOADS` (kèm thông báo nếu ROM không có trình quản lý tải xuống mặc định).
- **Dấu trang (Bookmarks):** Lưu và mở nhanh bằng `SharedPreferences`.
- **Chế độ Tối / Sáng (Dark / Light Mode):** Đổi giao diện thanh công cụ, ô URL và hộp thoại đọc; tự lưu trạng thái.
- **Chế độ Đọc sách (Reader Mode):** Mở hộp thoại xem tối giản kèm nút tăng cỡ chữ (`A+`) — không dùng `evaluateJavascript` như `WebView`.
- **Chế độ máy tính / di động:** Chuyển `userAgentMode` của `GeckoSession` và tải lại trang.
- **Làm mới phiên (Reload):** Dừng phiên hiện tại (`session.stop()`) và tải lại trang chủ.

## Cấu trúc & môi trường build
- **Package / Namespace:** `com.example.litebrowser` (`minSdk = 21`, `targetSdk = 34`, `compileSdk = 34`).
- **Engine:** `org.mozilla.geckoview:geckoview-omni` (lấy từ `https://maven.mozilla.org/maven2/`).
- **Toolchain:** JDK 17, Gradle `9.9.4`, AGP `8.5.0`, Kotlin DSL (`settings.gradle.kts`, `app/build.gradle.kts`).
- **ABI Splits:** `armeabi-v7a` và `arm64-v8a`, `isUniversalApk = false`, `versionCode` tách theo ABI qua `androidComponents`.

## Cách mở và build APK

### 1. Build trên máy (Android Studio / CLI)
1. Kiểm tra `settings.gradle.kts` đã có `maven { url = uri("https://maven.mozilla.org/maven2/") }` trong `dependencyResolutionManagement.repositories`.
2. Mở thư mục dự án trong **Android Studio** (hoặc terminal tại gốc repo).
3. Khai báo `geckoViewVersion` tương thích với `compileSdk = 34` (ví dụ trong `gradle.properties`: `geckoViewVersion=<version>` hoặc truyền `-PgeckoViewVersion=<version>`).
4. Chạy build:
   ```bash
   ./gradlew assembleDebug
