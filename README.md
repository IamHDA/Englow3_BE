# Englow3 Backend (BE)

Backend RESTful API service cho nền tảng học tiếng Anh **Englow3**, được xây dựng trên nền tảng **Java 21** và **Spring Boot 4**, triển khai tự động qua **Docker**, **GitHub Actions (CI/CD)** và **Render Cloud**.

Nền tảng hỗ trợ học tiếng Anh A1–C1 và luyện thi IELTS, TOEIC: thi thử có giờ do máy chủ quản lý, chấm Writing/Speaking bằng AI (giáo viên xác nhận điểm), gia sư AI có trích dẫn nguồn, lộ trình cá nhân, thẻ từ vựng và nghe chép. Pipeline sinh/kiểm định học liệu nằm tại [`data_pipeline/`](data_pipeline/); tài liệu kỹ thuật nằm tại [`docs/`](docs/).

---

## 🌐 Hệ thống môi trường (Live Deployments)

| Môi trường | Nhánh Git | Base URL | Swagger UI (Tài liệu API) | Health Check |
| :--- | :--- | :--- | :--- | :--- |
| **Production** | `main` | [englow3-backend-main.onrender.com](https://englow3-backend-main.onrender.com) | [/swagger-ui/index.html](https://englow3-backend-main.onrender.com/swagger-ui/index.html) | [/actuator/health](https://englow3-backend-main.onrender.com/actuator/health) |
| **Development** | `dev` | [englow3-backend-dev.onrender.com](https://englow3-backend-dev.onrender.com) | [/swagger-ui/index.html](https://englow3-backend-dev.onrender.com/swagger-ui/index.html) | [/actuator/health](https://englow3-backend-dev.onrender.com/actuator/health) |
| **Testing** | `testing` | Docker Compose trên VPS, chỉ chạy trong mạng Docker (không mở ra ngoài); web `https://englow3.duckdns.org` gọi qua `BACKEND_URL` nội bộ | bật bằng `API_DOCS_ENABLED=true` | `/actuator/health/readiness` (trong mạng nội bộ) |

> [!NOTE]
> Môi trường Production và Development chạy trên gói Render Free, các service sẽ tạm ngủ khi không có lượt truy cập trong 15 phút. Lần truy cập đầu tiên sau khi ngủ phải chờ khởi động lạnh; với backend Java này, log ngày 01/12/2026 ghi nhận 165 giây khởi động ứng dụng, chưa kể thời gian đánh thức container. Không dùng mốc 30–45 giây làm giới hạn chờ.

---

## 🛠 Công nghệ sử dụng (Tech Stack)

* **Core Backend:** Java 21, Spring Boot 4.1 (Spring Web MVC, Spring Security, Spring Data JPA, Jackson 3).
* **Xác thực (Authentication):** Supabase Auth (JWT Resource Server with ES256).
* **Cơ sở dữ liệu (Database):** PostgreSQL (Supabase) + Schema Migration với **Flyway**.
* **Hàng đợi AI:** bảng `ai_jobs` trên PostgreSQL (`FOR UPDATE SKIP LOCKED`, thuê việc, thử lại), worker chạy cùng ứng dụng.
* **Dịch vụ AI:** [`ai_service/`](ai_service/) (Python FastAPI, không lưu trạng thái) gọi LLM (Groq) và nhận dạng giọng nói (Azure Speech / Whisper).
* **Lưu trữ tệp (Object Storage):** S3-compatible Storage (MinIO / Supabase Storage).
* **Học liệu:** Python data pipeline sinh và kiểm định flashcard, grammar, exam, speaking và writing.
* **Tài liệu API:** OpenAPI 3 / Swagger UI (`springdoc-openapi`).
* **Đóng gói & CI/CD:** Docker (Multi-stage build), GitHub Actions, GitHub Packages (`ghcr.io`), Render Deploy Hooks.

---

## 🧩 Kiến trúc tóm tắt

Backend là **một ứng dụng Spring Boot chia thành các module** (nguyên khối phân module), mỗi module sở hữu bảng của mình:

| Module | Vai trò |
| :--- | :--- |
| `user` | Tài khoản, vai trò, hồ sơ và mục tiêu học |
| `exam` | Đề thi IELTS/TOEIC, lượt thi, giờ làm bài, quy đổi điểm |
| `grading` | Chấm Writing/Speaking: bản nháp AI, hàng chờ giáo viên, phân công, sửa điểm |
| `ai` | Hàng đợi việc AI dùng chung, hạn mức, worker |
| `tutor` | Gia sư AI: hội thoại, tìm nguồn (RAG), trích dẫn |
| `roadmap`, `progress` | Lộ trình cá nhân, nhiệm vụ hằng ngày, XP, chuỗi ngày học |
| `flashcard`, `dictation` | Thẻ từ vựng (SM-2), luyện nghe chép |
| `blog`, `friendship`, `support`, `authoringdraft` | Cộng đồng, bạn bè, ticket hỗ trợ, bản nháp khi soạn nội dung |

* Module chỉ gọi nhau qua gói `api/` của module kia; một module ghi một bảng; tham chiếu chéo bằng UUID.
* Báo ngược bằng **sự kiện sau commit**, kèm tác vụ quét lại (sweeper) để không mất sự kiện.
* Chi tiết bảng và ranh giới từng module: [`docs/module-map.md`](docs/module-map.md). Quyết định thiết kế: [`docs/decisions.md`](docs/decisions.md).

---

## 🤖 AI và chấm bài: cấu hình quan trọng

| Biến | Mặc định | Ý nghĩa |
| :--- | :--- | :--- |
| `AI_ENABLED` | `false` | Bật các tính năng AI (gia sư, lộ trình, chấm bài) |
| `AI_WORKER_ENABLED` | `false` | Bật worker xử lý hàng đợi `ai_jobs` |
| `AI_DAILY_REQUEST_LIMIT` | `100` | Số lượt AI mỗi người mỗi ngày, dùng chung mọi tính năng |
| `GRADING_AUTOMATIC_WRITING`, `GRADING_AUTOMATIC_SPEAKING` | `true` | `false`: bài Viết/Nói đi thẳng sang giáo viên, không gọi AI |
| `GRADING_AI_REQUIRES_REVIEW` | `true` | `true`: AI chỉ chấm **nháp**, giáo viên phải chốt; `false`: điểm AI là kết quả cuối |

Luồng chấm Writing/Speaking:

1. Người học nộp phần thi, mỗi câu tạo một lần chấm (`answer_gradings`).
2. Nếu AI bật, chấm tự động bật và người học còn lượt AI thì xếp việc `ANSWER_GRADING`; ngược lại bài vào hàng chờ giáo viên (`NEEDS_REVIEW`).
3. AI chấm theo 4 tiêu chí, máy chủ kiểm rubric và tự tính điểm tổng. Với `GRADING_AI_REQUIRES_REVIEW=true` kết quả được lưu ở các cột `ai_*` (bản nháp), lần chấm vẫn `NEEDS_REVIEW` và **người học chưa thấy điểm**.
4. Giáo viên mở bài trong hàng chờ (`GET /api/admin/gradings`, mới nhất lên đầu), thấy bản nháp qua trường `aiDraft`, chỉnh nếu cần và hoàn tất (`POST /api/admin/gradings/{id}/review`). Lúc đó điểm mới chính thức.
5. Bài chưa có bản nháp (nộp trước khi bật AI, hoặc AI lỗi) có thể xin bản nháp bằng `POST /api/admin/gradings/{id}/ai-draft`; lượt AI trừ vào người bấm.

Chi tiết: [`docs/deploy-storage-and-grading.md`](docs/deploy-storage-and-grading.md) và mục `grading` trong [`docs/module-map.md`](docs/module-map.md).

---

## 🚀 Hướng dẫn cài đặt & chạy Local (Development)

### 1. Yêu cầu môi trường
* **Java**: OpenJDK 21 (Temurin khuyến nghị)
* **Maven**: 3.9+
* **Docker & Docker Compose** (để chạy PostgreSQL, MinIO và AI service local)

### 2. Cài đặt các bước

#### Bước 1: Clone mã nguồn
```bash
git clone https://github.com/IamHDA/Englow3_BE.git
cd Englow3_BE
```

#### Bước 2: Cấu hình biến môi trường
Tạo file `.env` từ mẫu [.env.example](.env.example):
```bash
cp .env.example .env
```
Cập nhật các thông số kết nối Database (Supabase hoặc Postgres local), S3 và AI service nếu cần.

#### Bước 3: Khởi chạy các dịch vụ hỗ trợ
```bash
docker compose up -d
```
* **MinIO Console**: `http://localhost:9001` (User: `minioadmin` / Pass: `minioadmin`)
* **PostgreSQL**: `localhost:5432`
* **AI service**: `http://localhost:8001`

#### Bước 4: Chạy ứng dụng Spring Boot
```bash
mvn spring-boot:run
```
Ứng dụng sẽ khởi chạy tại: `http://localhost:8080`
* **Swagger UI Local**: `http://localhost:8080/swagger-ui/index.html` (cần `API_DOCS_ENABLED=true`, đã đặt sẵn trong `.env.example`; mặc định OpenAPI tắt)
* **Actuator Health**: `http://localhost:8080/actuator/health`
* **AI service contract**: [`ai_service/README.md`](ai_service/README.md)


### 3. Kiểm thử và migration

```bash
mvn formatter:validate   # kiểm tra định dạng
mvn test                 # unit test + integration test
```

* Integration test chạy trên **PostgreSQL thật** bằng Testcontainers (cần Docker). Nếu Docker không chạy được, trỏ tới một Postgres local riêng: `-Denglow.test.database.url=jdbc:postgresql://127.0.0.1:<cổng>/englow_test_<tên>` (chỉ nhận địa chỉ loopback và tên database bắt đầu bằng `englow_test_`).
* Schema do **Flyway** quản lý (`src/main/resources/db/migration`). Không sửa migration đã chạy; **không chạy migration chưa có trên nhánh `testing` vào database dùng chung** (xem [`CONTRIBUTING.md`](CONTRIBUTING.md), mục *Persistence and migrations*). Thử migration trên database local riêng.

---

## 🔄 Quy trình Tự động hóa CI/CD (GitHub Actions)

Dự án áp dụng quy trình CI/CD hoàn toàn tự động trong file [`.github/workflows/cd.yml`](.github/workflows/cd.yml):

```
Push code / Merge PR
       │
       ├──► Nhánh `dev` ──► Build Docker Image (:dev)  ──► Trigger Render Dev Hook  ──► Deploy https://englow3-backend-dev.onrender.com
       │
       ├──► Nhánh `testing` ► CI ► Build Docker Images ► Deploy backend + AI lên VPS
       │
       └──► Nhánh `main` ─► Build Docker Image (:main) ──► Trigger Render Prod Hook ──► Deploy https://englow3-backend-main.onrender.com
```

### GitHub Secrets cần thiết:
* `RENDER_DEPLOY_HOOK_URL_DEV`: Webhook URL của Web Service Dev trên Render.
* `RENDER_DEPLOY_HOOK_URL_PROD`: Webhook URL của Web Service Prod trên Render.
* Nhánh `testing` dùng Repository secrets/variables với SSH secrets, không gọi Render hook. Xem [hướng dẫn VPS](deploy/vps/README.md) để cấu hình Supabase, secrets và lần deploy đầu tiên.

---

## 📁 Cấu trúc thư mục chính

```
Englow3_BE/
├── .github/workflows/          # CI/CD Workflows (ci.yml, cd.yml)
├── src/
│   ├── main/
│   │   ├── java/com/englow3/   # Mã nguồn chính (Controllers, Services, Models, Security,...)
│   │   └── resources/
│   │       ├── application.yml # Cấu hình Spring Boot
│   │       └── db/migration/   # Script migration Flyway
│   └── test/                   # Unit & Integration Tests
├── ai_service/                 # Dịch vụ AI (Python FastAPI): LLM, nhận dạng giọng nói
├── data_pipeline/              # Pipeline Python sinh và kiểm định học liệu
├── deploy/vps/                 # Docker Compose và script triển khai môi trường testing
├── docs/                       # Tài liệu kiến trúc và pipeline
├── Dockerfile                  # Cấu hình Docker multi-stage build Java 21
├── docker-compose.yml          # PostgreSQL, MinIO và AI service local
├── .env.example                # Template cấu hình biến môi trường
├── CONTRIBUTING.md             # Quy chuẩn code, migration, kiểm thử
└── README.md                   # Tài liệu dự án
```

---

## 👥 Đóng góp & Quy chuẩn phát triển (Git Flow)

Toàn bộ quy chuẩn cấu trúc, cách viết code, migration và kiểm thử nằm tại
[`CONTRIBUTING.md`](CONTRIBUTING.md). Đây là nguồn quy chuẩn duy nhất của repository.

1. Mọi tính năng/sửa lỗi mới được tạo từ nhánh `dev` (hoặc `testing` khi làm trên môi trường kiểm thử): `git checkout -b feat/<ten-tinh-nang>`
2. Viết code, kiểm tra format (`mvn formatter:validate`) và chạy test (`mvn test`).
3. Tạo Pull Request vào nhánh `dev`.
4. Sau khi kiểm thử ổn định trên môi trường Dev, tạo Pull Request từ `dev` vào `main` để phát hành phiên bản Production.

> [!IMPORTANT]
> Push vào `testing` tự động chạy CI rồi **triển khai lên VPS** và áp migration mới lên database của môi trường đó. Chạy `mvn formatter:validate` và `mvn test` trước khi push.
