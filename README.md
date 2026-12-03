# Nimbus Bank — Ứng dụng Ngân hàng số Android

Đồ án ứng dụng ngân hàng số gồm ứng dụng Android, backend REST API (Node.js/TypeScript), dịch vụ nhận diện khuôn mặt Python (`face-api`) và Firebase Authentication/Firestore.

> **Lưu ý:** Dự án phục vụ mục đích học tập/đồ án, sử dụng dữ liệu giả và các dịch vụ ở chế độ thử nghiệm. OTP giao dịch hiển thị trực tiếp trong app là cơ chế demo; chức năng eKYC chưa kiểm tra phôi CCCD thật và chưa tích hợp liveness.

---

## Phần 1. Giới thiệu Project

### 1.1. Thành phần hệ thống
- **Android (`app/`):** Ứng dụng viết bằng Java (`minSdk 26`, `targetSdk 35`, `compileSdk 37`, package `com.example.final_term`), giao tiếp REST với backend và xác thực qua Firebase Authentication.
- **Backend (`backend/`):** REST API xây dựng với Express 5 + TypeScript (Node.js 22+), kết nối Cloud Firestore qua Firebase Admin SDK, cung cấp đặc tả OpenAPI tại `/openapi.json`.
- **Face API (`face-api/`):** Dịch vụ Python FastAPI sử dụng InsightFace (`buffalo_l`) để trích xuất và đối chiếu vector khuôn mặt cho eKYC, đăng nhập bằng khuôn mặt và xác thực giao dịch giá trị cao.
- **Firebase & Hạ tầng (`firebase*.json`, `deploy/`):** Rules và indexes Firestore, cấu hình Firebase Hosting cho liên kết xác thực email, Docker Compose cho môi trường chạy cục bộ và Nginx/Certbot cho triển khai HTTPS.

### 1.2. Chức năng chính
- **Tài khoản & Giao dịch:** Quản lý tài khoản thanh toán (`checking`), tiết kiệm (`savings`), khoản vay (`mortgage`/`loan`); chuyển khoản nội bộ, xem lịch sử giao dịch và tạo yêu cầu nạp/rút.
- **Bảo mật & Sinh trắc học:** Đăng nhập bằng khuôn mặt (`/auth/face-login`), xác thực OTP giao dịch và xác thực khuôn mặt tăng cường (face step-up) cho giao dịch giá trị cao (mặc định từ `10.000.000 VND`), hạn mức mặc định `100.000.000 VND/ngày`.
- **eKYC & Đăng ký vay vốn:** Tải ảnh CCCD (trích xuất thông tin qua FPT.AI), lưu trữ ảnh trên S3 và đối chiếu khuôn mặt; hỗ trợ đăng ký vay vốn (yêu cầu eKYC `FULL_ID` đã duyệt, xác thực khuôn mặt và tối đa 5 ảnh tài sản đảm bảo).
- **Thanh toán & Tiện ích:** Thanh toán hóa đơn/đơn hàng qua Stripe (kèm tùy chọn trừ từ tài khoản thanh toán), bản đồ chi nhánh & chỉ đường đi bộ (Google Maps + OpenRouteService/Google Routes), thông báo và chatbot hỗ trợ.
- **Cổng nhân viên (Officer):** Quản lý khách hàng, cấp tài khoản, duyệt hồ sơ eKYC/khoản vay, cấu hình chính sách lãi suất và theo dõi audit log.

### 1.3. Cấu trúc thư mục
```text
app/                    Ứng dụng Android (Java, XML, resources, unit tests)
backend/                API Express/TypeScript, seed scripts và unit tests
face-api/               Dịch vụ Python FastAPI nhận diện khuôn mặt
deploy/                 Docker Compose HTTPS, Nginx và hướng dẫn deploy Linux
design/                 Wireframe và giao diện thiết kế HTML
firebase-auth-hosting/  Trang tĩnh & assetlinks cho link xác thực Firebase Auth
scripts/                Script hỗ trợ kết nối thiết bị Android qua USB (Windows)
docker-compose.yaml     Cấu hình khởi chạy backend và face-api qua Docker
firebase*.json          Cấu hình Firebase CLI
firestore.rules         Quy tắc bảo mật Cloud Firestore
firestore.indexes.json  Chỉ mục truy vấn Cloud Firestore
```

---

## Phần 2. Hướng dẫn khởi chạy

Mã nguồn nộp kèm đã được cấu hình sẵn các file môi trường (`.env`, `backend/.env`), `app/google-services.json` và Firebase Admin SDK key nên không cần thiết lập lại Firebase.

### Yêu cầu môi trường
- **Android Studio** (SDK Platform API 37, Android Emulator hoặc thiết bị Android hỗ trợ API 26+) và **JDK 25**.
- **Docker Desktop** (chỉ cần nếu muốn tự build và chạy backend + `face-api` ở máy cục bộ theo **Cách 2**).

---

### Cách 1: Chạy nhanh với Backend đã deploy sẵn trên EC2 (Mặc định)

Mặc định trong `.env` ở thư mục gốc đang trỏ sẵn tới backend đã deploy (`ANDROID_BACKEND_URL=https://nimbus.imkhoa.io.vn`), nên không cần chạy Docker.

1. Mở thư mục dự án bằng **Android Studio** và chờ Gradle sync xong.
2. Khởi động **Android Emulator** (hoặc kết nối điện thoại Android qua USB).
3. Nhấn **Run** trên Android Studio, hoặc chạy lệnh tại thư mục gốc:
   - **macOS / Linux:** `./gradlew installDebug`
   - **Windows (PowerShell):** `.\gradlew.bat installDebug`

---

### Cách 2: Tự build và chạy Backend + Face API qua Docker

Dùng khi muốn chạy toàn bộ backend và `face-api` trực tiếp trên máy cục bộ.

#### Bước 1: Chuyển URL backend trong `.env` ở thư mục gốc
Mở file `.env` ở root, comment dòng EC2 và bật dòng Docker:

```dotenv
ANDROID_BACKEND_URL=http://10.0.2.2:3001
# ANDROID_BACKEND_URL=https://nimbus.imkhoa.io.vn
```

> Nếu chạy trên **điện thoại Android thật qua USB**, đổi thành `ANDROID_BACKEND_URL=http://127.0.0.1:3001` và mở cổng ADB reverse trước khi chạy app:
> - **macOS / Linux:** `adb reverse tcp:3001 tcp:3001`
> - **Windows (PowerShell):** `.\scripts\connect-android-usb.ps1`

#### Bước 2: Build và khởi động Docker Compose
Tại thư mục gốc (đảm bảo Docker Desktop đang chạy):

```sh
docker compose up -d --build
docker compose ps
```

> Lần build đầu cần kết nối internet để `face-api` tải model `buffalo_l` (`det_10g.onnx`, `w600k_r50.onnx`). Nếu không test các tính năng nhận diện khuôn mặt, có thể chỉ chạy backend: `docker compose up -d --build backend`.

Kiểm tra dịch vụ đã sẵn sàng:
- Backend API: `http://127.0.0.1:3001/health` (trả về `{"status":"ok"}`)
- Face API: `http://127.0.0.1:8000/health` (trả về `{"status":"ready",...}`)

#### Bước 3: Build và chạy ứng dụng Android
Khởi động Android Emulator (hoặc thiết bị thật) rồi nhấn **Run** trên Android Studio, hoặc chạy:
- **macOS / Linux:** `./gradlew installDebug`
- **Windows (PowerShell):** `.\gradlew.bat installDebug`

---

### Kiểm tra nhanh & Dừng dịch vụ
- **Chạy unit test:**
  - Backend: `cd backend && npm test`
  - Android: `./gradlew testDebugUnitTest` (macOS/Linux) hoặc `.\gradlew.bat testDebugUnitTest` (Windows)
- **Dừng container Docker (nếu chạy Cách 2):**
  ```sh
  docker compose down
  ```
