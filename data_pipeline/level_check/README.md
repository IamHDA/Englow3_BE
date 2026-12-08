# Nạp đề kiểm tra trình độ (LEVEL_CHECK)

Hướng dẫn đưa các đề kiểm tra trình độ lên hệ thống: tạo bản ghi đề trong database, ghi âm và tải audio phần nghe lên
bucket `exams`, rồi phát hành.

## Có gì trong thư mục này

| File | Đề | Dành cho | Cấu trúc |
|---|---|---|---|
| `level-check-v1.json` | Kiểm tra trình độ - Đề 1 (đề chung) | mọi người học không thi chứng chỉ, trừ nhóm có đề riêng | 50 câu, 45 phút |
| `level-check-v2.json` | Kiểm tra trình độ - Đề 2 (đề chung) | như đề 1; người học đã làm đề 1 sẽ được giao đề 2 | 50 câu, 45 phút |
| `level-check-work-v1.json` | Kiểm tra trình độ - Tiếng Anh công việc | người học chọn **Công việc** là mục đích chính (`learningPurpose: WORK`) | 50 câu, 45 phút |

Các đề đều có 34 câu READING (từ vựng, ngữ pháp, đọc hiểu) và 16 câu LISTENING chia thành 4 đoạn audio. Số câu mỗi
trình độ A1-C2 ở từng kỹ năng **phải giống hệt nhau** giữa các đề, để cùng một bảng quy đổi điểm đọc được mọi đề; bước
kiểm tra của script sẽ chặn nếu lệch.

> `quiz-bank-b1-v1.json` là bộ câu hỏi của tính năng quiz đã bị bỏ ở V126, không dùng cho việc nạp này.

### Người học được giao đề nào

Mỗi người học chỉ làm **một loại đề**:

1. Có đề viết cho mục đích chính của họ thì chỉ dùng đề đó (người học Công việc làm đề Công việc).
2. Chưa có thì dùng đề chung.
3. Cả hai đều chưa có thì dùng đề của mục đích khác.

Đã làm hết đề loại của mình thì làm lại đề mới nhất trong loại đó, không chuyển sang loại khác. Người thi chứng chỉ
không làm đề này: họ làm bài kiểm tra đầu vào (placement).

## Điều kiện cần

- **Database đã ở V127 trở lên.** Cột `exams.learning_purpose` do V127 thêm; thiếu nó thì script nạp lỗi.
- Bảng `score_conversions` đã có các dòng không gắn chứng chỉ (V115 tạo sẵn 18 dòng). Thiếu thì chấm xong không ra
  được trình độ.
- Trong `users` có ít nhất một tài khoản `ADMIN`: đề được ghi tên admin tạo sớm nhất làm tác giả.
- Python 3.12 và các gói của pipeline:

  ```bash
  cd data_pipeline
  make bootstrap          # hoặc: python3.12 -m venv .venv && .venv/bin/pip install -r requirements.txt
  ```

- Để **ghi âm** (bước 2) cần thêm `requirements-audio.txt` (có torch, kokoro) và `ffmpeg` trong `PATH`. Xem hướng dẫn
  ở đầu file `requirements-audio.txt`. Máy không có GPU vẫn chạy được, chậm hơn.
- Để **tải audio lên** (bước 3) cần khoá S3 của Supabase Storage trong file `.env` ở thư mục gốc repo backend (hoặc
  biến môi trường cùng tên):

  ```
  S3_ENDPOINT=https://<project-ref>.storage.supabase.co/storage/v1/s3
  S3_REGION=<region của project>
  S3_ACCESS_KEY=...
  S3_SECRET_KEY=...
  ```

  Khoá lấy ở Supabase: Project Settings, Storage, S3 Connection. Không commit file `.env`.
- Để **nạp database** (bước 4) cần `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` trong cùng file `.env` (dạng JDBC như backend
  dùng), hoặc một chuỗi kết nối Postgres truyền qua `--dsn`.

Mọi lệnh dưới đây chạy từ thư mục `data_pipeline/`.

## Các bước

Thứ tự bắt buộc: kiểm tra, danh sách ghi âm, ghi âm, tải audio, nạp đề **nháp**, xem lại, phát hành. Phát hành khi audio
chưa có trên bucket thì phần nghe sẽ không có tiếng.

### 1. Kiểm tra đề (không ghi gì)

```bash
python generators/load_level_check_test.py --paper level_check/level-check-v1.json --dry-run
python generators/load_level_check_test.py --paper level_check/level-check-work-v1.json --dry-run
```

Mỗi lệnh in tóm tắt (số câu theo kỹ năng và trình độ). Kết quả đúng:

```
Kiểm tra trình độ - Đề 1 (đề chung): 50 câu, tối đa 50.0 điểm, 45 phút
  READING: 34 câu, A1 3, A2 7, B1 9, B2 8, C1 5, C2 2
  LISTENING: 16 câu, A1 2, A2 3, B1 4, B2 4, C1 2, C2 1
```

Có dòng lỗi (đáp án dồn một chữ cái, giải thích nhắc đến "đáp án A", lệch số câu so với đề chung, hai đoạn audio trùng
khoá...) thì script dừng với mã lỗi 1: sửa file JSON rồi chạy lại.

### 2. Tạo danh sách đoạn cần ghi âm

```bash
python generators/load_level_check_test.py --paper level_check/level-check-v1.json \
    --groups output/audio/level-check-v1-groups.json
python generators/load_level_check_test.py --paper level_check/level-check-work-v1.json \
    --groups output/audio/level-check-work-v1-groups.json
```

Mỗi file là danh sách 4 đoạn (`key`, `part`, `transcript`). Lệnh này chỉ ghi file, không đụng database.

| Đề | Đoạn audio (key trên bucket `exams`) |
|---|---|
| Đề chung | `level-check/v1/listening/part1-cafe.mp3`, `part2-meeting.mp3`, `part3-museum.mp3`, `part4-lecture.mp3` |
| Đề chung 2 | `level-check/v2/listening/part1-clothes-shop.mp3`, `part2-weekend-trip.mp3`, `part3-recycling.mp3`, `part4-planning-fallacy.mp3` |
| Công việc | `level-check/work-v1/listening/part1-reception.mp3`, `part2-supplier.mp3`, `part3-office-move.mp3`, `part4-feedback.mp3` |

### 3. Ghi âm và tải audio lên bucket `exams`

Chạy cho **từng** file danh sách:

```bash
# Ghi âm bằng kokoro; file mp3 ra ở output/audio/toeic-voiced/ (không commit)
python generators/record_toeic_listening.py record output/audio/level-check-v1-groups.json

# (Tuỳ chọn) Whisper nghe lại và so với bản chữ, in ra đoạn đọc sai
python generators/record_toeic_listening.py verify output/audio/level-check-v1-groups.json

# Tải lên bucket exams
python generators/record_toeic_listening.py upload output/audio/level-check-v1-groups.json --bucket exams
```

Rồi làm lại ba lệnh trên với `output/audio/level-check-work-v1-groups.json`.

Ghi chú:

- Thêm `--only 1` để ghi thử một đoạn, `--preview` để nghe nhanh (nghỉ ngắn, file bị ghi đè lần sau).
- `upload` tải bản cũ về `output/audio/toeic-backup/` trước khi ghi đè. Key chưa có trên bucket (đề mới) thì tải lên luôn,
  không có bản sao lưu. Muốn trả lại bản cũ: `upload ... --restore`.
- Các đề dùng tên file khác nhau nên các lần ghi âm không đè lên nhau.

### 4. Nạp đề vào database (bản nháp)

```bash
python generators/load_level_check_test.py --paper level_check/level-check-v1.json --env-file ../.env
python generators/load_level_check_test.py --paper level_check/level-check-work-v1.json --env-file ../.env
```

- Mặc định nạp trạng thái `DRAFT`, chưa hiện cho người học.
- In `Đã thêm đề.` là xong. In `Đề đã có, bỏ qua.` nghĩa là đề đã được nạp từ trước: id sinh cố định từ khoá đề nên chạy lại
  an toàn, **không xoá hay ghi đè** gì.
- Dùng chuỗi kết nối riêng thay cho `.env`: `--dsn "postgresql://user:pass@host:5432/postgres?sslmode=require"`
  (hoặc biến `LOAD_DSN`). Schema mặc định là `englow3`, đổi bằng `--schema`.
- Không thêm `--status PUBLISHED` ở bước này. Chỉ dùng nó khi audio đã có trên bucket và bạn đã xem đề rồi.

### 5. Xem lại và phát hành

1. Đăng nhập trang quản trị bằng tài khoản `ADMIN`, mở danh sách đề (loại **LEVEL_CHECK**) và mở từng đề nháp.
2. Kiểm tra từng đoạn nghe phát được tiếng và khớp bản chữ, đọc lướt câu hỏi, đáp án và phần giải thích.
3. Đề Công việc phải hiện đúng mục "Dành cho mục đích học: Công việc"; đề chung để trống mục này.
4. Phát hành từng đề bằng nút **Phát hành** (admin phát hành thẳng bản nháp, không cần gửi duyệt). Phát hành sẽ bị từ chối
   nếu đề thiếu câu hỏi hoặc câu nào chưa đủ đáp án.

Đề phát hành xong, người học không thi chứng chỉ bấm "Làm bài đo trình độ" (ở bước Trình độ của onboarding hoặc cuối mỗi
giai đoạn lộ trình) sẽ nhận đề theo quy tắc ở trên.

## Kiểm tra sau khi nạp

Chạy trong SQL editor của Supabase hoặc `psql`:

```sql
-- Các đề, đúng mục đích và trạng thái
select title, status, learning_purpose, published_at
from englow3.exams
where exam_type = 'LEVEL_CHECK'
order by created_at;

-- Mỗi đề phải có đủ 50 câu và 4 đoạn nghe có audio
select e.title,
       count(distinct q.id)                                       as questions,
       count(distinct qs.id) filter (where qs.audio_object_key is not null) as audio_sets
from englow3.exams e
join englow3.exam_sections s on s.exam_id = e.id
join englow3.section_parts p on p.exam_section_id = s.id
join englow3.question_sets qs on qs.section_part_id = p.id
join englow3.questions q on q.question_set_id = qs.id
where e.exam_type = 'LEVEL_CHECK'
group by e.title;

-- Audio đã có trên bucket (4 dòng mỗi đề: 12 dòng khi cả ba đề đã tải lên)
select name from storage.objects
where bucket_id = 'exams' and name like 'level-check/%'
order by name;
```

## Gỡ đề nạp nhầm

Hệ thống không có thao tác xoá đề trong trang quản trị. Đề nạp nhầm thì **lưu trữ** (archive) để người học không được
giao nữa; đề đã lưu trữ khôi phục lại được bằng "restore". Nếu cần xoá hẳn một đề nháp chưa ai làm, xoá trực tiếp trong
database (bảng `exams` và các bảng con) và nhờ người có quyền làm giúp, vì script nạp lần sau sẽ nạp lại đề đó.

## Sửa nội dung đề

- **Khi đề còn là bản nháp:** sửa thẳng trong trang quản trị (hoặc sửa file JSON rồi xoá bản nháp và nạp lại), sau đó
  phát hành. Chỉ bản nháp và bản bị từ chối mới sửa được.
- **Khi đề đã phát hành:** không sửa tại chỗ. Đổi `key` của đề trong file JSON (ví dụ `level-check-work-v2`) để thành
  đề mới, nạp, phát hành bản mới rồi lưu trữ bản cũ. Đề mới có audio mới nên làm lại bước 2 đến 4 cho đề đó.

Chạy lại script với đề đã có sẽ **bỏ qua**, không cập nhật gì.

## Lỗi thường gặp

| Hiện tượng | Nguyên nhân và cách xử lý |
|---|---|
| `column "learning_purpose" of relation "exams" does not exist` | Database chưa lên V127. Áp migration trước. |
| `DB_URL trong file .env không phải JDBC PostgreSQL` | `DB_URL` phải bắt đầu bằng `jdbc:postgresql://`. |
| `levels per skill ... differ from the general paper's ...` | Đề theo mục đích lệch số câu mỗi trình độ so với đề chung. Sửa lại cho khớp. |
| `right answers are not spread across A-D` | Đáp án đúng dồn vào một vài vị trí. Kiểm tra lại các câu của kỹ năng đó trong file JSON. |
| `the explanation names a letter` | Phần giải thích nhắc "đáp án B", mà thứ tự lựa chọn được xếp lại khi nạp. Sửa giải thích bỏ chữ cái. |
| `upload` báo không thấy file | Chưa chạy `record` cho đúng file danh sách đó, hoặc `output/audio/toeic-voiced/` bị xoá. |
| Người học làm đề mà phần nghe im lặng | Đề được phát hành khi audio chưa có trên bucket. Chạy bước 3 cho đúng đề, không cần nạp lại. |
| Người học Công việc nhận đề chung | Đề Công việc chưa phát hành, hoặc người học chưa chọn Công việc làm **mục đích chính** (nếu chọn nhiều mục đích thì phải đánh dấu "quan trọng nhất"). |
