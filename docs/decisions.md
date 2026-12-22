# Quyết định đã chốt

Các blocker đang treo được chốt ngày **2026-08-06**. Mỗi mục ghi lựa chọn, lý do,
và cái gì phải làm lại nếu đổi ý.

---

## D1 — Dữ liệu học liệu chỉ lưu local, không đẩy git

**Chốt:** `output/**/*.json`, `output/media/`, `output/exams/individual_sets/`,
`sources/`, `seeds/vocab_seed.csv`, `seeds/by_level/`, `seeds/raw/`,
`rejects/*.json` đều nằm trong `.gitignore`.

**Vẫn nằm trong git:** script sinh dữ liệu, schema, taxonomy, validator, báo cáo QA
và file attribution/licence.
Nghĩa là repo giữ *cách tạo ra* dữ liệu, không giữ *dữ liệu*.

**Lý do:**
- Đề thi, flashcard, bài nghe chép là sản phẩm, không phải mã nguồn. Diff của 3000 dòng CSV
  hay vài nghìn item JSON không ai đọc được, và làm repo phình theo mỗi lần regenerate.
- Gỡ luôn nghĩa vụ share-alike: wordlist nguồn là CC BY-SA, nhưng share-alike chỉ
  phát sinh khi **phân phối**. Không đẩy lên repo công khai = không phân phối.
  Xem [ATTRIBUTION.md](../data_pipeline/seeds/ATTRIBUTION.md).

**Dựng lại trên máy mới:**
```bash
cd data_pipeline/seeds/raw && ./fetch_wordlists.sh   # tải wordlist gốc
cd ../.. && make seed                                # dựng vocab_seed.csv
make sources                                         # tải corpus mở đã pin commit/hash
```

**Hệ quả phải nhớ:** dữ liệu không có bản sao trên remote. Cần cơ chế backup riêng
trước khi Phase 5–9 sinh ra khối lượng lớn nội dung tốn tiền LLM.

---

## D6 — Chưa dùng DB; lưu thẳng ra đĩa theo bố cục map 1-1 với bảng

**Chốt:** hai tầng — `output/<module>/` là batch do generator sinh, `output/_db/`
là tầng staging phẳng, mỗi file JSONL ứng với một bảng. Chi tiết 21 bảng và thứ tự
nạp: [storage-layout.md](storage-layout.md).

**Lý do:** Phase 2–10 không cần DB, chỉ Phase 11 mới cần. Tách sẵn tầng staging thì
lúc nạp vào Postgres chỉ là đọc file và `INSERT`, không phải viết lại logic làm phẳng.
Ba việc khiến bước đó dễ: `concept_ids` tách thành bảng nối thay vì mảng khoá ngoại;
khoá chính dùng `stable_id()` có sẵn nên `ON CONFLICT DO UPDATE` idempotent; cột
`embedding` để `NULL` lúc nạp, sinh vector là bước riêng.

**Hệ quả:** blocker **B1** (không có Postgres) không chặn gì cho tới Phase 11.

---

## D2 — Embedding: 1024 chiều, `bge-m3`

**Chốt:** [schemas/embedding_config.yaml](../data_pipeline/schemas/embedding_config.yaml) — `dimension: 1024`, `BAAI/bge-m3`, chạy local, normalize L2, index HNSW `vector_cosine_ops`.

**Lý do:** quyết định thật sự không phải chọn model mà là chốt **số chiều**, vì cột
`vector(N)` đổi N là phải drop cột, dựng lại index, sinh lại toàn bộ embedding.
1024 là số chiều chung của cả ba lựa chọn thực tế — `bge-m3`, `voyage-3.5`,
`multilingual-e5-large` — nên đổi model về sau chỉ tốn thời gian re-embed.

Chọn local làm mặc định vì `embedding_text` (§2.7) chỉ có tiếng Anh, khối lượng lớn
(3000 flashcard + ~1200 exam item), và sẽ sinh lại nhiều lần trong lúc phát triển.
Anthropic không có embeddings API; bên được khuyến nghị là Voyage AI — `voyage-3.5`
để sẵn làm phương án trả phí, cùng 1024 chiều nên thay được không cần migration.

**Gỡ blocker B3** → DDL Phase 2 viết được `vector(1024)`.

---

## D3 — Thêm `octanove` vào enum `cefr_source`

**Chốt:** enum thành `evp | cefrj | octanove | ngsl_band | llm_estimate | human_verified`.

**Lý do:** 600/3000 từ band C1 đến từ Octanove Vocabulary Profile — dataset riêng của
bên thứ ba, không phải CEFR-J. Gán bừa thành `cefrj` là khai sai nguồn, trái §0.4
("CEFR level phải có `cefr_source` truy vết được"). Thêm một giá trị enum rẻ hơn
nhiều so với mất truy vết trên 20% dữ liệu.

Đây là **thêm field ngoài schema đã duyệt** theo §3.4 — ghi rõ ở đây thay vì làm lặng lẽ.

---

## D4 — Ngân hàng câu hỏi tách khỏi bộ đề (`bank/` + `sets/`)

**Chốt:** áp dụng cấu trúc trong [exam-set-structure.md](exam-set-structure.md).
Lệch với §3.3 của work order (quy ước phẳng), nhưng quy ước đặt tên file **bên trong**
`bank/` vẫn giữ đúng §3.3.

**Lý do:** §2.4 và lỗi P1-12 nói `item_id` ổn định và tái sử dụng qua nhiều đề,
`position` mới thuộc về một đề cụ thể. Lưu mỗi bộ đề thành một bản sao câu hỏi thì
sửa một chỗ lệch các chỗ còn lại, và `stable_id` mất ý nghĩa idempotent.

---

## D5 — 3 bộ đề + `quick_exercises` 12 câu/point + syllabus mở ra A1–C1

**Chốt:** phương án (a) cho blocker B7.

**Lý do:** tính bằng code — 90 grammar concept cần ≥900 item để BKT hội tụ ở ngưỡng 10.
Part 5+6 chỉ cho 46 item/bộ đề, nên giải bằng bộ đề sẽ cần 20 bộ, không khả thi.

| Nguồn | Công thức | Item |
|---|---|---:|
| Phase 6 `quick_exercises` | 90 concept × 12 câu | 1080 |
| 3 bộ đề Part 5+6 | 3 × 46 | 138 |
| | **Tổng** | **1218** → **13.5/concept** ✅ |

Work order Phase 4 hiện chỉ định syllabus **B1–C1**, để hở 41 concept A1–A2 không có
item nào — nên mở ra **A1–C1**.

**Sửa so với work order:** `quick_exercises` 5 → 12 câu/point (Phase 6);
`grammar_syllabus.yaml` phủ A1–C1 thay vì B1–C1 (Phase 4).

---

## D7 — Owner từ chối 3 ràng buộc tôi thêm ngoài spec

**Chốt:** gỡ cả ba khỏi schema và DDL.

| # | Ràng buộc đã gỡ | Hệ quả để lại |
|---|---|---|
| R1 | `irt_params` không được khai `calibrated` khi `n_responses` chưa đủ | `calibration_status` **không được cưỡng chế**. Phase 12 phải tính lại độ tin cậy từ `n_responses` thật, đừng đọc cột này |
| R2 | `ExamSet.title` phải kèm "format"/"định dạng" khi có chữ TOEIC | §0.7 vẫn áp dụng nhưng do con người giữ. Generator Phase 7 phải đặt title đúng ngay từ đầu vì không có lưới chắn |
| R3 | Nhãn option phải liên tục A,B,C[,D] | Nhãn trùng hoặc nhảy cóc lọt qua schema. Nếu gặp ở Phase 7 thì phải bắt bằng QA thủ công |

Ghi lại để sau này gặp lỗi tương ứng thì biết ngay là do đã cố ý bỏ lưới chắn,
chứ không phải sót.

---

## D8 — DDL đặt tại `src/main/resources/db/migration/V1__content_tables.sql`

**Chốt:** `make schema` ghi thẳng vào thư mục Flyway của Spring Boot. Gỡ blocker B4.

**Lý do:** Flyway phải là chủ sở hữu schema duy nhất (`ddl-auto: validate`).
Để DDL ở chỗ khác nghĩa là có hai nguồn schema, sớm muộn cũng lệch.

⚠️ **Flyway không bao giờ được sửa migration đã chạy.** Một khi V1 đã áp lên một
DB thật, mọi thay đổi schema phải là V2, V3... `make schema` sinh đè lên V1 chỉ
an toàn **trước** lần chạy đầu tiên.

---

## Đề IELTS

Chốt ngày **2026-11-05**. Danh sách đầy đủ, kể cả các quyết định còn đang bàn
(D-IELTS-3, 5, 6, 8, 9), nằm ở [ielts-readiness-checklist.md](ielts-readiness-checklist.md).

### D-IELTS-1 — Tự viết đề, không cào

**Chốt:** mọi đề IELTS là nội dung gốc, do người hoặc agent viết qua `data_pipeline`.
Đề mẫu của British Council, IDP, ielts.org và Cambridge chỉ dùng để tham khảo format
và độ khó. Không chép, không cào, kể cả từ các site đề bên thứ ba.

**Lý do:** đề mẫu chính thức chỉ cho dùng cá nhân, phi thương mại. Muốn đăng lại hay
sửa thì phải có giấy phép bằng văn bản. Các site bên thứ ba thường đăng lại đề trong
sách Cambridge, nên không có quyền cấp phép cho ai. Đây cũng là kết luận đã có với
TOEIC trong [source_data_status.md](../data_pipeline/reports/source_data_status.md).

**Đổi ý thì:** muốn dùng đề có bản quyền thì phải có hợp đồng với Cambridge trước khi
nạp. Các đề tự viết vẫn giữ được.

### D-IELTS-2 — Làm Academic trước

**Chốt:** đợt đầu gồm Listening, Reading Academic, Writing Task 1 Academic (tả biểu đồ),
Writing Task 2 và Speaking. Làm sau: Reading General Training và Writing Task 1 GT
(viết thư).

**Lý do:** Listening, Writing Task 2 và Speaking giống nhau ở cả hai loại; chỉ Reading và
Writing Task 1 khác. Làm Academic trước thì GT về sau chỉ phải thêm hai phần khác biệt.

**Hệ quả:** đề mock đợt đầu có `certificate_variant = ACADEMIC`. `score_conversions`
đợt đầu chỉ cần bảng Listening và bảng Reading `ACADEMIC`.

**Đổi ý thì:** không mất gì; GT chỉ là phần thêm vào.

### D-IELTS-3 — "Choose TWO/THREE letters" là một câu nhiều điểm

**Chốt:** một câu `MULTIPLE_CHOICE` có N đáp án đúng thì được N điểm. Mỗi lựa chọn đúng
được 1 điểm, không tính thứ tự. FE cho chọn tối đa N; BE từ chối bài nộp chọn nhiều hơn N.

**Lý do:** nếu tách thành N câu thì phải chấm theo cặp, vì "câu 21 = B, câu 22 = D" và
ngược lại đều phải tính là đúng. Gộp thành một câu thì quy tắc nằm gọn trong một entity.

**Hệ quả:**
- Khi hiển thị, câu này chiếm N số ("21–22"), nên cách đánh số câu (D-IELTS-5) phải tính
  được điều này.
- Số câu của lượt thi (`question_count`) sẽ ít hơn 40, dù tổng điểm vẫn là 40.

**Đã kiểm tra (2026-11-05):** DB thật chưa có câu `MULTIPLE_CHOICE` nào. Query dùng để
kiểm tra (các bảng nằm trong schema `englow3`, không phải `public`):
`select question_type, count(*) from englow3.questions group by question_type`.

Vì vậy đổi thẳng cách chấm của `MULTIPLE_CHOICE` sang điểm từng phần, không cần loại câu
mới. Chạy lại query này ngay trước khi triển khai thay đổi cách chấm: nếu lúc đó đã có
câu `MULTIPLE_CHOICE`, điểm của các câu đó sẽ đổi theo.

**Đổi ý thì:** muốn tách câu về sau thì phải viết lại dữ liệu của các câu đã có.

### D-IELTS-4 — Chấm câu điền từ: code chỉ chuẩn hoá tối thiểu, biến thể nằm ở dữ liệu

**Chốt:** code chỉ chuẩn hoá hai thứ:
- không phân biệt hoa thường;
- bỏ khoảng trắng thừa ở đầu, ở cuối và giữa các từ.

Mọi biến thể khác do người viết đề liệt kê, mỗi biến thể một dòng trong
`question_accepted_answers`:
- cách viết Anh-Anh và Anh-Mỹ: `colour`, `color`;
- số viết bằng chữ và bằng số: `3`, `three`;
- có và không có từ tuỳ chọn: `museum`, `the museum`.

Sai chính tả thì tính là sai. Không đáp án nào được vượt giới hạn số từ của câu.

**Lý do:** kết quả chấm đoán trước được. Khi chấm sai một đáp án, sửa dữ liệu của câu
đó chứ không phải sửa code rồi chấm lại mọi đề.

**Hệ quả:** validator của pipeline phải kiểm tra mọi đáp án được chấp nhận đều nằm
trong giới hạn số từ của câu.

**Đổi ý thì:** nếu sau này code tự hiểu được số hay biến thể chính tả, các dòng đã liệt
kê vẫn đúng, chỉ thành thừa.

**Cập nhật (2026-12):** code nay hiểu cách viết khác nhau của cùng một thứ
(`shared.text.AnswerMatcher`, xem `docs/module-map.md` phần `exam`): số bằng chữ và bằng
số, số thứ tự, ngày, giờ, tiền, phần trăm, phân số đơn giản, khoảng (`30-40`), dấu câu
quanh đáp án và dấu nháy cong. Các dòng đã liệt kê vẫn đúng. Biến thể chính tả Anh-Mỹ, số
ít/số nhiều và từ tuỳ chọn (`museum`, `the museum`) vẫn phải liệt kê; sai chính tả vẫn là sai.
Đáp án phân biệt hoa thường vẫn chỉ được bỏ khoảng trắng thừa.

### D-IELTS-5 — Ô trống đánh dấu theo thứ tự trong nhóm; số câu do BE tính

**Chốt:**
- Ô trống trong `question_sets.content` được đánh dấu bằng `{{n}}`, với n là **vị trí**
  của câu trong nhóm đó, xếp theo `questions.order_no` (`{{1}}` là câu đầu tiên của nhóm,
  `{{2}}` là câu thứ hai…). FE thay mỗi dấu bằng ô nhập của câu tương ứng.
  - Đếm theo vị trí chứ không dùng thẳng `order_no`: editor đánh `order_no` liên tục cả đề
    (nhóm thứ hai bắt đầu từ 11), nên `{{1}}` ở nhóm thứ hai sẽ không khớp câu nào. Lỗi này
    lộ ra khi chạy thử đề đầu tiên (`ielts/academic-trial-paper-1.json`).
- Số câu hiển thị không lưu vào DB. BE tính ở một chỗ rồi trả qua API (`numberFrom`,
  `numberTo`); FE thôi tự đếm.
- Quy tắc tính:
  - IELTS đánh lại từ 1 ở mỗi section; TOEIC đánh liên tục cả đề.
  - Câu N điểm (D-IELTS-3) chiếm N số.
  - Số được tính trên cả đề, nên một lượt PRACTICE vẫn giữ số câu của đề đầy đủ.

**Lý do:**
- Chèn thêm câu ở đầu đề thì không phải sửa dấu ở các nhóm phía sau.
- Mỗi lần lưu, nội dung đề bị xoá rồi ghi lại (`ExamContentService.deleteContent`),
  nên số câu lưu sẵn cũng sẽ bị tính lại mỗi lần. Lưu vào DB chỉ thêm nguy cơ lệch, thêm
  một migration, và phải điền số cho mọi đề TOEIC đang có.
- BE dùng lại được cùng con số cho thông báo lỗi và cho tutor ("câu 14").

**Hệ quả:**
- FE hiện đánh số liên tục qua cả đề (`ExamSittingView`, `flatMap`), nên Reading IELTS
  đang hiện câu 41–80. Phải sửa cùng lúc.
- Lỗi `EXAM_HAS_INCOMPLETE_QUESTION` nên báo theo số câu hiển thị, thay vì `order_no`
  trong nhóm.
- Validator của pipeline phải kiểm tra: mỗi dấu `{{n}}` ứng với đúng một câu điền từ
  trong nhóm, và không câu nào có hai dấu.

**Đổi ý thì:** nếu sau này cần đặt số câu tuỳ ý thì mới thêm cột; các dấu `{{n}}` không
phải đổi.

### D-IELTS-6 — Band tổng chỉ có từ full test 4 kỹ năng

**Chốt:**
- Band tổng IELTS chỉ có từ một lượt full test (D-IELTS-10). Cách tính theo IELTS:
  trung bình 4 kỹ năng; phần lẻ .25 làm tròn lên .5, phần lẻ .75 làm tròn lên số nguyên
  kế tiếp.
- **Band tạm:** khi đã có band Listening và Reading, band tạm là band thấp hơn trong
  hai band đó. Ghi rõ "chỉ dựa trên Listening và Reading". Khi đủ 4 kỹ năng thì band
  chính thức thay vào.
- Đề L+R làm riêng, ngoài full test, chỉ để luyện tập: hiện band từng kỹ năng, không
  ra band tổng.
- Mốc thi thử trên roadmap chỉ tính band chính thức của full test.
  - Đã làm (V083): với mục tiêu IELTS, roadmap chỉ đưa full test vào danh sách mốc thi
    thử. Hệ quả: **chưa có full test nào được xuất bản thì không tạo được roadmap IELTS**
    (báo "There is not enough published content to plan this goal yet"). Mốc TOEIC vẫn
    dùng đề như cũ.

**Lý do:**
- Đề L+R thiếu hai kỹ năng thường kéo band tổng xuống, nên trung bình L+R dễ làm học
  viên tưởng mình đã đạt.
- `NEEDS_REVIEW` nghĩa là AI chưa chấm, nên chưa có điểm nào (`AssessmentAttempt.submit`,
  `requestReview`). Vì vậy band tạm chỉ có thể lấy từ L và R, hai phần chấm ngay khi
  nộp.
- Lấy band thấp hơn, vì thà đánh giá thấp còn hơn để học viên tưởng mình đã đạt.

**Band từng kỹ năng**, tính theo cách IELTS:
- Writing: Task 2 tính gấp đôi Task 1, tức (Task 1 + 2 × Task 2) / 3.
- Speaking: trung bình 3 part (D-IELTS-8). Thi thật thì giám khảo cho một band cho cả
  bài; khi mỗi part được chấm riêng, trung bình 3 part là cách gần nhất với điều đó.
- Mọi band đều làm tròn theo cùng quy tắc với band tổng: về nửa band gần nhất, phần lẻ
  .25 và .75 làm tròn lên.

**Đổi ý thì:** chỉ đổi phép tính, không đổi dữ liệu. Các lượt đã có điểm nên giữ band
đã tính lúc đó.

### D-IELTS-7 — Listening: FULL phát một lần, PRACTICE tua thoải mái

**Chốt:**
- Chế độ FULL: audio phát một lần, không tua, không dừng. Cuối bài có 2 phút kiểm tra
  đáp án, như bản thi trên máy tính.
- Chế độ PRACTICE: tua và dừng thoải mái.

**Hệ quả:**
- Thời gian của section Listening ở chế độ FULL bằng tổng thời lượng audio cộng 120
  giây.
- Chỉ FE chặn được việc phát lại; BE không biết audio đã phát bao nhiêu lần. Tải lại
  trang không được phát lại từ đầu, mà phải chạy tiếp từ mốc ứng với thời gian đã trôi.

**Đổi ý thì:** chỉ đổi phía FE, dữ liệu không ảnh hưởng.

### D-IELTS-8 — Speaking: mỗi part một lần ghi

**Chốt:**
- Part 1, 2 và 3 là ba task riêng (`PART_1`, `PART_2`, `PART_3`). Mỗi part có một bản ghi
  và một kết quả chấm.
- Part 1 và Part 3: bấm ghi một lần, các câu hỏi hiện lần lượt trong lúc ghi. FE dừng ghi
  khi đủ 5 phút.
- Part 2: FE đếm 60 giây chuẩn bị (không ghi âm), sau đó ghi tối đa 2 phút.

**Lý do:**
- Trong từng part, cách làm này gần với thi thật, mà vẫn nằm trong giới hạn hiện có:
  file WAV tối đa 10 MB (`AssessmentServiceImpl.java:100`) và tối đa 5 phút
  (`ai_service/app/providers/speech.py`).
- Tiêu chí Speaking của IELTS không chấm theo từng câu hỏi, nên một bản ghi cho cả part
  vẫn đủ để AI chấm.
- Lỗi mạng chỉ làm mất một part, không mất cả bài.
- Không phải đổi DB.

**Hệ quả:**
- Câu hỏi của Part 1 và Part 3 nằm trong `instructions` của task. Cần quy ước cách ghi
  danh sách câu hỏi trong đó, để FE tách ra và hiện lần lượt.
- Band Speaking của một bài full test được gộp từ 3 part; cách gộp chốt cùng D-IELTS-6.

**Đổi ý thì:** muốn ghi cả bài trong một lần thì phải nâng giới hạn audio và thêm một
loại task. Các task đã viết vẫn dùng được làm từng part.

### D-IELTS-9 — AI chấm Writing Task 1 bằng số liệu dạng text

**Chốt:**
- Số liệu của biểu đồ ghi dạng text trong `assessment_tasks.rubric_notes`. AI chấm nhận
  trường này qua bản snapshot của task (`AssessmentServiceImpl.java:108`).
- Ảnh biểu đồ được vẽ bằng code từ chính bộ số liệu đó (ví dụ matplotlib trong
  pipeline), để ảnh học viên thấy và số liệu AI đọc luôn khớp nhau.
- Bản đồ và sơ đồ quy trình không có số liệu thì mô tả bằng lời trong `rubric_notes`.

**Lý do:** `ai_service/app/providers/llm.py` chỉ gửi text cho Groq. Muốn gửi ảnh thì
phải sửa ai_service và đổi sang một model đọc được ảnh. Chấm theo text cũng cho kết quả
ổn định hơn.

**Hệ quả:**
- Vẫn cần thêm cột ảnh vào `assessment_tasks` để học viên xem được biểu đồ.
- Học viên đọc được `rubric_notes` sau khi bài đã chấm xong (`hideSolution` chỉ áp dụng
  khi bài chưa `COMPLETED`). Số liệu thì không sao, vì nó vốn hiện trên biểu đồ. Nhưng
  không ghi vào đây điều gì không muốn học viên thấy.

**Đổi ý thì:** chuyển sang gửi ảnh thì số liệu đã ghi vẫn dùng được làm thông tin bổ sung
cho AI.

### D-IELTS-10 — Full test là test đầu vào của người học IELTS, đặt ở module `exam`

> **Đã được thay bằng [D-EXAM-1](#d-exam-1--gộp-đề-và-bài-làm-writingspeaking-vào-exam-tách-module-grading-chỉ-lo-chấm)** (bước 7, 2026-12-03): full test, module `assessment` và các bảng của chúng đã bị bỏ khỏi code và DB. Mục này chỉ còn là lịch sử quyết định.

**Chốt:**
- Một full test gồm một đề L+R, Writing Task 1, Writing Task 2 và Speaking Part 1, 2,
  3. Mỗi phần vẫn do module của nó chấm. Lượt full test chỉ nối các lượt làm bài lại
  và tính band (D-IELTS-6).
- Full test là **test đầu vào** của người học IELTS, thay cho đề `PLACEMENT` dùng chung
  hiện nay. Học viên đi tiếp onboarding với band tạm. Khi có band chính thức, trình độ
  được cập nhật mà không phải làm lại onboarding.
- Học viên không có roadmap cũng tự chọn làm được trong thư viện đề.
- **Chỉ người học có mục tiêu IELTS** được làm full test.
  - Người học TOEIC không làm full test IELTS; test đầu vào của họ vẫn là đề
    `PLACEMENT`.
  - Người không học chứng chỉ vẫn dùng level check của roadmap.
  - Vì vậy full test luôn giữ đúng format và độ dài của bài thi IELTS.
- Full test được tạo và duyệt theo **cùng quy trình duyệt như đề**: nháp, gửi duyệt,
  duyệt hoặc từ chối, xuất bản. Full test chỉ xuất bản được khi đề L+R và cả 5 task đều
  đã xuất bản và đúng loại IELTS. Đây là luật nằm trong entity.
- Phần gom thuộc module `exam`; xem mục `exam` trong [module-map.md](module-map.md).

**Lý do:**
- Full test phải tồn tại cả khi không có roadmap, nên không đặt ở `roadmap`.
- `exam` đã sở hữu đề mock và lượt thi.
- Phần gom không có luật nào ngoài việc cộng band, nên tạo module riêng là thừa.
- Level check của roadmap đã gom `exam` với `assessment` theo đúng kiểu này.

**Hệ quả:**
- DB: thêm 2 bảng trong `exam` (định nghĩa full test và lượt full test).
  `roadmap_milestones` phải trỏ được tới full test.
- `user.api.PlacementRecorder` cần thêm một hàm ghi band IELTS. DB không phải đổi:
  `learner_profiles.current_score` đã có, và CEFR lấy từ `score_conversions.cefr_level`.
- `assessment.api` cần thêm một reader cho band Writing. `SpeakingLevelReader` hiện chỉ
  có cho Speaking.
- Chấm tự động Writing/Speaking **mặc định tắt** (`ASSESSMENT_AUTOMATIC_WRITING=false`,
  `ASSESSMENT_AUTOMATIC_SPEAKING=false`). Nếu môi trường thật cũng tắt, mọi band chính
  thức đều phải chờ staff chấm.

**Thời hạn làm bài:**
- Học viên được nghỉ giữa các phần, miễn là nộp đủ các phần trong **7 ngày** tính từ lúc
  bắt đầu lượt full test. Mỗi phần vẫn có giờ làm riêng.
- Hạn 7 ngày chỉ tính cho việc **nộp bài**. Bài nộp trước hạn vẫn được tính khi chấm xong
  sau hạn, kể cả khi phải chờ staff chấm.
- Quá hạn mà chưa nộp đủ thì lượt full test đóng lại. Band tạm đã ghi vào hồ sơ vẫn giữ
  nguyên; muốn có band tổng thì làm một lượt full test mới.
- Chọn 7 ngày vì IELTS thật cũng cho thi Speaking trong khoảng 7 ngày trước hoặc sau ba
  kỹ năng kia.
- Chấm cũng có hạn: **7 ngày sau hạn nộp** (`FullTestSitting.GRADING_WINDOW`). Hết hạn mà
  còn phần chưa có band thì lượt đóng (`EXPIRED`), giữ band tạm. Nếu không có hạn này,
  một bài AI bỏ cuộc (`FAILED`) mà học viên không gửi lại, hoặc một bài chờ staff mà
  không ai chấm, sẽ giữ lượt ở `AWAITING_GRADES` mãi.
- Màn hình lượt thi hiện trạng thái chấm của từng phần (`FullTestPartGrading`: đang chấm,
  chờ người chấm, lỗi, đã chấm), để học viên biết phần nào cần "Chấm lại" hoặc "Gửi
  người chấm" trước hạn chấm. Trạng thái đọc từ `assessment` mỗi lần xem, không lưu.

**Đổi ý thì:** chuyển phần gom sang module khác thì phải chuyển 2 bảng và các listener.
Các lượt làm bài trong `exam` và `assessment` không ảnh hưởng.

### D-IELTS-11 — Thư viện đề IELTS là thư viện full test

> **Đã được thay bằng [D-EXAM-1](#d-exam-1--gộp-đề-và-bài-làm-writingspeaking-vào-exam-tách-module-grading-chỉ-lo-chấm)** (bước 7, 2026-12-03): full test, module `assessment` và các bảng của chúng đã bị bỏ khỏi code và DB. Mục này chỉ còn là lịch sử quyết định.
>
> **Đã bị thay (bước 6, 2026-12-02):** danh mục người học không còn ẩn mọi đề IELTS, chỉ ẩn đề thiếu section Writing/Speaking; phần còn lại của mục này chờ bước 7.

**Chốt:**
- IELTS không có đề L+R lẻ. Đề L+R chỉ là phần Listening + Reading của một full test,
  nên danh mục đề của người học (`GET /api/exams`, cả hai cách sắp xếp) **không trả đề
  IELTS**. Admin vẫn thấy đủ trong danh sách soạn đề.
- Tab IELTS Academic / General trên thư viện liệt kê full test theo `certificateVariant`.
  Không còn nút "IELTS Full Test" riêng.
- Trang một full test có hai chế độ, giống đề TOEIC:
  - **Luyện tập:** chọn part Listening/Reading của đề L+R (lượt `PRACTICE`, không
    tính tiến độ), hoặc làm riêng từng task Writing/Speaking. Không ra band tổng.
  - **Thi thật:** mở lượt full test, giữ nguyên quy tắc 7 ngày của D-IELTS-10.
- Mở thẳng một đề IELTS (không qua lượt full test) chỉ cho luyện tập. Phần thi thật
  dẫn về full test.

**Lý do:** người học IELTS nghĩ theo bài thi 4 kỹ năng. Để đề L+R và full test ở hai
chỗ thì họ phải tự hiểu hai thứ khác nhau ra sao, mà đề L+R làm riêng cũng không cho
band tổng (D-IELTS-6).

**Còn hở:** backend vẫn nhận lượt `FULL` trên đề IELTS mở ngoài lượt full test. Giao diện
không còn đường dẫn tới đó; chặn ở entity khi cần.

---

### D-EXAM-1 — Gộp đề và bài làm Writing/Speaking vào `exam`, tách module `grading` chỉ lo chấm

**Trạng thái:** đã chốt ngày 2026-11-29, **đã làm xong phần backend** (7 bước, bước 7 ngày 2026-12-03). D-IELTS-10 và
D-IELTS-11 chỉ còn là lịch sử; [module-map.md](module-map.md) mô tả code hiện tại. Còn lại phía BFF/web/mobile: bỏ các route
và trường của `assessment`/full test (xem bước 7).

**Chốt:**
- **Một đề thi chứa được cả bốn kỹ năng.** Đề bài Writing và Speaking là câu hỏi trong
  `exam` (loại câu viết và loại câu ghi âm), không còn là `assessment_tasks`. Bỏ lệnh chặn
  `EXAM_PRODUCTIVE_SECTION`. Ghi chú chấm, bài mẫu, số từ tối thiểu nằm trên câu hỏi; ảnh
  biểu đồ Task 1 dùng chỗ ảnh sẵn có của part hoặc question set.
- **Bài làm Writing/Speaking nằm trong `attempt_answers`** (đã có sẵn `text_answer`,
  `audio_object_key`, `grading_status`; cột `feedback` chưa từng được dùng nên V135 đã bỏ, nhận xét nằm ở
  `answer_gradings.report`); `exam` chỉ lưu band của mỗi bài để tính band
  section và band tổng. File ghi âm là media riêng của lượt thi, nên `exam` cấp vé tải lên.
- **Đề của người học (`GET /api/exam-attempts/{id}/paper`) mang `taskType`** của câu Writing/Speaking (null ở câu khác) để màn kết quả
  gọi đúng tên tiêu chí đầu ("Task Achievement" cho TASK_1, "Task Response" cho TASK_2); vẫn không có ghi chú chấm hay bài mẫu.
- **Tiêu chí chấm nằm ở `grading`** (chốt 2026-11-29, thay cho việc dùng lại `grading_criteria` và
  `attempt_answer_criterion_scores`): định nghĩa bốn tiêu chí của mỗi kỹ năng nằm trong code
  (`grading.helper.GradingRubric` và prompt gửi AI) vì tiêu chí IELTS gần như không đổi; điểm và nhận
  xét từng tiêu chí của mỗi lần chấm nằm trong `answer_gradings.report`, có đủ lịch sử. Màn kết quả đọc
  chi tiết từ `grading`. Chỉ cần một bảng tiêu chí (đặt trong `grading`) khi admin phải tự đổi bộ tiêu
  chí mà không sửa code.
- **IELTS full test là một đề bốn section**, không còn lớp full test bọc ngoài. Thư viện
  thi thử chỉ còn một nguồn (`/api/exams`), đề IELTS quay lại danh mục của người học.
  **Đã làm 2026-12-02 (bước 6):** danh mục `/api/exams` (cả hai cách sắp xếp) liệt kê đề IELTS đã xuất bản khi có đủ bốn section
  (Listening, Reading, Writing, Speaking), lọc được theo chứng chỉ; đề IELTS chỉ có Listening/Reading (thành phần full test cũ) vẫn ẩn
  (từng là thành phần của full test cũ, đã bỏ ở bước 7) vẫn ẩn.
  **Đã làm 2026-12-03 (bước 6):** lượt thi đề IELTS bốn section (không phải luyện) ghi band vào hồ sơ như full test cũ: band tạm (thấp hơn của Listening và Reading) khi cả hai đã có band, band chính thức khi chấm xong và ghi lại khi chấm lại làm đổi band.
- **Level check là một đề `LEVEL_CHECK` ba section** (Reading, Listening, Speaking).
  Section Speaking của đề `LEVEL_CHECK` được bỏ qua; mọi section khác và mọi loại đề khác
  là bắt buộc. Luật này nằm trong entity `ExamAttempt`, **không** thành cờ trên
  `exam_sections`: hiện chỉ có đúng một trường hợp, và một cờ thì admin có thể bật nhầm
  cho đề IELTS (D-IELTS-6 cần đủ bốn kỹ năng).
- **Level check là lượt thi đề `LEVEL_CHECK`** (chốt 2026-12-02, bước 5): không còn bảng `level_checks`. Khi lượt thi có kết
  quả, `roadmap` quy đổi Reading (từ vựng/ngữ pháp), Listening và Speaking của cùng lượt ra CEFR bằng `score_conversions`
  (dòng không gắn chứng chỉ, theo phần trăm của section) rồi ghép bằng **một bộ trọng số cố định trong code** (40/30/30;
  bỏ qua Speaking thì chia lại cho hai phần viết). Không còn trọng số theo mục đích học (`level_check_weights`, màn admin):
  khác biệt 5% gần như không đổi kết quả. Trình độ ghi vào hồ sơ (`PlacementRecorder`) và, khi giai đoạn hiện tại có mốc
  level check, vào mốc (kèm id lượt thi). Người học chọn làm hay không làm phần Nói trước khi bắt đầu, ở cả level check đầu
  vào và level check cuối giai đoạn (màn chọn làm ở bước 6; backend dùng luật bỏ qua section Speaking đã có).
  **Đã làm 2026-12-02 (bước 5a):** cột mốc IELTS của lộ trình trỏ tới đề `MOCK` IELTS đủ bốn section (`exam_id`), qua band tổng
  của lượt thi (`converted_score`) như mọi chứng chỉ khác; lộ trình không còn nghe `FullTestCompleted`, bỏ `fullTestId` khỏi
  response; cột `full_test_id`/`result_full_test_sitting_id` không còn ánh xạ (bước 7 đã xóa).
  **Đã làm 2026-12-02 (bước 5b):** level check là lượt thi đề `LEVEL_CHECK`: `roadmap` không còn `level_checks`, trọng số theo mục
  đích và màn admin trọng số; lượt thi được chấm thì ghi trình độ vào hồ sơ (khóa theo id lượt thi) và vào mốc level check của giai đoạn
  hiện tại nếu lượt thi bắt đầu sau khi giai đoạn mở; người học chứng chỉ vẫn bị từ chối bắt đầu (`LEVEL_CHECK_NOT_FOR_CERTIFICATE`); V115 cho `score_conversions` nhận dòng không có chứng chỉ (phần trăm section →
  CEFR) và chép `level_check_conversions`, `speaking_level_conversions` sang; `roadmap` bỏ `SpeakingLevelReader`; bảng cũ đã bỏ ở bước 7.
- **Luyện viết/nói được cộng XP và tính chuỗi ngày học** (chốt 2026-12-02): nộp một section Writing/Speaking trong lượt luyện
  part được tính như bài `assessment` trước đây; các lượt luyện khác giữ luật cũ.
  **Đã làm 2026-12-02:** mỗi section Writing/Speaking đã nộp (`SUBMITTED`) của lượt `PRACTICE` được 20 XP (bằng bài `assessment`) và tính ngày theo `submitted_at` vào chuỗi; section mới mở chưa nộp, luyện Listening/Reading và lượt FULL không đổi (`DailyPathQuery`).
- **Mục viết/nói của lộ trình** (chốt 2026-12-02, bước 5d): lấy từ các part Writing/Speaking của đề IELTS, chỉ cho người học
  IELTS; lộ trình của người học khác không có mục viết/nói.
  **Đã làm (bước 5d):** mục lộ trình loại `EXAM_PART` (`content_id` = id part, V116 cho phép loại này) lấy từ part Writing/Speaking của đề `MOCK` IELTS đã xuất bản, chỉ khi lộ trình có chứng chỉ IELTS; hoàn thành 100% khi có lượt `PRACTICE` phủ part và section đã nộp (`SUBMITTED`), hiện thành node WRITING/SPEAKING có `targetId` = id đề, `partId` = id part (trùng node gợi ý của bước 5c); lộ trình không còn đọc `assessment_tasks`, mục `ASSESSMENT_TASK` cũ được bỏ qua khi đọc.
- **Đề tiếng Anh chung** cũng là đề trong `exam`. Một đề không
  bắt buộc đủ bốn kỹ năng: một đề chỉ có section Writing là hợp lệ.
- **TOEIC chỉ có Listening & Reading** (chốt 2026-11-29): bỏ biến thể `SW`, đề TOEIC chỉ còn biến thể `LR`.
- **Nội dung bước 4** (chốt 2026-12-02): không giữ nội dung cũ trên DB (full test, bài viết/nói soạn tay trong
  `assessment_tasks`); đề mẫu được nạp lại bằng pipeline. Script nạp đề IELTS tạo một đề `MOCK` bốn section (Writing
  Task 1 + Task 2, Speaking Part 1-3), khung nộp bài 7 ngày, không còn tạo bài `assessment` hay full test.
  **Đã làm 2026-12-02 (bước 4a):** phần nạp đề IELTS (`scripts/load_ielts_trial.py`); đề level check sẽ soạn ở màn admin.
  **Đã làm 2026-12-02 (bước 4b):** cả pipeline offline và nút "tạo bằng AI" trên server đều ra một đề IELTS bốn section từ
  một chỗ dựng duy nhất, `ai_service/app/generation/ielts/build.py`; loader nạp nguyên file, generation không còn tạo bài `assessment` hay full test.
- **Luyện viết/nói chỉ có IELTS** (chốt 2026-12-02): luyện từng part Writing/Speaking của đề IELTS. Không làm đề luyện
  viết/nói tiếng Anh chung; lộ trình hằng ngày chỉ gợi ý bài viết/nói từ đề IELTS (chuyển ở bước 5-6).
  **Đã làm 2026-12-02 (bước 5c):** `DailyPathQuery.productiveTasks` gợi ý part Writing/Speaking của đề IELTS đã xuất bản, chỉ cho người học có mục tiêu IELTS; không còn đọc `assessment_tasks` (mỗi gợi ý mang id đề trong `targetId` và `partId`, số đếm trên màn admin tính theo câu hỏi viết/nói của đề).
- **Hàng chờ giáo viên** (chốt 2026-12-02): bài chưa giao cho ai chỉ người soạn đề và admin thấy và nhận chấm; giáo viên
  khác chấm khi admin giao.
- **Trang luyện Writing/Speaking chọn một part của đề**, giống luyện Listening/Reading
  hiện nay (lượt `PRACTICE`, không tính tiến độ).
- **Lượt thi làm nhiều buổi:**
  - Mỗi section có đồng hồ riêng. `attempt_section_results` thêm `status`
    (`NOT_STARTED`, `IN_PROGRESS`, `SUBMITTED`, `EXPIRED`, `SKIPPED`), `started_at`,
    `expires_at`, `submitted_at`.
  - Cả lượt có hạn nộp chung `exam_attempts.deadline_at`. Đề khai báo khung nộp bài trên
    `exams` (IELTS: 7 ngày); để trống là đề làm một buổi như hiện nay.
  - Các section mở **theo thứ tự tùy ý** trong khung nộp bài.
  - Mỗi section mở một lần; đã nộp thì khóa; hết giờ section thì tự nộp bản nháp cuối.
  - Đề không có khung nộp bài và không có câu viết/nói (TOEIC L&R) chạy như hiện nay:
    một buổi, nộp là có điểm.
- **Lượt thi chờ chấm:** trạng thái
  `IN_PROGRESS → AWAITING_GRADES → SCORED`, và `EXPIRED` khi quá hạn nộp còn thiếu section
  hoặc quá hạn chấm (7 ngày sau hạn nộp) còn câu chưa có điểm; hết hạn thì giữ band tạm.
  Section trắc nghiệm được chấm ngay khi nộp section đó. `exam_attempts` thêm `version`;
  mọi lần cập nhật kết quả khóa dòng lượt thi.
- **Module `grading` mới, nhỏ:** chạy chấm AI và hàng đợi giáo viên. Chỉ ghi
  `answer_gradings` (mỗi lần chấm, chấm lại, admin sửa là một dòng lịch sử) và
  `answer_review_assignments`. Không ghi bảng của `exam`.
- **Chiều phụ thuộc chỉ một chiều `exam → grading`:**
  - `exam` gọi `grading.api` để yêu cầu chấm, gửi kèm bản chụp đề (nội dung, ghi chú chấm,
    ảnh, bài mẫu), nên `grading` không đọc bảng của `exam`.
  - `grading` phát sự kiện "bài đã chấm"; `exam` nghe, ghi điểm tiêu chí, tính lại section
    và lượt.
  - Sự kiện không bền: job quét của `exam` hỏi lại `grading.api` để đồng bộ.
  - Admin sửa điểm sau khi có band: `grading` thêm một lần chấm, `exam` tính lại; lịch sử
    trước/sau nằm ở `answer_gradings`.
- **Nội dung đề giao trọn lúc bắt đầu lượt thi**, như mọi đề hiện nay; mở section chỉ đặt đồng
  hồ và khóa lượt, không giao thêm nội dung. Người học vì thế có thể xem trước đề Writing và
  Speaking trước khi mở section đó. Giao theo từng section làm sau nếu cần ẩn đề.
- **File ghi âm Speaking do `exam` cấp vé tải lên** (media riêng của lượt thi). `grading` chỉ
  đọc file bằng khóa gửi kèm yêu cầu chấm; khóa đó không có ý nghĩa gì với nó.
- **AI chấm bài là mặc định; giáo viên chỉ chấm khi cần** (chốt 2026-11-29, thay cho "hạn mức AI giữ
  nguyên"): bài viết/nói của một lượt thi luôn được AI chấm, **không bị giới hạn và không tính vào
  hạn mức AI hằng ngày** của người học (hạn mức vẫn áp dụng cho các tính năng khác như trước). Giáo
  viên chỉ chấm khi AI lỗi (bài tự chuyển sang hàng chờ giáo viên, không đứng ở trạng thái lỗi) hoặc
  khi người học báo kết quả chấm không hợp lý (tính năng sau, xem "Việc để sau").
  **Đổi 2026-12-02: AI chấm bài tính vào hạn mức AI hằng ngày** (dùng chung với các tính năng AI khác), mỗi bài viết/nói
  một lượt. Kiểm tra khi mở section Writing/Speaking (lượt thi và lượt luyện): còn ít lượt hơn số câu viết/nói của section
  thì không mở được, kèm mã lỗi rõ ràng để người học quay lại hôm sau (khung nộp bài đủ dài). Nộp bài (kể cả job quét nộp
  bản nháp) không bao giờ bị từ chối vì hạn mức: nếu lúc nộp đã hết lượt (dùng cho việc khác sau khi mở) thì bài sang hàng
  chờ giáo viên. Phần "không tính vào hạn mức" ở trên không còn hiệu lực.
  **Đã làm 2026-12-02:** job `ANSWER_GRADING` được `ai` đếm vào hạn mức chung (`remainingDailyAllowance`); `AnswerGrader.canAfford` cho `exam` đọc hạn mức còn lại; mở section Writing/Speaking (lượt thi và lượt luyện) trả 409 `GRADING_DAILY_LIMIT_REACHED` khi còn ít lượt hơn số câu viết/nói của section; `request` (nộp và job quét) hết lượt thì bài sang `NEEDS_REVIEW`, không xếp job AI.
  **Đổi 2026-12-16: hết lượt AI không chặn người học làm bài.** Mở section Writing/Speaking không còn kiểm tra hạn mức
  (bỏ `GRADING_DAILY_LIMIT_REACHED` và `AnswerGrader.canAfford`); bài nào lúc nộp không còn lượt AI thì sang hàng chờ
  giáo viên như nhánh dự phòng sẵn có. Lý do: người học không phải bỏ dở đề chỉ vì đã dùng hết lượt AI trong ngày, và
  hành vi khớp với mô tả trong đồ án ("không còn lượt AI thì chuyển cho giáo viên chấm").
  **Đổi 2026-12-18: AI chỉ chấm nháp, giáo viên chốt.** Khi `app.grading.ai-requires-review=true` (`GRADING_AI_REQUIRES_REVIEW`, mặc định
  bật), kết quả AI không còn hoàn tất lần chấm: `AnswerGrading.draftByAi` lưu báo cáo, điểm và bản chép lời vào các cột `ai_*` (V137),
  lần chấm sang `NEEDS_REVIEW`, không phát `AnswerGraded`. Người học không thấy điểm cho tới khi giáo viên chốt (`completeByReviewer`);
  trang chấm của giáo viên điền sẵn điểm và nhận xét từ bản nháp (trường `aiDraft` của `/api/admin/gradings`), lý do vẫn do giáo viên
  nhập. Bản nháp được giữ lại sau khi chốt để đo độ lệch giữa AI và giáo viên. Đặt `false` thì AI hoàn tất lần chấm như trước.
  Lý do: khớp use case "Chấm bài Writing/Speaking thủ công" của đồ án và điểm AI chưa được hiệu chỉnh với giám khảo.
  **Đổi 2026-12-23: bài luyện tập trả điểm AI ngay.** Lượt `PRACTICE` gửi bài với `AnswerGrader.Request.aiFinal`, lưu ở
  `answer_gradings.ai_final` (V139): AI chấm xong là `COMPLETED` và người học thấy kết quả, kể cả khi
  `GRADING_AI_REQUIRES_REVIEW=true`. Lượt thi đầy đủ (`FULL`) vẫn chờ giáo viên chốt. AI lỗi, tắt hoặc hết lượt thì bài luyện
  tập cũng sang giáo viên. Bài luyện tập được xếp cho AI ngay cả khi `GRADING_AUTOMATIC_*` tắt: hai cờ đó chỉ quyết định cho
  lượt thi đầy đủ; muốn tắt AI hoàn toàn thì `AI_ENABLED=false`. Bài đã nộp trước thay đổi này giữ nguyên. Lý do: luyện tập cần phản hồi ngay, điểm của nó không tính
  vào band hay tiến độ thi.
  **Nút "Nhờ AI chấm nháp" (2026-12-18):** `POST /api/admin/gradings/{id}/ai-draft` cho giáo viên chịu trách nhiệm (hoặc quản trị) xếp
  một việc `ANSWER_GRADING` cho bài đang `NEEDS_REVIEW` chưa có bản nháp, kể cả bài nộp trước khi bật chấm tự động. Lượt AI trừ vào
  hạn mức của người bấm; không xếp trùng khi đang có việc mở. Kết quả về thành `aiDraft`, lần chấm vẫn `NEEDS_REVIEW`.
  **Tự chấm nháp bù (2026-12-22):** bài nộp lúc AI hoặc chấm tự động đang tắt (hoặc hết lượt) sang `NEEDS_REVIEW` mà chưa có việc
  nào, nên giáo viên phải bấm nút mới có bản nháp. `grading.worker.GradingDraftBackfillWorker` (5 phút một lần, 10 bài một lượt, chỉ
  chạy ở tiến trình có `AI_WORKER_ENABLED=true`) xếp việc `ANSWER_GRADING` cho bài `NEEDS_REVIEW` chưa có bản nháp, chưa ai nhận,
  nộp trước đó hơn 2 phút và chưa từng có việc nào trong hàng này (`GradingReviewQuery.awaitingFirstDraft`, đọc `ai_jobs` chỉ để
  loại bài đã thử). Tôn trọng cờ `GRADING_AUTOMATIC_*` của kỹ năng và hạn mức của người nộp; khóa idempotency kèm hàng nên mỗi bài
  chỉ được xếp một lần bù, bài có việc lỗi vẫn để giáo viên bấm nút. Tắt bằng `GRADING_AI_BACKFILL_ENABLED=false`.
  **Hàng chờ giáo viên sắp xếp mới nhất lên đầu (2026-12-18)**, thay cho cũ nhất lên đầu: bài vừa nộp phải thấy ngay ở trang đầu.
- **Loại task của câu viết/nói** (chốt 2026-11-29): câu `WRITTEN_RESPONSE` có loại `TASK_1` hoặc
  `TASK_2`, câu `SPOKEN_RESPONSE` có `PART_1`, `PART_2` hoặc `PART_3` - cùng bộ giá trị `assessment`
  dùng. Admin chọn khi soạn đề; loại task đi kèm bản chụp đề để AI chấm đúng tiêu chí (Task 1 mô tả
  biểu đồ khác Task 2 nghị luận).
- **Luyện tập Writing/Speaking (đã làm, khép khoảng trống đã biết):** lượt luyện tập có part Writing hoặc Speaking
  dùng lại bộ máy section của lượt có khung nộp bài, không dựng bộ máy thứ hai. `ExamAttempt.startSectionedPractice` tạo
  bản ghi section chỉ cho kỹ năng của các part đã chọn, mỗi section tính điểm tối đa trên câu hỏi của các part đã chọn;
  `deadline_at` bằng hạn của chính lượt luyện (giới hạn người học đặt, hoặc 24 giờ nếu không đặt), nên đồng hồ mỗi section
  bị chặn bởi hạn đó, còn `settle`, job quét, nhận điểm và khung chấm 7 ngày chạy y như cũ. Lượt luyện chỉ có Listening/
  Reading vẫn nộp cả lượt và chấm ngay như trước. Bộ lọc theo part nằm ở một chỗ, `ExamGradingQuery.load(ExamAttempt)`;
  nộp section, vé ghi âm, job quét, nhận điểm, lưu nháp và chấm đều lấy câu hỏi của lượt từ đó. Kết quả: mỗi bài vẫn có
  điểm từ `grading` (lưu trên bài làm), lượt luyện **không có band section lẫn band tổng** (band và báo cáo tiêu chí ở lại
  `grading`), báo `ExamSittingScored(..., full=false)` và không bao giờ ghi placement. Mã
  `PRACTICE_PRODUCTIVE_NOT_AVAILABLE` đã bỏ. Còn lại: web/BFF (màn luyện).
- **Gộp bản cài song song trên `testing` (2026-12-02):** commit `0b534a5` của nhánh `testing` (một bản cài khác của cùng
  lát cắt: section, ghi âm, chấm AI, hàng đợi giáo viên) đã được merge vào, **lõi của ta thắng**. Hành vi của bản đó bị
  thay bằng các điều đã chốt ở trên: chặn hạn mức AI khi chấm bài (và chuyển sang giáo viên khi hết hạn mức); cờ
  `app.grading.automatic-enabled` (chấm tay mặc định); lưu báo cáo và bản chụp đề trong `attempt_answers`; ghi
  `attempt_answer_criterion_scores`/`grading_criteria`; đoán loại task từ `question_category` hay tên part; band IELTS
  cho section không phải IELTS; job quét cả lượt đã `SCORED`; tự đặt khung nộp 7 ngày khi gửi duyệt/duyệt/xuất bản; SQL
  thô `JdbcClient` trong service. Giữ nguyên phần độc lập của `testing` (nhập đề có kiểm tra, tải media trực tiếp, thanh
  toán, flashcard, dictation, danh mục, `ai_service`, bỏ endpoint cũ). Migration: `V108`-`V110` của `testing` giữ nguyên
  từng byte vì có thể đã chạy trên DB dùng chung; migration của ta đổi số thành `V112` (`grading_review_assignments`,
  đồng thời biến bảng `answer_review_assignments` do V108 tạo thành dạng của ta) và `V113` (`question_task_type`); `V114`
  gỡ khỏi V108 những gì thiết kế này không dùng (`attempt_answers.grading_report`, `prompt_snapshot`,
  `audio_content_type`, `audio_content_length`, `exam_attempts.last_reconciled_at`, bảng `exam_answer_uploads`), đổi
  `PENDING` thành `AWAITING_MARKS` và thêm CHECK cho `grading_status`. `attempt_answers.grading_revision` được giữ (từ 2026-12-02
  dùng cho chống chấm trùng, xem dưới); `grading_criteria` (24 dòng seed của V108) và `attempt_answer_criterion_scores` đã bỏ ở bước 7. **Đã chuyển lên lõi
  của ta:** route người học và kiểm tra file ghi âm (xem "Route người học" dưới đây). **Đã chuyển lên lõi của ta (2026-12-02):** hàng đợi giáo viên
  (`/api/admin/gradings`: danh sách, chi tiết, giao, chấm, sửa; xem module-map `grading`). **Đã chuyển lên lõi của ta (2026-12-02):** luật
  IELTS Writing/Speaking trong `ExamBlueprint` và chống chấm trùng theo `grading_revision` (xem hai mục ngay dưới).
  Đổi số lần hai (2026-12-02): `testing` thêm `V111__support_tickets` (đã chạy trên DB testing) nên migration của ta là
  `V112`-`V116`. Trước mỗi lần push, gộp `origin/testing` và kiểm tra số migration không trùng.
- **Thời gian section Writing/Speaking (chốt 2026-11-29, đã làm 2026-12-02):** người soạn đề đặt `exam_sections.time_limit_seconds`,
  hệ thống không tự đặt. Khi gửi duyệt, duyệt và xuất bản, đề (mọi loại, có hay không có chứng chỉ) có section Writing/Speaking
  chưa có thời gian bị từ chối (`EXAM_SECTION_TIME_REQUIRED`, nêu loại section). Đề `MOCK` IELTS còn phải đúng chuẩn trong
  `ExamBlueprint` (`EXAM_BLUEPRINT_INVALID`): Writing đúng 3600 giây với đúng một câu `TASK_1` và một câu `TASK_2`; Speaking 660-840
  giây (11-14 phút, thay cho 11-20 phút trong bản của `testing`) với ít nhất một câu mỗi loại `PART_1`, `PART_2`, `PART_3`; nhận
  diện theo `questions.task_type`. Đề TOEIC có section Writing/Speaking bị từ chối (`EXAM_TOEIC_LISTENING_READING_ONLY`). Section
  Listening/Reading không đặt thời gian vẫn chạy theo thời lượng cả đề.
- **Chống chấm trùng theo revision (đã làm 2026-12-02):** `AttemptAnswer.mark` nhận điểm khi câu đang chờ chấm hoặc khi `revision` của
  lần chấm lớn hơn `attempt_answers.grading_revision` đang giữ (kể cả sau SCORED); cùng revision hoặc thấp hơn thì không đổi gì.
  `graded_at` chỉ còn là dữ liệu, không so sánh. Câu đã chấm trước thay đổi này có revision 0 nên lần chấm đầu (revision 1) được nhận lại
  một lần với cùng điểm.
- **Route người học (2026-12-02, thay phần "căn lại route người học" ở trên):** `GET /api/exam-attempts/{id}/sections` (chỉ đọc:
  không khóa dòng, không nộp section hết giờ, không `settle`, không gửi chấm), `PUT .../sections/{type}/draft`,
  `POST .../sections/{type}/open|submit|skip` (đều trả "sitting"), `POST .../recordings` và
  `POST .../recordings/{uploadId}/seal`, đúng hợp đồng `packages/contracts` của web/mobile; chi tiết ở module-map. Chốt:
  - **Một bộ máy:** các route đi qua `ExamAttemptSectionService`, `ExamRecordingService` và `exam_attempt_drafts`; bỏ
    `POST .../questions/{questionId}/recording` (không ai gọi).
  - **Nháp theo từng section:** chỉ nhận khi section đang mở và còn giờ (`SECTION_NOT_OPEN`, `SECTION_EXPIRED`), kiểm tra
    câu hỏi của đúng section (lượt luyện: chỉ part đã chọn), thay đáp án của section đó trong một dòng nháp duy nhất và giữ
    đáp án các section khác; `version` vẫn là revision của dòng đó. `saveDraft` cả lượt từ chối lượt có `deadline_at`
    (`DRAFT_SAVED_PER_SECTION`); web và mobile chỉ dùng nó cho lượt một buổi (đã kiểm tra: `useExamAutosave` chỉ chạy sau
    khi `deadlineAt` rỗng, lượt có hạn được chuyển sang màn section).
  - **Ghi âm không có bảng:** id tải lên là id câu hỏi; `maximumSeconds` theo loại task (Part 2: 120 giây, còn lại 180);
    vé sống tối đa `speaking-upload-url-ttl` và không quá thời gian còn lại của section. **Không giới hạn số vé:** mỗi câu chỉ
    có một khóa tải lên cố định nên tải lại là ghi đè, kho không thể phình ra. Niêm phong kiểm tra bản sao ở khóa đã niêm
    phong bằng `shared.storage.PcmWav` (PCM WAV 16 kHz mono 16-bit, 1 giây đến `maximumSeconds` + 1 giây), lỗi là
    `RECORDING_INVALID`; nộp section và job quét dùng chính hàm niêm phong đó nên lặp lại sau `/seal` là vô hại.
  - **Báo cáo chấm** của từng bài lấy từ `grading` (`AnswerGrader.current`) khi đọc, không lưu ở `exam`. `band` của section là
    `converted_score`; `overallBand` là `converted_score` của lượt, rỗng cho tới khi có (`estimated` true trong lúc lượt còn
    `IN_PROGRESS`/`AWAITING_GRADES`): không tính band tạm.
- **Quy đổi điểm chỉ còn `score_conversions`**, gộp `speaking_level_conversions` và
  `level_check_conversions` (cần cho phép không có chứng chỉ và quy đổi theo phần trăm).

**Bảng bỏ — đã bỏ hết ở migration `V117__drop_assessment_and_full_tests.sql` (bước 7, đã chạy trên testing):**
`full_tests`, `full_test_sittings`, `full_test_component_attempts`,
`full_test_band_revisions`, `assessment_tasks`, `assessment_attempts`,
`speaking_level_conversions`, `level_check_conversions`, `level_checks`, `level_check_weights`, `grading_criteria`,
`attempt_answer_criterion_scores` (tạo từ V016/V022 nhưng chưa từng có dữ liệu), cộng bảng con `assessment_result_reads`
(không có trong danh sách ban đầu, chỉ `assessment_attempts` dùng). `assessment_reviews` và `assessment_assignments` đã
chuyển sang `grading` thành `answer_gradings` và `answer_review_assignments`. `level_check_weights` bỏ theo quyết định
2026-12-02 (trọng số cố định). Các tên bảng này còn xuất hiện trong tài liệu chỉ để ghi lại lịch sử quyết định; schema
hiện tại không còn bảng nào trong số đó. Các cột đi kèm cũng đã bỏ: xem "Bước 7" bên dưới.

**Lý do:**
- Schema ban đầu của `exam` đã được thiết kế cho bài viết/nói (V016, V020, V022). Module
  `assessment` dựng sau đã làm lặp lại đề, bài làm và quy đổi điểm.
- Ba nơi đang làm cùng một việc "quy đổi điểm ra band/CEFR", hai nơi giữ đề viết/nói, và
  full test phải bọc một đề với năm task để ra một bài thi.
- "Chấm" ở `exam` (so đáp án, tức thì) khác "chấm" ở bài viết/nói (theo tiêu chí, AI hoặc
  giáo viên, sửa được). Phần khác nhau đó là bộ máy chấm, nên chỉ nó tách thành `grading`;
  đề và bài làm vẫn là của bài thi.
- Môi trường thật chưa có dữ liệu người học cần giữ, nên migration được viết lại gọn và nạp
  lại dữ liệu mẫu, không phải chuyển dữ liệu.

**Các bước (mỗi bước một PR, giữ build xanh):**
1. `exam`: loại câu viết/nói, các cột của câu hỏi, bỏ lệnh chặn; trình soạn đề nhận section
   Writing/Speaking.
2. `grading`: chuyển bộ máy chấm AI, hàng đợi giáo viên, phân công từ `assessment`;
   `grading.api` nhận yêu cầu chấm và trả kết quả; sự kiện "bài đã chấm".
3. `exam`: section có đồng hồ riêng, hạn nộp chung, `AWAITING_GRADES`, `version`, job quét;
   nghe sự kiện chấm; tính band IELTS theo section.
4. Nội dung: đề IELTS bốn section và đề level check có Speaking thành đề trong `exam`; nạp lại dữ liệu mẫu.
5. `roadmap`: level check và milestone trỏ tới lượt thi; quy đổi điểm dùng
   `score_conversions`.
6. BFF, web, mobile: thư viện một nguồn, trang luyện Writing/Speaking theo part, màn lượt thi
   nhiều buổi chung cho mọi đề; bỏ phần full test riêng.
7. Bỏ các bảng ở mục "Bảng bỏ" và code cũ của `assessment` và full test.
   **Đã làm 2026-12-03 (backend):** xem "Bước 7" ngay dưới danh sách này.

**Bước 7 - đã làm 2026-12-03 (backend, migration V117):** đã bỏ module `assessment` (controller, service, entity, `api`, worker
`ProductiveAssessmentHandler`, job `PRODUCTIVE_ASSESSMENT`) và toàn bộ `FullTest*` trong `exam` (entity, service, listener, sweeper,
`/api/full-tests`, `/api/admin/full-tests`, `FullTestCompleted`, `CompletedFullTestReader`); V117 bỏ mọi bảng ở mục "Bảng bỏ" cùng
`assessment_result_reads`, các cột không còn ánh xạ (`roadmap_milestones.full_test_id`, `result_full_test_sitting_id`,
`result_level_check_id`; `generation_requests.task_ids`, `full_test_id`; `tutor_conversations.assessment_attempt_id`), xóa dòng cũ
(`roadmap_items` loại `ASSESSMENT_TASK`, job `PRODUCTIVE_ASSESSMENT`) và đổi `learner_profiles.level_check_id` thành
`level_check_attempt_id`. Cột `roadmap_milestones.exam_id` vẫn cho null để đọc được dòng cũ chỉ có `full_test_id`. Cờ chấm tự
động chuyển sang `app.grading.automatic-writing|speaking`, **mặc định bật** (đọc thêm biến cũ `ASSESSMENT_AUTOMATIC_*` nếu chưa đặt
`GRADING_AUTOMATIC_*`). Tutor bỏ liên kết `assessmentAttemptId`; ngữ cảnh exam của một câu Writing/Speaking có bài viết (hoặc
bản ghi lời nói) và báo cáo chấm. Xuất dữ liệu tài khoản có `answerGradings` và `answerReviewAssignments`. `data_pipeline` bỏ
công cụ TOEIC Speaking/Writing và prompt chấm bài. Giữ nguyên `GenerationKind.IELTS_FULL_TEST` (tên cũ, kết quả là một đề bốn
section) và các khóa `WRITING_ASSESSMENT`/`SPEAKING_ASSESSMENT` của màn tổng quan admin cho client.

**Phân loại:** `exam` và `grading` đều là **lõi** (core), phần làm Englow3 tốt hơn lựa
chọn khác: đề thi sát thật và chấm Writing/Speaking đáng tin. Hệ quả cho các bước:
- Luật của lượt thi nằm trong entity `ExamAttempt` và có test cho từng trường hợp biên: hết
  giờ section giữa chừng, quá hạn nộp còn thiếu section, quá hạn chấm, bỏ qua Speaking của
  level check, chấm lại sau khi đã có band, hai yêu cầu đến cùng lúc trên một lượt.
- Đồng thời: khóa dòng lượt thi và `version` ở mọi lần cập nhật kết quả; ràng buộc trong DB
  cho "mỗi section mở một lần" và "một lượt đang mở cho mỗi người học, đề và chế độ".
- `grading`: đo chất lượng chấm AI theo [AI_EVALUATION_PROTOCOL.md](AI_EVALUATION_PROTOCOL.md)
  (độ lệch so với giáo viên) trước khi bật chấm tự động trên môi trường thật; giữ đủ lịch sử
  chấm để giải thích được mọi thay đổi điểm.
- Mỗi bước được review kỹ; không gộp nhiều bước vào một PR.

**Việc để sau (đã ghi nhận 2026-11-29, chưa làm):**
- Người học báo kết quả AI chấm không hợp lý → bài sang giáo viên chấm lại (kết quả mới là một
  revision mới). Cần thiết kế: ai được báo, bao nhiêu lần, hiển thị gì trong lúc chờ.
- Tìm kiếm và khối lượng việc của hàng chờ giáo viên. Danh sách, chi tiết, giao bài, chấm và sửa điểm đã có (2026-12-02).
- Lượt có khung nộp bài của đề không phải IELTS không có `exam_attempts.converted_score` (`ExamAttempt.settle` chỉ tính band
  tổng IELTS; điểm TOEIC chỉ được tính ở đường một buổi), nên cột mốc lộ trình của đề đó (cần `converted_score`) bỏ qua lượt này.
- Section bị bỏ qua vẫn tính vào điểm tối đa của lượt (phần trăm cả lượt đọc thấp hơn thực tế).
- Đề xuất luật xuất bản cho đề `LEVEL_CHECK` (bước 5b): bắt buộc có section READING và LISTENING. Hiện thiếu một section thì lượt thi
  được chấm nhưng không ra trình độ (không dùng phần trăm cả lượt làm dự phòng).
- Job quét chỉ niêm phong bản ghi của câu Speaking có trong bản nháp (hoặc trong lần nộp), nên client phải đưa câu đó vào bản
  nháp (`audioUploadId` = id câu hỏi) sau khi tải và niêm phong bản ghi; màn hiện tại đã làm vậy.
- Các đường khác gọi `ExamAttempt.settle` sau hạn nộp trước khi job quét tới (bắt đầu lượt mới, bỏ qua section, nhận điểm
  chấm) vẫn đóng section còn mở mà không nộp bản nháp; cửa sổ bằng chu kỳ của job quét. Muốn khép hẳn thì các đường đó
  để section quá giờ lại cho job quét.
- Job quét lấy 50 lượt mỗi loại theo hạn nộp cũ nhất và thử lại lượt lỗi ở mỗi chu kỳ: một lượt lỗi vĩnh viễn (ví dụ câu
  viết thiếu loại task) chiếm một chỗ trong 50, và từ 50 lượt chờ chấm trở lên thì lượt mới hơn chỉ được đối chiếu điểm lỡ
  khi lượt cũ xong hoặc hết hạn chấm (đường chính vẫn là sự kiện). Cần cột "lần quét gần nhất" (migration) nếu thành vấn đề.
- Thiếu hoặc hỏng file ghi âm làm từ chối cả lần nộp section (section vẫn mở).
- Hai lần nộp đồng thời cùng một section Speaking có thể ra lỗi 500 (S3 404) thay vì từ chối rõ ràng.
- Màn section (web/mobile) vẫn gọi `submit` khi hết giờ; bản `testing` im lặng nộp bản
  nháp khi hết giờ, còn ta trả `SECTION_TIME_UP` (409) và để job quét (30 giây) nộp. Màn hiện lỗi lưu chung rồi tự thấy trạng
  thái mới ở lần thăm dò kế (10 giây). Gọi lại `submit` cho section đã nộp hoặc đã bỏ qua trả sitting hiện tại (200), không chấm
  lại, không niêm phong lại.
- `GET .../sections` không nộp section hết giờ, nên section vẫn `IN_PROGRESS` tối đa cỡ một chu kỳ quét sau khi hết giờ. Link
  `audioUrl` được ký lại mỗi lần đọc nên đổi theo từng lần thăm dò; trình phát đang chạy có thể bị nạp lại (màn nên giữ `src`
  đang phát).
- ~~Bài viết dài hơn khoảng 20000 ký tự làm AI chấm lỗi~~ **Kiểm lại 2026-12-05: không đúng.** Giới hạn 20000 ở
  `ai_service/app/schemas.py` là của `ChatTurn.content` (tin nhắn tutor). Chấm bài gửi bài viết trong `user_prompt`
  (`AnswerGradingHandler` → `LlmClient.generateStructured`), giới hạn 200000, nên bài 30000 ký tự - mức chung của web, mobile,
  `SubmitExamAttemptRequest` và cột `text` - được chấm bình thường. `test_a_full_length_essay_fits_the_grading_request` giữ
  điều này; đừng chuyển bài viết sang `messages`. Ở bước 6 màn hình cũng nên giữ `src` của bản ghi đang phát qua lần thăm dò
  10 giây, vì `audioUrl` được ký lại ở mỗi lần đọc.
- Niêm phong một bản ghi mới không hợp lệ làm mất bản ghi hợp lệ đã niêm phong trước đó của câu đó (cùng khóa); người học ghi lại.
- Hai section cùng loại trong một đề dùng chung một bản ghi section (ràng buộc duy nhất của bảng).
- Lỗi nhập chữ quá dài trên luồng nộp cả lượt (TOEIC) đổi từ lỗi validation sang `TEXT_ANSWER_TOO_LONG`.
- ~~Lượt luyện Writing/Speaking đang mở (có section) không thay thế được~~ **Đã đổi 2026-12-05:** `REPLACE` gác lượt luyện
  có section lại (`ExamAttempt.setAside`): section chưa nộp đóng `EXPIRED`, không gửi nháp đi chấm; section đã nộp giữ điểm;
  lượt thành `EXPIRED`. Lượt FULL có khung nộp bài vẫn `ATTEMPT_NOT_REPLACEABLE`. Ghi chú cũ: lượt luyện Writing/Speaking
  đang mở (có section) không thay thế được (`ATTEMPT_NOT_REPLACEABLE`, như lượt có khung nộp
  bài): người học muốn đổi sang part khác phải nộp tiếp (nộp trống thì section được 0 điểm và lượt kết thúc) hoặc chờ hết
  hạn của lượt (tối đa 24 giờ nếu không đặt giờ). Cho `REPLACE` đóng lượt luyện chưa có bài nào được nộp là việc nhỏ khi
  làm màn luyện (web).
- Kết quả của lượt có section (cả lượt luyện lẫn lượt có khung nộp bài) chỉ đọc được qua `result` khi đã `SCORED`; lúc
  `AWAITING_GRADES` người học chỉ thấy các section từ phản hồi của lần nộp section cuối. Màn kết quả (web) cần quyết có
  trả `sections` từ `result` cho lượt chưa chấm xong hay không.
- Kết quả của `open`/`submit`/`skip` section trả `parts` của lượt luyện chỉ có id (không có tên part); tên part chỉ có ở
  phản hồi bắt đầu/tiếp tục lượt luyện.

- Trạng thái `FAILED` của `answer_gradings` không còn đường nào đi vào (AI bỏ cuộc thì sang giáo viên
  ngay); enum, cột `error_code` và CHECK còn giữ để khôi phục được dòng cũ. Gỡ hẳn cần một migration.
- Hàng đợi AI đầy (`AI_QUEUE_BUSY`, 200 việc đang chờ) vẫn làm `grading.request` báo lỗi, tức nộp
  section có thể lỗi; chưa có đường chuyển sang giáo viên khi hàng đợi đầy. Việc chấm bài không bị chặn
  bởi trần toàn hệ thống (`platformCeilingReached`) nhưng vẫn được tính vào trần đó, như việc sinh lộ
  trình và sinh nội dung.

- Khóa tiêu chí đầu của Writing là `TASK_RESPONSE` cho cả Task 1, trong khi IELTS gọi tiêu chí đó ở Task
  1 là Task Achievement. Điểm không sai (prompt xét theo loại task); sửa tên hiển thị khi làm màn kết quả.

**Còn để ngỏ:**
- Màn tạo và duyệt đề bốn section thay cho màn ghép full test: làm ở bước 1 và 6.

**Đổi ý thì:**
- Thêm cờ section tùy chọn trên `exam_sections` khi có đề thứ hai cần section bỏ qua được,
  hoặc admin cần tự cấu hình việc này.
- Giao nội dung đề theo section nếu cần ẩn đề Writing/Speaking trước khi tới lượt.
- Xem lại ranh giới `exam`/`grading` nếu `grading` cần đọc dữ liệu của `exam` ngoài bản
  chụp đề - đó là dấu hiệu hai module đang là một.

## Còn treo — chưa quyết được vì phụ thuộc môi trường

| # | Việc | Chặn |
|---|---|---|
| B1 | Không dựng Postgres — Owner chốt **để local trên máy thôi**. DDL đã sinh nhưng **chưa Postgres nào xác nhận cú pháp** | Phase 11 |
| B2 | Java 21 + Maven chưa cài (quyền Homebrew) | Phase 11 |
| B5 | TTS engine (chi phí + license khác nhau nhiều) | Phase 8 |
| B6 | Nguồn ảnh Part 1 | Phase 8 |

B1 và B2 là vấn đề môi trường máy, không phải quyết định thiết kế — cần thao tác của
Owner (khởi động Docker dưới account của bạn, hoặc cho phép `sudo chown` Homebrew,
hoặc cấp connection string remote).
