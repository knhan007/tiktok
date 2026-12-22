# TT Checker (TikTok CMT Checker ULTRA) — Android

Ứng dụng Android (Kotlin + Jetpack Compose + Material 3) được viết lại từ phiên bản web Python `knhan007/tiktok`, giữ nguyên toàn bộ giao diện nền tối và logic kiểm tra comment 4 tầng:

- **Tầng 1**: Giải mã link rút gọn với 4 chiến thuật (`HEAD`/`GET` Mobile, Preview Bot, Desktop auto-redirect), bóc `redirect_url` / SSR JSON (`__UNIVERSAL_DATA_FOR_REHYDRATION__`, `SIGI_STATE`) và giữ phân biệt hoa/thường Base62.
- **Tầng 2**: Tra thẳng TikTok Comment API (`insert_ids`, quét reply lồng nhau, quét theo user mục tiêu) kèm cơ chế tự ngắt khi bị chặn.
- **Tầng 3 & 4**: Stream SSE trực tiếp từ `checkcmt.cc` (Pha A `DATE`, Pha B `TOP`, Pha C cứu cuối bằng link gốc & lọc cục bộ).
- **Tính năng chính**:
  - Phân biệt **Cmt gốc / Reply**, khóa **1 User mục tiêu** (tự nhận diện theo cụm hoặc khóa tay), lọc từ khóa comment, lọc ngày theo múi giờ Việt Nam (UTC+7).
  - Lưu cài đặt & nhiều profile **SessionID / Cookie** cục bộ trên thiết bị bằng DataStore Preferences.
  - Quét lại riêng các link **Chết**, xem log **Raw API**, copy nhanh theo từng nhóm hoặc xuất file **TXT** qua trình lưu hệ thống (Storage Access Framework).
  - Hỗ trợ giao diện thích ứng (1 cột trên điện thoại, 2 cột 4:6 trên màn hình rộng >= 820dp).

## Lưu ý
- Khi chạy không proxy, TikTok Comment API trực tiếp có thể chặn (403/429); ứng dụng sẽ tự chuyển sang Tầng 3–4 (`checkcmt.cc`) hoặc bạn có thể cấu hình Proxy trong mục **Cài đặt**.
- Phiên bản Android dùng OkHttp tiêu chuẩn thay cho `curl_cffi` TLS impersonation ở bản Python gốc.
