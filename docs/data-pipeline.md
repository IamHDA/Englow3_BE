# data_pipeline

Data pipeline cho hệ thống học tiếng Anh A1–C1 + luyện thi định dạng TOEIC.
Đặc tả gốc: [`AGENT_WORK_ORDER_ENGLISH_DATA_PIPELINE.md`](AGENT_WORK_ORDER_ENGLISH_DATA_PIPELINE.md).
Các quyết định hiện hành được ghi tại [`decisions.md`](decisions.md).
Mã nguồn nằm ở [`data_pipeline/`](../data_pipeline/) ở gốc repo.

## Cấu trúc

| Thư mục | Nội dung |
|---|---|
| `taxonomy/` | `concepts.yaml` — xương sống BKT (Phase 1) |
| `schemas/` | Pydantic models — **nguồn định nghĩa duy nhất** (Phase 2) |
| `schemas/json/` | JSON Schema **sinh tự động** từ Pydantic, không sửa tay |
| `seeds/` | Wordlist, grammar syllabus, topic taxonomy (Phase 4) |
| `generators/` | Script gọi LLM sinh nội dung (Phase 5–10) |
| `validators/` | Validation harness — reject-only, không auto-repair (Phase 3) |
| `output/` | Batch JSON đã pass validator |
| `rejects/` | Bản ghi bị từ chối + lý do. Không bao giờ tự sửa rồi cho qua |
| `reports/` | Báo cáo QA, coverage, phân bố |
| `tests/` | pytest — gồm fixture cố ý sai để chứng minh validator thật sự từ chối |

## Setup trên máy mới

```bash
git clone https://github.com/IamHDA/Englow3_BE.git
cd Englow3_BE/data_pipeline
make bootstrap
cp .env.example .env
```

`make bootstrap` tự lo hết: cài [uv](https://docs.astral.sh/uv/) vào `~/.local/bin`
nếu chưa có, tải CPython 3.12 standalone, tạo `.venv`, cài `requirements.txt`,
rồi chạy `make doctor` để xác nhận.

Không cần `sudo`, không đụng Python hệ thống, không cần Homebrew. Gỡ sạch bằng
`rm -rf .venv ~/.local/share/uv ~/.local/bin/uv`.

Nếu máy đã sẵn `python3.12` trong `PATH` thì `make install` cũng được.

**Cần Python 3.11+.** macOS mặc định là 3.9 — không chạy được. `make doctor`
sẽ báo lỗi nếu phiên bản không đạt.

## Lệnh

```bash
make doctor                        # kiểm tra môi trường
make taxonomy                      # Phase 1 — check DAG, p_* ranges, sinh summary
make schema                        # Phase 2 — Pydantic → JSON Schema + DDL
make validate BATCH=<path>         # Phase 3 — validate 1 batch
make test                          # pytest
```

## Đề level check (LEVEL_CHECK)

Đề kiểm tra trình độ của lộ trình (một lượt thi đề `LEVEL_CHECK`, không có chứng chỉ) do AI soạn bằng
`generators/generate_level_check_set.py` và nạp bằng `scripts/load_level_check.py` thành bản nháp chờ duyệt.
Admin đọc, nghe rồi duyệt ở màn admin; duyệt mới là bước xuất bản, hai script không bao giờ xuất bản. Lộ trình đưa
cho mỗi người học một đề đã xuất bản mà họ chưa làm, nên nên soạn nhiều đề song song (thường 5).

**Khung cố định** (`level_check/blueprint.py`): mọi đề theo cùng một khung để các đề song song khó như nhau.

| Section | Nội dung | Điểm | Đồng hồ |
|---|---|---|---|
| READING | 30 câu trắc nghiệm 4 lựa chọn; mỗi mức A1-C1 có 6 câu xếp từ dễ đến khó (2 ngữ pháp, 2 từ vựng, 2 đọc hiểu một đoạn ngắn) | 30 (1 điểm/câu) | 30 phút |
| LISTENING | 20 câu trắc nghiệm, mỗi mức 4 câu; 5 đoạn ghi âm (A1 đến C1) có transcript | 20 (1 điểm/câu) | 25 phút |
| SPEAKING | 3 câu `SPOKEN_RESPONSE`: `PART_1`, `PART_2`, `PART_3` | 27 (9 điểm/câu) | 10 phút |

Cả đề: 77 điểm, 65 phút, khung nộp bài 24 giờ (`submissionWindowSeconds` = 86400; backend bắt buộc có khung nộp
khi đề có section Speaking).

| Mức | Đoạn đọc (từ) | Đoạn nghe (từ) | Tốc độ nói | Số người nói |
|---|---|---|---|---|
| A1 | 30-60 | 70-110 | -25% | 2 |
| A2 | 60-100 | 110-160 | -15% | 1-2 |
| B1 | 100-150 | 160-230 | -5% | 1-2 |
| B2 | 150-200 | 230-320 | bình thường | 2-3 |
| C1 | 190-260 | 300-420 | +5% | 1-3 |

- **Mức CEFR của từng câu** nằm ở `question_category` (ví dụ `B1_GRAMMAR`, `A2_LISTENING`), vì `difficulty_level` chỉ có
  EASY/MEDIUM/HARD. `question_category` có trong payload bài thi gửi cho người học.
- **Speaking chấm theo band**: điểm = band x điểm tối đa / 9 (`IeltsBand.pointsFor`), nên câu 9 điểm cho đúng số điểm
  bằng band. Tỉ lệ điểm của section đổi sang CEFR bằng bảng `score_conversions` không gắn chứng chỉ (Speaking:
  0-32 A1, 33-43 A2, 44-60 B1, 61-76 B2, 77-93 C1, 94-100 C2; Reading và Listening: 0-24 A1, 25-44 A2, 45-59 B1,
  60-74 B2, 75-89 C1, 90-100 C2). Level check không tính band IELTS.
- **Giới hạn của khung**: mỗi mức chỉ có 6 câu Reading và 4 câu Listening, nên đoán mò làm nhiễu ngưỡng; các ngưỡng
  chuyển đổi nên được xem lại khi có dữ liệu người học thật.

**Kiểm tra** (`level_check/rules.py`): lỗi được gửi lại cho model viết lại, tối đa `--attempts` lần mỗi phần.

- Số câu đúng theo section và theo mức; mỗi câu đúng 4 lựa chọn khác nhau, không rỗng, đúng một đáp án, không có
  lựa chọn kiểu "all of the above".
- Không trùng stem trong một đề, trong một lượt chạy, hay với các đề đã sinh trước (`seeds/level_check/stems.json`,
  so gần giống); chủ đề của mỗi đề khác nhau và khác chủ đề đã dùng (`seeds/level_check/topics.json`).
- Câu Listening và câu đọc hiểu trích nguyên văn (`evidence`) từ transcript hoặc bài đọc; câu Listening xếp theo thứ
  tự đoạn ghi âm. Từ B1 trở lên đáp án đúng không được chép nguyên văn từ bài.
- Độ dài đoạn đọc, đoạn nghe và độ dài câu nằm trong khoảng của mức; transcript không có chỉ dẫn sân khấu hay markdown.
- Đáp án đúng không thường xuyên là lựa chọn dài nhất; vị trí đáp án đúng do code xếp cân bằng (mỗi chữ A-D khoảng
  20-30%), không để model tự xếp.
- Mỗi câu trắc nghiệm có giải thích bằng tiếng Việt.
- Speaking đủ ba loại: Part 1 (3 câu ngắn), Part 2 (thẻ "Describe ..." với 3 ý), Part 3 (3 câu trừu tượng).
- Đề đã dựng được kiểm tra lại lần nữa: số câu, điểm, đồng hồ, khung nộp, loại câu, thứ tự mức.

**Soạn đề** (chạy từ gốc repo, trong `.venv` của `make bootstrap`; `edge-tts` đã có trong `requirements.txt`):

```bash
# Model: nhà cung cấp chuẩn OpenAI, dùng chung biến với pipeline IELTS
export IELTS_LLM_BASE_URL=<url nhà cung cấp> IELTS_LLM_API_KEY=<key> IELTS_LLM_MODEL=<tên model>

python data_pipeline/generators/generate_level_check_set.py --dry-run           # xem khung và prompt, không gọi gì
python data_pipeline/generators/generate_level_check_set.py --count 5 --record  # 5 đề, thu audio Listening
```

| Cờ | Ý nghĩa |
|---|---|
| `--count N` | số đề viết trong một lượt (mặc định 1); mỗi đề có chủ đề riêng, đề sau tránh chủ đề và câu hỏi của đề trước |
| `--attempts N` | số lần thử mỗi phần trước khi bỏ đề (mặc định 3) |
| `--record` | thu audio Listening bằng edge-tts, mỗi đoạn một file, đoạn thấp chậm hơn; thu lại sau bằng `synthesize_ielts_trial_audio.py --set-dir <set>` |
| `--dry-run` | không gọi model, không ghi file: in khung và các prompt |
| `--brief` | gợi ý thêm về chủ đề hay độ khó (khung và luật vẫn áp dụng) |

Kết quả ở `data_pipeline/output/level_check/<set>/` (git-ignore): `paper.json`, `transcript.md`, `report.md`,
`audio/part-N.mp3`, cùng `voices.json`, `rates.json`, `components.json`. Một đề không qua kiểm tra được ghi vào
`data_pipeline/rejects/level_check/<set>/` (cũng git-ignore) kèm lỗi và câu trả lời cuối của model; đề khác trong lượt
chạy vẫn được giữ. Chủ đề và stem chỉ được ghi vào `seeds/level_check/topics.json` và `stems.json` khi cả đề đạt; hai
file này được commit (như `seeds/ielts/topics.json`) để lần sau, ở máy khác, không lặp lại.

**Nạp đề** (lệnh in ra ở cuối lượt chạy):

```bash
python scripts/load_level_check.py --base-url https://<backend> \
  --set-dir data_pipeline/output/level_check/<set-1> data_pipeline/output/level_check/<set-2>
```

Script hỏi email và mật khẩu của tài khoản STAFF hoặc ADMIN rồi tự đăng nhập Supabase (cùng cách đăng nhập bằng mật
khẩu của web app). Mật khẩu gõ không hiện trên màn hình, không bị lưu, in hay ghi log; gõ sai được thử lại tối đa 3 lần.
`--email <email>` bỏ câu hỏi email (mật khẩu luôn được hỏi, không có cờ). Đăng nhập xong script gọi `GET /api/user/me`: tài
khoản không phải STAFF/ADMIN thì dừng trước khi tạo bất cứ thứ gì. Token hết hạn sau 1 giờ nhưng được tự làm mới (khi còn
dưới 5 phút) trước mỗi request, nên một lượt nạp nhiều đề kèm audio không bị đứt giữa chừng.

Để chỉ phải gõ email và mật khẩu, thêm hai biến vào `.env` ở gốc repo (mẫu có trong `.env.example`; chưa có thì script hỏi):

```bash
SUPABASE_URL=https://<project-ref>.supabase.co   # bỏ qua được: lấy từ SUPABASE_ISSUER_URI (bỏ /auth/v1) đã có trong .env
SUPABASE_PUBLISHABLE_KEY=<publishable key>       # key công khai: Supabase -> Project Settings -> API (không phải secret key)
```

`--supabase-url` chọn project khác cho một lần chạy. Tài khoản tạo bằng Google không có mật khẩu (Supabase trả lời giống
hệt khi sai mật khẩu): đặt mật khẩu bằng "Quên mật khẩu" ở trang đăng nhập, hoặc đặt `ENGLOW_TOKEN` (access token của tài
khoản STAFF/ADMIN, lấy từ tab Network của trình duyệt); khi `ENGLOW_TOKEN` có giá trị, script dùng nó và không hỏi gì.

Với mỗi thư mục, script tạo bản nháp từ `paper.json`, tải `audio/part-N.mp3` lên và gắn vào Listening part N, lưu lại
rồi gửi duyệt. Tất cả thư mục được kiểm tra trước (không tạo gì nếu thiếu audio hay không phải đề level check, và chưa hỏi
mật khẩu); một đề lỗi không chặn các đề còn lại, và script in `--exam-id <id>` để chạy tiếp bản nháp đó thay vì tạo bản
sao. Chỉ dùng thư viện chuẩn; `--direct-upload` đẩy audio thẳng vào bucket (cần `S3_*` trong `.env`) khi backend quá
chậm. Phần dùng chung với `load_ielts_trial.py` nằm ở `scripts/admin_api.py` (gọi API admin) và `scripts/admin_login.py`
(đăng nhập).

**Admin duyệt**: mở từng đề ở màn duyệt, đọc từng câu (mức CEFR ở category), nghe từng đoạn ghi âm, đọc ba đề nói rồi
mới duyệt. Rule chỉ kiểm được số câu, độ dài, trích dẫn và cách viết; chúng không biết một câu có thật sự đúng mức CEFR
hay một lựa chọn sai có bào chữa được không. Đề đã duyệt đi thẳng tới người học.

## Trạng thái

Xem [TODO.md](TODO.md) — checklist từng phase và danh sách blocker đang chờ quyết.

## Biên runtime backend

Pipeline không ghi thẳng vào database. Flashcard batch đi qua
`flashcard.helper.FlashcardImport` và `flashcard.service.AdminFlashcardService`;
shadowing batch đi qua `dictation.helper.DictationImport` và
`dictation.service.AdminDictationService`. CLI import nhiều loại nội dung nằm ở
`tooling.pipeline.PipelineImportRunner`, chỉ điều phối các service contract và luôn
tạo draft để review.

## Ràng buộc bất di bất dịch

- Model dữ liệu định nghĩa **một lần** trong Pydantic. JSON Schema sinh ra từ đó.
- Validation là **reject-only**. Không auto-repair.
- Mọi JSON: UTF-8, `ensure_ascii=false`.
- ID sinh bằng hash tất định → pipeline idempotent.
- `is_ai_generated = true` bắt buộc trên mọi batch.
- TOEIC® là nhãn hiệu ETS — dùng "TOEIC-format practice" / "Đề luyện theo định dạng TOEIC".
- Không secret trong repo. Key đọc từ env.
