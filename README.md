# TikTok Comment Checker ULTRA — Mobile Web

Bản web tối ưu cho điện thoại (iOS/Android), giữ nguyên toàn bộ logic 4 tầng từ `tiktok_check cmt.py`:
- **Tầng 1**: Giải mã link rút gọn 4 chiến thuật + bóc `redirect_url` / SSR JSON + giữ phân biệt hoa/thường Base62.
- **Tầng 2**: Tra thẳng TikTok Comment API (`insert_ids`, quét reply, quét theo user mục tiêu).
- **Tầng 3 & 4**: Stream SSE từ `checkcmt.cc` (Pha A `DATE`, Pha B `TOP`, Pha C cứu cuối bằng link gốc & lọc cục bộ).
- **Phân biệt Cmt gốc / Reply**, khóa 1 User mục tiêu (tự nhận diện hoặc khóa tay), lọc từ khóa cmt, quản lý SessionID/Cookie lưu ngay trên trình duyệt điện thoại (`localStorage`).

## 1. Chạy thử trên máy tính
```bash
pip install -r requirements.txt
uvicorn app:app --host 0.0.0.0 --port 8000
```
Mở trình duyệt tại `http://localhost:8000` (hoặc `http://<IP-máy-tính>:8000` từ điện thoại chung Wi-Fi).

## 2. Đẩy lên Render.com (Miễn phí, có link HTTPS dùng trên điện thoại)
1. Giải nén file zip này và upload toàn bộ thư mục lên một repository **GitHub** mới (nên chọn Private để riêng tư).
2. Đăng nhập [Render.com](https://render.com) → chọn **New +** → **Web Service** (hoặc **Blueprint** vì đã có sẵn `render.yaml`).
3. Kết nối repository GitHub vừa tạo.
4. Nếu tạo thủ công:
   - **Runtime**: `Python 3` (hoặc `Docker`)
   - **Build Command**: `pip install -r requirements.txt`
   - **Start Command**: `uvicorn app:app --host 0.0.0.0 --port $PORT`
   - **Instance Type**: `Free`
5. Bấm **Create Web Service** và đợi 2–4 phút. Render sẽ cấp 1 link dạng `https://tiktok-cmt-checker-ultra.onrender.com`.

> Lưu ý: Gói Free của Render sẽ tự ngủ sau ~15 phút không dùng; lần mở đầu tiên có thể mất 20–50 giây để khởi động lại.

## 3. Đẩy lên Railway.app (Nhanh, ít ngủ)
1. Push thư mục lên GitHub.
2. Vào [Railway.app](https://railway.app) → **New Project** → **Deploy from GitHub repo**.
3. Railway tự nhận `Dockerfile` / `Procfile` và chạy luôn. Vào **Settings → Networking → Generate Domain** để lấy link HTTPS.

## 4. Cài như app trên điện thoại
- **iPhone (Safari)**: Mở link web → bấm nút **Chia sẻ (Share)** → **Thêm vào MH chính (Add to Home Screen)**.
- **Android (Chrome)**: Mở link web → bấm menu `⋮` → **Cài đặt ứng dụng / Thêm vào màn hình chính**.

## Lưu ý bảo mật & vận hành
- SessionID / Cookie TikTok được lưu **cục bộ trên trình duyệt của từng điện thoại**, không lưu cứng trên server.
- Nếu chạy không proxy trên IP datacenter (Render/Railway), TikTok API trực tiếp có thể chặn (403/429); tool sẽ tự động fallback sang Tầng 3–4 (`checkcmt.cc`) hoặc bạn có thể điền Proxy trong mục **Cài đặt**.
# tiktok
