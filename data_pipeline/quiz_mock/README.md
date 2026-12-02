# Fixture “Kiểm tra kiến thức” — 100 câu

Bộ fixture gốc phiên bản 1 nằm ở `quiz-100-v1.json`. Nội dung được tự biên soạn để luyện tiếng Anh tổng hợp; đây không phải đề thi TOEIC chính thức, không mô phỏng cấu trúc đề chính thức và không quy đổi thành điểm chứng chỉ.

## Nội dung

- 100 câu trắc nghiệm một đáp án: 40 từ vựng, 40 ngữ pháp, 20 đọc hiểu ngắn.
- 40 câu từ vựng chia theo bối cảnh: công việc 14, du lịch 13, đời sống hằng ngày 13.
- Mỗi câu có bốn lựa chọn A–D, một answer key, một điểm và một lời giải tiếng Việt.
- Metadata quiz: slug ổn định `englow-knowledge-check-b1-100-v1`, B1, 60 phút, ngưỡng đạt 70%, không gắn chứng chỉ.

Fixture giữ `choices` dạng map A–D và một trường `answer`. Importer chuyển chúng thành payload MCQ của backend: `questionType: MULTIPLE_CHOICE`, `points: 1`, `options: [{label, content, correct}]`. Trước khi gửi API, importer chạy validator trên toàn bộ fixture.

## Kiểm tra cục bộ

Cần Node.js 20.12 trở lên (hoặc 22 trở lên), do importer đọc `.env.local` bằng `node:util.parseEnv`. Từ thư mục gốc backend:

```powershell
node data_pipeline/quiz_mock/validate_quiz_fixture.mjs
node --test data_pipeline/quiz_mock/tests/quiz_fixture.test.mjs data_pipeline/quiz_mock/tests/quiz_import.test.mjs data_pipeline/quiz_mock/tests/quiz_import_api.test.mjs data_pipeline/quiz_mock/tests/quiz_import_login.test.mjs
node data_pipeline/quiz_mock/import_quiz_fixture.mjs --dry-run
```

Validator kiểm tra version/metadata, đúng tổng và phân bổ câu, bốn lựa chọn A–D, answer key hợp lệ duy nhất/câu, lựa chọn không trùng, title/stem không trùng, lời giải có dấu tiếng Việt, và câu đọc có nguồn dạng email/thông báo/tin nhắn. Các kiểm tra này xác nhận cấu trúc và tính nhất quán; người duyệt vẫn cần đọc nội dung để xác nhận đáp án đúng theo ngữ cảnh trước khi duyệt quiz.

## Đăng nhập bằng email/password (không cần tự lấy Bearer token)

Từ thư mục gốc backend, chạy importer với `.env.local` của frontend. File cần có `NEXT_PUBLIC_SUPABASE_URL` và `NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY`; key legacy `NEXT_PUBLIC_SUPABASE_ANON_KEY` cũng được chấp nhận. Không dùng hoặc đặt service-role/secret key trong các biến này.

```powershell
$authEnv = "C:/path/to/Englow3_FE/apps/web/.env.local"
node data_pipeline/quiz_mock/import_quiz_fixture.mjs --login --auth-env $authEnv --apply --submit-for-review
```

Importer hỏi email, sau đó hỏi password mà không echo ký tự đã nhập. Supabase cấp access token trong bộ nhớ của tiến trình; công cụ không in hoặc lưu token, refresh token, hay password. Tài khoản phải bật email/password sign-in và có role Staff hoặc Admin ở backend. `--submit-for-review` chỉ đưa draft mới vào hàng chờ review; Admin vẫn phải kiểm tra rồi duyệt/publish.

Muốn xác nhận đăng nhập và kiểm tra slug mà chưa tạo nội dung, dùng `--api-dry-run`. Lệnh này gửi một POST đăng nhập đến Supabase Auth, sau đó chỉ gọi GET đến backend authoring API; nó không gửi request tạo hoặc sửa quiz:

```powershell
node data_pipeline/quiz_mock/import_quiz_fixture.mjs --login --auth-env $authEnv --api-dry-run
```

## Kiểm tra API không ghi dữ liệu

Mặc định importer chạy dry-run offline: không cần token và không gọi API. Để kiểm tra slug trên backend, dùng chế độ chỉ đọc:

```powershell
$env:ENGLOW3_API_BASE_URL = "http://localhost:8080"
$env:ENGLOW3_ADMIN_API_TOKEN = "<Supabase access token của tài khoản Staff hoặc Admin>"
node data_pipeline/quiz_mock/import_quiz_fixture.mjs --api-dry-run
```

Token phải là JWT trần, không thêm tiền tố `Bearer `. Lệnh chỉ gọi `GET /api/admin/quizzes?title=...&page=...&size=100`. Xóa token khỏi môi trường sau khi dùng:

```powershell
Remove-Item Env:ENGLOW3_ADMIN_API_TOKEN
```

Admin nhìn thấy mọi trạng thái trong danh sách authoring. Staff nhìn thấy nội dung mình tạo và nội dung đã publish; nên dùng cùng tài khoản author khi chạy lại một import draft của Staff khác. Nếu API không trả item do phạm vi author, unique slug ở backend vẫn chặn tạo trùng và importer sẽ báo conflict, không ghi đè nội dung.

## Tạo draft qua authoring API

Chỉ dùng `--apply` khi muốn ghi một draft vào backend đã cấu hình:

```powershell
node data_pipeline/quiz_mock/import_quiz_fixture.mjs --apply
```

Importer gọi `GET /api/admin/quizzes` để dò slug chính xác trước. Nếu slug đã tồn tại ở bất kỳ trạng thái nào, nó in ID/trạng thái rồi bỏ qua; không gọi endpoint cập nhật. Nếu chưa có, nó gửi toàn bộ 100 câu trong một request đến `POST /api/admin/quizzes/authoring`, đúng DTO `SaveAuthoringRequest`. Bài được tạo ở trạng thái `DRAFT`. Chạy lại sau khi đã tạo sẽ bỏ qua slug; vì vậy phản hồi POST bị mất cũng không làm importer tự thay nội dung hay tạo bản sao.

Nếu muốn tạo draft rồi chuyển thẳng vào hàng chờ review trong cùng lần chạy:

```powershell
node data_pipeline/quiz_mock/import_quiz_fixture.mjs --apply --submit-for-review
```

Cờ này chỉ chạy `POST /api/admin/quizzes/{id}/submit-for-review` sau khi tạo mới thành công. Nó không tự submit một slug đã tồn tại và không tự duyệt hoặc publish quiz. Nếu bước submit bị gián đoạn sau khi draft đã tạo, dùng ID mà lệnh in ra để kiểm tra authoring detail và gửi lại theo workflow review.

## Review và publish

1. Staff hoặc Admin kiểm tra draft tại `GET /api/admin/quizzes/{id}/authoring`.
2. Gửi draft vào hàng review bằng `POST /api/admin/quizzes/{id}/submit-for-review` nếu chưa dùng cờ `--submit-for-review`.
3. Admin kiểm tra nội dung rồi gọi `POST /api/admin/quizzes/{id}/approve`. Trong service hiện tại, approve chuyển nội dung sang `PUBLISHED`; công cụ import không tự gọi bước này.
4. Chỉ sau khi publish, quiz mới xuất hiện cho learner theo catalogue hiện hành.

Không ghi trực tiếp vào database và không thêm fixture vào Flyway migration. File này chỉ sử dụng authoring API, nên draft và nội dung vẫn đi qua quy trình review của module quiz.
