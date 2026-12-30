# Lite Browser (Android - Kotlin)

Trình duyệt web siêu nhẹ dành cho thiết bị Android cấu hình yếu, viết bằng **Kotlin + XML** với `WebView` gốc của hệ thống để tối ưu RAM và dung lượng APK.

## Tính năng chính
- **Thanh địa chỉ thông minh:** Tự nhận diện URL hoặc từ khóa tìm kiếm (Google Search).
- **Điều hướng đầy đủ:** Tiến, lùi, tải lại trang, nút Trang chủ.
- **Dịch trang web 1 chạm:** Dịch trực tiếp trang web hiện tại sang Tiếng Việt qua Google Translate Web Engine.
- **Trình tải về (Download Manager):** Dùng `DownloadManager` gốc của Android để tải ngầm và hiển thị trên thanh thông báo.
- **Dấu trang (Bookmarks):** Lưu và mở nhanh bằng `SharedPreferences`.
- **Chế độ Tối / Sáng (Dark / Light Mode):** Đổi giao diện dịu mắt ban đêm, lưu trạng thái tự động.
- **Chế độ Đọc sách (Reader Mode):** Trích xuất nội dung bài viết sạch sẽ, hỗ trợ tăng cỡ chữ.
- **Chế độ máy tính (Desktop Mode):** Chuyển đổi User-Agent nhanh.
- **Xóa bộ nhớ đệm (Cache):** Giải phóng RAM ngay lập tức.

## Cách mở và build APK
1. Mở **Android Studio** -> chọn **Open** -> chọn thư mục `LiteBrowser-Kotlin`.
2. Đợi Gradle đồng bộ (Sync) hoàn tất.
3. Chọn **Build** -> **Build Bundle(s) / APK(s)** -> **Build APK(s)** để xuất file `.apk`.
