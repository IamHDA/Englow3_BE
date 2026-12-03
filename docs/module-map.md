# Module Map

This file records current ownership boundaries in the backend. Coding conventions
and package structure live in [`CONTRIBUTING.md`](../CONTRIBUTING.md).

## `user`

Owns authentication-linked identity, learner profile, learning purposes, target
skills, and onboarding.

- **Tables:** `users`, `learner_profiles`, `learning_purposes`,
  `user_learning_purposes`, `user_target_skills`, `user_tour_completions`, `user_role_changes`.
- **Entry points:** profile, onboarding, and role-specific website tour APIs, and
  `GET /api/user/{userId}/public-profile` - display name, avatar, banner, whether the
  account is staff, and join date for the wall; never email, goals or scores. It knows
  nothing about blocks: `user` does not depend on `friendship`, so the page that shows the
  wall applies that rule.
- **Bootstrap read:** `/api/user/me/bootstrap` returns the caller's account and
  learner onboarding snapshot in one transaction. It does not create missing
  profiles, cache another account's data, or load learner state for Staff/Admin.
- **Authentication:** Supabase issues JWTs. The backend maps the token subject to
  `users.auth_provider_id`; application code does not manage passwords or sessions.
- **Role administration:** `/api/admin/users` is Admin-only. Role changes require the
  expected previous role and an audit reason; changing one's own role is refused.
  Privileged HTTP requests compare JWT authorities with the current database role;
  changed privileges are rejected with `ROLE_CHANGED` until sign-in refreshes the claim.
  Learner requests make no additional role lookup. `users.version` and dynamic updates
  prevent profile/onboarding writes from overwriting a concurrent role change.
- **Author scopes:** Staff see their private authored content and published shared
  material; only their own editable content can be changed. Admin sees all authors.
  The rule covers exams, quizzes, flashcards, dictation, pronunciation, translation,
  full tests and generation requests. Background generation names its actor explicitly.
- **Goals and measurements:** certificate goals require a valid target score; general
  goals require a higher CEFR level unless already C2. Completion and goal writes enforce
  the same requirements. Scoreless goal edits preserve an existing measured score;
  changing certificate clears scores from the previous scale. `PlacementRecorder` requires
  the original measurement time and distinguishes provisional/final IELTS callbacks.
  Older results cannot replace newer measurements, and provisional callbacks cannot
  replace a final result of the same sitting. Learner profiles use optimistic versions.
- **Account export:** declared read-only joins include full-test sittings, roadmap
  stages/items/milestones/adjustments, level checks (old rows of `level_checks`, which nothing writes any more), exam selections, quiz answers and
  pronunciation words, friendships involving the caller (sent, received or accepted), and
  blocks placed by the caller. Blocks placed by other accounts are never exported.
  The export uses one repeatable-read snapshot and reports its
  per-kind row limit and possibly truncated sections in `exportMetadata`.
- **Cross-module reference:** `learner_profiles.placement_attempt_id` stores an exam
  attempt UUID. It is not a JPA relationship to the exam module. So does
  `learner_profiles.level_check_id` (kept name, no foreign key): since D-EXAM-1 step 5b it holds the
  exam attempt of the level check the level was measured by, not a `level_checks` row.
- **Public API:** `user.api.UserDirectory` and `user.api.PlacementRecorder` are the
  contracts for cross-module identity lookup and placement recording.
  `user.api.PublicProfileReader` hands other modules what other learners may see of an
  account - display name and avatar URL, never email - for a set of ids in one query,
  whether an id is a learner, and the learner search by display name (`friendship`, `chat` and `blog` use it).
  `lockLearners` takes shared user-row locks in id order inside the caller's write transaction,
  protecting a social role check against a concurrent role change without exposing user entities.
  `PlacementRecorder.recordLevelCheck` records a level measured by the roadmap's
  level check, keyed by the level-check exam attempt (recording it again changes nothing); `user.api.LearnerGoalReader` hands the roadmap and `blog` (for recommendations) the goal,
  level, certificate, target skills, daily study minutes and purposes as plain values, as strings: the
  reader maps them to its own enums. User entities,
  repositories, and service implementations remain internal.
- **Files:** profile images use the shared storage client, while object-key meaning
  remains owned by this module.

## `exam`

> **Đã lên kế hoạch, chưa có trong code:** [D-EXAM-1](decisions.md) - đề và bài làm Writing/Speaking, IELTS bốn section và level check có Speaking chuyển vào đây; lượt thi làm nhiều buổi và chờ chấm; bỏ các bảng full test. Subdomain: core.

Owns exam authoring, paper structure, questions, scoring configuration, attempts,
answers, and section results.

- **Tables:** `exams`, `exam_sections`, `section_parts`, `question_sets`,
  `question_set_options`, `questions`, `question_options`,
  `question_matching_answers`, `question_accepted_answers`, `grading_criteria`,
  `score_conversions`, `exam_attempts`, `attempt_section_results`,
  `attempt_answers`, `attempt_answer_options`, and
  `attempt_answer_criterion_scores`, and `exam_attempt_drafts`.
- **Deadline:** draft replacements lock the owning attempt and check the server
  deadline plus draft revision. A scheduled, idempotent finalizer grades only
  the last accepted snapshot when a browser is absent. Result reads also finalize
  expired live attempts; late client answers never enter the graded snapshot.
- **Sections of a windowed attempt (D-EXAM-1 step 3, in progress):** a paper whose draft carries
  `submission_window_seconds` (1 hour to 30 days, `Exam.allowSittingsOver`) gives its FULL attempts a `deadline_at`
  and one waiting `attempt_section_results` row per section type from the start. `ExamAttemptSectionService` opens
  (clock from `exam_sections.time_limit_seconds`, else the paper's duration), submits (a Listening or Reading section's
  answers, graded by `helper.SubmissionGrader` over `AnswerKey`; Writing and Speaking below) or skips a section under
  the attempt's row lock, then calls `ExamAttempt.settle`; endpoints are
  `POST /api/exam-attempts/{id}/sections/{sectionType}/open|submit|skip`, each answering with the sitting (see
  "Learner routes" below). Such an attempt is not submitted whole and is
  excluded from the deadline worker and abandon queries, and `worker.ExamAttemptSweeper` moves it on when nobody is
  there (below); a paper without a window is unchanged.
- **Writing and Speaking hand-in (D-EXAM-1 step 3, slice c2):** submitting a section of WRITTEN_RESPONSE or
  SPOKEN_RESPONSE questions stores one `attempt_answers` row per question and, in the hand-in's transaction, asks
  `grading.api.AnswerGrader` to mark each answered one (answer id = the row's id, submitted by the attempt's learner,
  prompt author = the paper's `created_by_user_id`). A written answer is the submitted text (`textAnswer` up to 30000
  characters on the request; TEXT_ENTRY stays at 200 in `SubmissionGrader.validate`); a text under `minimum_words` is
  still marked, the grader being told the minimum. A spoken answer is a question listed in the submitted answers, whose
  recording `ExamRecordingService.sealRecording` seals before the transaction opens: `submitSection` runs its
  transaction through a `TransactionTemplate`, and a section no longer open is refused before anything is sealed. The
  sealed key is stored as `audio_object_key` and sent to grading. A blank text or an unlisted question is unanswered:
  stored GRADED with 0 and not sent. An answered row is `AWAITING_MARKS` with no score; the section is SUBMITTED with no
  raw score while any row waits and scored 0 at once when none does, and the attempt settles to AWAITING_GRADES when
  every section is in. The prompt snapshot is `{prompt, taskType, rubricNotes, minimumWords}` (`minimumWords` for Writing
  only); the sample answer is not sent. The AI's marking counts against the learner's daily AI allowance (one call per
  answered question): `openSection` of a WRITING or SPEAKING section refuses with `GRADING_DAILY_LIMIT_REACHED` (409) when
  `AnswerGrader.canAfford` says the remaining allowance is smaller than the productive questions the attempt covers in it
  (`ExamGradingQuery.load(attempt)`, so a practice counts only its chosen parts), a local read before anything changes;
  Listening/Reading are unaffected. The hand-in and the sweep are never refused for the allowance: `grading` sends an
  answer that finds it spent to the teacher queue.
  `SubmissionGrader.grade` refuses a written or spoken answer with `RESPONSE_NOT_ACCEPTED_HERE`, so `AnswerKey.grade`
  is never reached with one.
- **Practising Writing and Speaking (D-EXAM-1, slice practice):** a practice whose chosen parts include a WRITING or
  SPEAKING part (`ExamAttempt.startSectionedPractice`, chosen in `ExamAttemptServiceImpl.planPractice`) is handed in
  section by section through the machinery above, not a second engine; a practice of Listening and Reading parts only is
  unchanged (no section rows, no deadline, submitted whole and scored at once).
  - **Sections:** one `attempt_section_results` row for each skill the chosen parts belong to, each totalled over the
    chosen parts' questions only, waiting to be opened in any order. `deadline_at` is the practice's own expiry (the
    learner's limit, or `UNTIMED_PRACTICE_WINDOW`), which is what caps every section's clock in
    `ExamAttempt.openSection`; so settling, the sweeper, marks and the grading window need no change. Whether an attempt
    is sectioned is still `deadline_at is not null`, and the start response lists `sections` as it does for a windowed
    attempt (the parts named as for any practice); no new field or mode.
  - **The part filter** lives in one place, `ExamGradingQuery.load(ExamAttempt)`: the whole paper, or a practice's chosen
    parts. Section rows, hand-in, recording tickets, the sweep, taking in marks, draft validation, scoring and the review
    all ask it for the attempt's questions, so a question of an unchosen part is `QUESTION_NOT_IN_EXAM` on a hand-in or a
    ticket and is ignored in a draft the sweep reads.
  - **Results:** each answer is marked by `grading` and keeps its points (`awarded_raw_score`); a practice gets no
    section band and no overall band (`ExamAttempt.overallBand`, `listeningOrReadingBand`, `markResponses`), the band
    and the criterion report staying in `grading`'s `current`. A scored practice is announced as
    `ExamSittingScored(..., full = false)`, which the roadmap ignores, and never records a placement. `result` reads
    like any scored attempt (sections, points, the chosen parts' review) and `ATTEMPT_RESULT_NOT_READY` until SCORED.
  - **Not replaceable:** an open sectioned practice cannot be replaced (`ATTEMPT_NOT_REPLACEABLE`, as for an attempt with a
    submission window); it is resumed, handed in, or ends at its deadline.
- **Marks and bands (D-EXAM-1 step 3, slice d1):** `worker.AttemptMarksListener` hears `grading.api.AnswerGraded` after
  commit and calls `ExamAttemptSectionService.markAnswer`, which runs in a transaction of its own under the attempt's row
  lock; the event is not durable, so `reconcileMarks(attemptId)` reads `AnswerGrader.current` for the attempt's answers
  still awaiting marks (the sweeper takes the same step). Exam keeps only the mark: a COMPLETED grading's `overall` band
  becomes `attempt_answers.awarded_raw_score` = band / 9 x the question's `max_raw_score` (two decimals), with `graded_at`; the
  report and per-criterion scores stay in `grading`, which `current` serves when a result screen needs them
  (`grading_criteria` and `attempt_answer_criterion_scores` stay unused). `AttemptAnswer.mark` is idempotent by the grading's
  `revision`, kept in `attempt_answers.grading_revision` (0 until a grading is taken in): it takes a mark only while the
  answer awaits marks or from a higher revision than the one held (an administrator's correction, also after SCORED); the
  same or a lower revision changes nothing. `graded_at` is stored as data and no longer compared. `is_correct` stays false on a Writing or Speaking answer, so its
  section's correct count is 0. `ExamAttempt.markSection` scores a section from its answers once every one is marked.
  - **Bands** exist only for an IELTS paper (`exams.certificate_type`), none for any other windowed paper. Writing is
    `IeltsBand.writing` of the one TASK_1 and one TASK_2 answer (any other composition has no band), Speaking the mean
    of its parts, each answer's band being its stored points taken back to the 9-band scale (`IeltsBand.bandFor`); an
    unanswered answer counts as band 0. A Listening or Reading section gets its band when handed in, by
    `BandConversion` over `score_conversions` as a single sitting does.
  - **Overall:** `ExamAttempt.settle` sets `exam_attempts.converted_score` to the IELTS mean of the four section bands
    when all four sections have one (that is, when it reaches SCORED). A correction after SCORED recomputes the section,
    the totals and the overall band and keeps `scored_at`. No provisional band is stored: the lower of Listening and
    Reading is read off the section bands. A mark arriving after the attempt is EXPIRED is recorded on the answer and
    its section; the attempt stays EXPIRED.
- **Sweeper (D-EXAM-1 step 3, slice d2):** `worker.ExamAttemptSweeper` (every 30 seconds, `app.exam.attempt-sweep.*`, on
  unless disabled) reads up to 50 open attempts with a deadline that have something due - past the deadline, or with a
  section open past its own clock (`ExamAttemptRepository.findIdsDueForSweep`) - and up to 50 waiting on marks
  (`findIdsAwaitingGrades`), oldest deadline first, and calls `ExamAttemptSectionService.sweep` for each: a failure is
  logged and the next attempt goes on, and an attempt with nothing due is left as it is, so a sweep can repeat.
  - **A section whose clock ran out** (`AttemptSectionResult.isOverdue`) is handed in from the last draft in
    `exam_attempt_drafts`, its answers being those the draft holds for that section's questions (no draft: none), dated at
    the section's `expires_at`. It goes through the code the learner's `submitSection` uses (`handInSection`: grading of
    Listening and Reading, answers stored and sent to `grading` for Writing and Speaking, an all-empty section scored at
    once); only the learner's path refuses a hand-in after the clock (`SECTION_TIME_UP`), and the sweep acts as the
    attempt's learner without a current user.
  - **Speaking recordings** of the questions the draft lists are sealed before the transaction opens, as in the learner's
    hand-in; the sweep cannot refuse, so a recording that cannot be sealed (`RECORDING_MISSING`, `RECORDING_INVALID`)
    leaves its question unanswered (stored GRADED with 0, not sent). A storage failure fails that attempt's sweep and it
    is tried again. The client must list a spoken question in the draft once its recording is uploaded.
  - **Then, under the attempt's lock,** the marks `grading` holds for answers still awaiting them are taken in, and
    `ExamAttempt.settle` runs at the time the sweep began: SCORED or AWAITING_GRADES once every section is in, EXPIRED
    once the deadline has passed with a section missing (an open one having just been handed in from its draft) or
    `GRADING_WINDOW` has passed with marks missing. An EXPIRED attempt is not swept again, so a late mark still reaches it
    only through the announcement.
  - **Draft saving** is per section (`PUT .../sections/{sectionType}/draft`, see "Learner routes"), so the draft the
    sweep reads holds each section's answers as last saved while that section was open and on its clock. The
    whole-attempt `ExamAttemptServiceImpl.saveDraft` refuses an attempt with a deadline (`DRAFT_SAVED_PER_SECTION`).
- **Announcing a scoring (D-EXAM-1 step 3, slice 3b-3c):** an attempt with a submission window reaches SCORED only in
  `ExamAttempt.settle`, which `ExamAttemptSectionServiceImpl` calls through one private step, `settleAndAnnounce`, from
  every path: a section's hand-in or skip, `markAnswer`, `reconcileMarks` and `sweep`. When that step moves the attempt
  to SCORED it publishes `exam.api.ExamSittingScored(attemptId, userId, examId, full)` in the same transaction - `full`
  being false for a practice - as `ExamAttemptServiceImpl.scoreAttempt` does for a single sitting, listeners running after
  commit - and for a PLACEMENT paper's full attempt calls `user.api.PlacementRecorder.record` with the attempt's
  percentage and start time (a practice never does). Only that move is
  announced: an administrator's correction of a SCORED attempt and an EXPIRED attempt are not, and settling again
  after the move (the sweep takes in marks, then settles twice) announces nothing more. The one other `settle` call,
  in `ExamAttemptServiceImpl.start` for an open attempt past its deadline, can only expire it.
  - **IELTS band into the profile (D-EXAM-1 step 6):** the same step also calls `PlacementRecorder.recordIeltsBand` for a
    full (not practice) attempt over the four skills, as `FullTestSittingServiceImpl` does for a full test, keyed by the
    attempt id and its start time: the provisional band (`ExamAttempt.provisionalBand`, the lower of the Listening and
    Reading bands) once, in the hand-in that gives the second of them a band (`finalResult = false`); the overall band
    (`converted_score`) when the attempt moves to SCORED, and again when a correction of a SCORED attempt changes it
    (`finalResult = true`). A paper without bands (not IELTS) or without all four sections, such as a full test's own
    Listening + Reading paper, records nothing here; the full test keeps recording its own until step 7.
  - **Listeners:** `RoadmapResultListener` and `FullTestSittingListener` take it as they take a single sitting's. A
    windowed attempt has `scored_at`, `submitted_at`, section points and `scorePercentage` like any scored attempt,
    and `converted_score` only as an IELTS overall band (all four sections banded), so a roadmap milestone, which
    needs one, ignores a windowed paper that is not IELTS; an IELTS roadmap's milestones name such a paper and are
    passed on that band like any certificate's (D-EXAM-1 step 5a). A level check is such an attempt of a `LEVEL_CHECK`
    paper: the roadmap reads its three sections (D-EXAM-1 step 5b, see `roadmap`).
- **Speaking recordings (D-EXAM-1 step 3, slice c1; routes in "Learner routes"):** `ExamRecordingService` issues the
  upload ticket for a SPOKEN_RESPONSE question of the learner's own attempt while its section is open and on its clock
  (`ExamAttempt.requireSectionOpen`), and seals the recording. No table: **the upload id is the question id**, and both
  keys follow from the attempt and question in `app.storage.speaking-bucket`
  (`exam-recordings/{attemptId}/{questionId}/upload.wav` is the only key a ticket signs, `.../answer.wav` is the sealed
  one), so a second ticket replaces the earlier upload and storage cannot grow however many tickets are asked for (no
  ticket rate limit, for that reason). The presigned PUT pins `audio/wav` and the declared length (32044 bytes to 10 MB);
  its life is the configured `speaking-upload-url-ttl` or the section's time left, whichever is shorter.
  `maximumSeconds` follows the question's task type (`ResponseTaskType.maximumRecordingSeconds`: 120 for PART_2, 180
  otherwise). Sealing checks the copy at the sealed key, not the writable upload: `shared.storage.PcmWav` (RIFF/WAVE,
  one PCM `fmt `, mono, 16 kHz, 16-bit, one `data` chunk of at least one second and at most `maximumSeconds` + 1) ->
  `RECORDING_INVALID`; then the upload is removed. The learner's `seal` (`RECORDING_NOT_FOUND` when the question is no
  spoken one of the attempt or nothing was uploaded or sealed) needs an open section only while an upload is waiting, and
  answers again harmlessly once sealed; `sealRecording`, which the section hand-in and the sweep call, does the same
  without state checks and is a no-op for a recording already sealed (`RECORDING_MISSING` when there is none). All
  storage I/O is outside any transaction. `PcmWav` lives in `shared.storage` because `assessment` still validates
  full-test audio with it and does not depend on `exam`; it stays until step 7 removes that use.
- **Learner routes (D-EXAM-1, slice learner-routes):** the routes the web and mobile section screens call
  (`packages/contracts` `SectionSitting`, `RecordingTicket`), all on `ExamAttemptController`, all for the caller's own
  attempt (`ATTEMPT_NOT_FOUND` otherwise); a section type that is no `SectionType` is `SECTION_INVALID` (400), one the
  attempt does not have `SECTION_NOT_FOUND` (404).
  - `GET /api/exam-attempts/{id}/sections` -> `SectionSittingResponse` (`attemptId, examId, title, status, sectioned,
    deadlineAt, gradingDeadlineAt` (= deadline + `GRADING_WINDOW`), `draftVersion, draftAnswers[]`, `sections[]` (`id`
    is the paper's `exam_sections.id`, `type, status, startedAt, expiresAt, submittedAt, rawScore, maxRawScore, band`
    (= the section's `converted_score`), `questionCount`), `answers[]` (`questionId, gradingStatus, textAnswer, audioUrl,
    report, rawScore`), `overallBand, estimated`). **Strictly a read** (`ExamAttemptSectionService.inspect`): no row
    lock, no hand-in of a section whose clock ran out, no settle, no request to grading; a section stays IN_PROGRESS
    until the sweep (30 s) hands it in. It serves a windowed attempt, a sectioned practice (only the sections the
    practice covers) and a scored single sitting (its sections). `answers[].report` is read from `grading` through
    `AnswerGrader.current` (exam stores only the mark) for answers that have text or a recording; `audioUrl` is a
    10-minute presigned GET of the learner's own sealed recording; `rawScore` is 0 while an answer awaits marks.
    `overallBand` is the attempt's `converted_score`, null before it has one; `estimated` is true while the attempt is
    IN_PROGRESS or AWAITING_GRADES and has none (no provisional band is computed - the screen hides the band while it is
    null).
  - `POST .../sections/{sectionType}/open|skip` and `POST .../submit` (`{answers[{questionId, selectedOptionIds,
    textAnswer (<= 30000), audioUploadId}]}`) answer with the same sitting. `audioUploadId` must be the question's own
    id on a spoken question (`AUDIO_UPLOAD_INVALID` otherwise, also on a question that is not spoken); a spoken question
    listed in the answers is answered, with or without it. A submit after the clock is still `SECTION_TIME_UP`; the
    sweep hands in the draft. A submit of a section already SUBMITTED or SKIPPED is a retry: it answers 200 with the
    sitting and changes nothing (checked before anything is validated or sealed, and again under the lock; a section
    never opened is still `SECTION_NOT_OPEN`).
  - `PUT .../sections/{sectionType}/draft` (`{version >= 0, answers <= 500}`): the section must be open and on its clock
    (`SECTION_NOT_OPEN`, `SECTION_EXPIRED`, via `ExamAttempt.requireSectionEditable`); the answers are validated against
    that section's questions only (`ExamGradingQuery.load(attempt)`, so a practice's unchosen parts are
    `QUESTION_NOT_IN_EXAM`) and **replace only that section's answers in the attempt's single `exam_attempt_drafts` row,
    keeping the other sections' answers**; `version` is the one revision of that row (`EXAM_DRAFT_CHANGED` when stale),
    which the client reads back as `draftVersion`. The whole-attempt `PUT .../draft` is for single sittings only.
  - `POST .../recordings` (`{questionId, contentLength 32044..10485760}`) -> `{uploadId, uploadUrl, contentType,
    contentLength, maximumSeconds, expiresAt}`; `POST .../recordings/{uploadId}/seal` -> 204 (see Speaking recordings).
  - Removed: `POST .../questions/{questionId}/recording` (nothing called it).
- **Entry points:** administrator authoring APIs, learner catalogue and safe paper
  delivery, plus the start, submit, grade, and result lifecycle for exam attempts.
- **Authoring contract:** admin editors create/read/update through `/api/admin/exams/authoring`
  and `/api/admin/exams/{id}/authoring`; updates require the authoring version. The old
  metadata create/update, signed detail and content-only HTTP endpoints have been removed.
  Media upload, catalogues and review actions remain separate operations.
- **IELTS mock-test content (D-EXAM-1 step 4):** one `MOCK` IELTS paper holds all four skills, and its authoring JSON
  is built in one place, `ai_service/app/generation/ielts/build.py`: Listening, Reading, Writing (`scoredByCriteria`,
  3600 s, Task 1 and Task 2 as one `WRITTEN_RESPONSE` question each, 10 and 20 marks) and Speaking (840 s, Part 1-3 as
  one `SPOKEN_RESPONSE` question each, 10 marks), a seven-day `submissionWindowSeconds`, `durationSeconds` the sum of the
  four section clocks. The offline loader (`scripts/load_ielts_trial.py`) and the server's "generate with AI" both take
  that JSON as it is and attach the media afterwards: the Listening audio on the parts and the Writing Task 1 chart as
  `imageObjectKey` of the question set holding the `TASK_1` question. Generation does this through
  `api.GeneratedPaperWriter` (`createDraft`, `uploadAudio`/`attachListeningAudio`, `uploadImage`/`attachTask1Chart`,
  `submitForReview`), each naming the author because the worker has no signed-in user; uploads run outside the
  transactions that attach them. The committed trial paper is `src/test/resources/ielts/academic-trial-mock-test-1.json`.
- **Prepared-folder import:** the web client converts the supplied Excel/CSV tables
  and local media references into the same authoring contract, previews them, and
  saves a draft only after explicit confirmation. `POST /api/admin/exams/authoring/validate`
  runs metadata/content invariants without creating rows. Direct media tickets at
  `/{id}/media/uploads` require an editable owned draft and bind size/type; completion
  validates an immutable copy before returning its key. Temporary `incoming/` keys
  cannot be attached to paper content. Large media bytes bypass the web/BFF process;
  storage CORS/lifecycle configuration remains an operations responsibility.
- **What of `testing`'s parallel implementation exists here (merged 2026-12-02, D-EXAM-1):** the authoring contract
  above, the import validation and direct media upload (`ExamImportController`, `ExamMediaUploadService`), the
  attempt's `deadlineAt` on `ExamAttemptResult`/`ExamAttemptResponse`, and everything unrelated to Writing/Speaking.
  The other core of commit `0b534a5` is not here: no `ExamSectionController`/`ExamSectionService`/sweeper/listener
  (`ExamAttemptSectionService` and `worker.ExamAttemptSweeper` are the section engine), no recording ticket table
  (`exam_answer_uploads`: V108 created it and V114 drops it; recordings use the deterministic keys of
  `ExamRecordingService`), and no `ProductiveGradingEngine`/`GradingReports`; `GET /api/exam-attempts/{id}/sections`, the
  per-section draft route, `/recordings` and `/recordings/{uploadId}/seal` are served by our engine ("Learner routes"). Columns
  V108 added to `attempt_answers` and `exam_attempts` that this design does not use are dropped by V114:
  `attempt_answers.grading_report`, `prompt_snapshot`, `audio_content_type`, `audio_content_length` and
  `exam_attempts.last_reconciled_at` (with its index) - the report lives only in `answer_gradings.report`.
  `attempt_answers.grading_revision` (V108) holds the revision of the grading whose marks the answer carries (see "Marks and
  bands"). V108's 24 `grading_criteria` seed rows stay with the tables until D-EXAM-1 step 7; no code writes
  `attempt_answer_criterion_scores` (account erasure only deletes from it). `attempt_answers.grading_status` is
  `GRADED` or `AWAITING_MARKS` (CHECK from V114; V114 also turned `PENDING` rows into `AWAITING_MARKS` with nothing
  awarded). The learner catalogue lists an IELTS paper only when it has all four section types (D-EXAM-1 step 6, one correlated count on
  `exam_sections` in `ExamRepository.searchCatalogue` / `searchCatalogueByBestScore`); a Listening/Reading-only IELTS paper (an old
  full-test component) stays hidden, and keeps working inside its full test until step 7. Detail, outline and start of a published
  paper never refused IELTS, so only the list changed.
- **Modes:** one active attempt per learner, paper and mode. FULL and PRACTICE
  may remain open independently; replacing one never finalizes the other.
  Active-attempt previews are read-only and do not start or reset a clock.
- **Level checks:** `exam_type = LEVEL_CHECK` papers (Reading for vocabulary and grammar, Listening, Speaking) are
  full-sitting only and stay out of the learner catalogue; the learner may skip Speaking
  (`ExamAttempt.skipSection`). `exam.api.ScoredExamAttemptReader` reports a learner's sitting as per-section
  points and status for the roadmap's milestones and level check, without exposing exam entities: a section with
  no marks yet (not handed in, skipped, or Speaking awaiting marks) has `awarded` null, and `latestFull` /
  `examIdsOfFullSittings` / `scoredFullSince` give the roadmap the learner's latest attempt of a paper type, the
  papers already sat, and a page of recently scored ones for its sweep. `exam.api.FullAttemptStarter` starts
  (or returns the open) full attempt of a published paper for the signed-in learner on the roadmap's behalf.
- **Answer shapes:** `SINGLE_CHOICE`, `MULTIPLE_CHOICE` ("choose N", a share per
  correct option, never more than N chosen) and `TEXT_ENTRY` (typed, graded against
  `question_accepted_answers` with only case and whitespace forgiven). The rules live in
  `helper.AnswerKey`. `MATCHING` picks one entry of the list its question set shares
  (`question_set_options`, keyed by `question_matching_answers`); the learner's paper
  carries the list but never the key, and the choice is stored in
  `attempt_answer_options.question_set_option_id`.
- **Written and spoken responses (D-EXAM-1 step 1):** `WRITTEN_RESPONSE` and `SPOKEN_RESPONSE`
  questions live only in a WRITING or SPEAKING section, have no options or answer key, and carry
  `rubric_notes`, `sample_answer`, (written only) `minimum_words` and a `task_type` (`ResponseTaskType`: TASK_1 or TASK_2
  for a written response, PART_1, PART_2 or PART_3 for a spoken one, the values `assessment_tasks` uses);
  `Question.create` requires the task type on a productive question and refuses it on any other, and CHECKs on
  `questions` back it up (V110 leaves the column nullable for drafts saved before it existed). The Task 1 chart is the
  image of the part or question set. A paper with a Writing or Speaking section is sent for review, approved and published
  like any other, once it has a submission window (`Exam.requireSittable` refuses it without one: `EXAM_PRODUCTIVE_NEEDS_WINDOW`,
  fed by `ExamRepository.countProductiveSections`), every Writing or Speaking section has a clock of its own (the author sets
  `time_limit_seconds`, the system never fills it in: `EXAM_SECTION_TIME_REQUIRED` lists the section types, checked by
  `ExamReviewServiceImpl` from `ExamRepository.findProductiveSectionTypesWithoutClock`) and every written or spoken question has its task type
  (`QuestionRepository.findIncompleteQuestionOrderNos` reports one without as `EXAM_HAS_INCOMPLETE_QUESTION`; such a
  question has no options or answers to be incomplete in). TOEIC is Listening and Reading only: a TOEIC paper with a Writing or
  Speaking section is refused (`EXAM_TOEIC_LISTENING_READING_ONLY`, in `Exam.requireSittable`). The IELTS Writing and Speaking rules
  are in `ExamBlueprint` (see below). All of these are checked at send-for-review, approve and publish; `validateAuthoring`'s dry run
  does not run the publish rules. Learner paper DTOs never carry the rubric, sample or task type.
- **Question numbers:** computed once by `helper.QuestionNumbering` over the whole
  paper and sent with the paper and the review; screens do not count. IELTS restarts
  at 1 in each section, TOEIC counts on.
- **Bands:** each scored attempt writes one `attempt_section_results` row per section.
  A full section whose points the certificate's `score_conversions` table covers gets
  a band (`helper.BandConversion`); a practice never does. `score_conversions` is
  reference data. Rows **without a certificate** (V115, `certificate_type` null) are the roadmap's
  percentage-to-CEFR conversions for the level check and are never used for a certificate: `section_type` is
  READING (vocabulary and grammar), LISTENING or SPEAKING, `raw_score_from..raw_score_to` are the whole
  percentages of the section's points the band covers (lookup: the highest `raw_score_from` at or below the
  percentage, in the newest `effective_from` set in force on the scoring date), `converted_score` is the band
  as a number (A1 = 1 .. C2 = 6) and `cefr_level` the band. A Speaking section's points are its graded band over
  9, so its rows are the old `speaking_level_conversions` as band / 9 * 100. A check constraint requires a
  section and a band on such a row; `uq_score_conversions` (nulls not distinct) keeps them unique. `roadmap`
  reads them through `LevelBandQuery`. IELTS is supplied by migration. Admin may append a complete TOEIC
  Listening/Reading reference through `/api/admin/exam-score-conversions/toeic` with
  source and effective date. Every correct count 0..100 must be covered exactly once
  per skill, with monotonic scores 5..495 in steps of five. Rows are inserted in one
  statement; existing dated tables and scored results are immutable. Full TOEIC papers
  use correct counts rather than weighted raw points for conversion and persist the
  L/R total in `exam_attempts.converted_score`; practice never receives a total.
- **Read model:** ordinary reads belong in `ExamRepository`; complex paper assembly
  may use the module's read-only `query/` package.
- **Files:** question media and private attempt media are exam-owned even when the
  shared storage client performs the I/O.
- **IELTS full test:** groups one full Listening + Reading sitting of a `MOCK` paper
  with Writing Task 1, Writing Task 2 and Speaking Parts 1-3 from `assessment` into
  one sitting with an overall band.
  - **Who sits it:** it is the IELTS learner's placement test, and is also in the
    catalogue without a roadmap (`/api/full-tests`). Only learners aiming at IELTS may
    start one (`user.api.LearnerGoalReader`); TOEIC learners keep the placement paper.
  - **Tables:** `full_tests` and `full_test_sittings` (V082). Only exam writes them.
    The five tasks are assessment's and are referenced by id only.
  - **Availability:** sending for review, approval and starting recheck that each skill
    has 40 whole marks and usable band conversions for every score from 0 through 40.
    Grading deadlines use assessment's `assessedAt`, so an on-time grade still counts
    if a missed event is reconciled after the cutoff. A paper or task cannot be archived
    while referenced by a pending/published full test or an unsettled sitting, even if
    that full test has been archived. Publication, starting and archival share an
    advisory transaction lock. Assessment publishes `AssessmentTaskArchiving` synchronously
    before archival; exam may veto it without making assessment depend on exam.
  - **Rules:** `FullTest` follows a paper's review workflow and can be published only
    when its paper is a published IELTS mock of its variant with Listening and Reading
    and all five tasks are published IELTS tasks of the right slot. `FullTestSitting`
    attaches the latest full scored sitting of the paper and the latest submitted
    answer to each task started since the sitting, if submitted within seven days, and
    never swaps one once attached. The provisional band is the lower of Listening and
    Reading; Writing weights Task 2 twice, Speaking averages its parts, and the overall
    band is the IELTS mean of four (`helper.IeltsBand`).
  - **Reads and events:** Writing/Speaking bands and task facts come from
    `assessment.api.AssessmentBandReader`. `worker.FullTestSittingListener` settles a
    learner's open sittings after `ExamSittingScored` or `AssessmentAnswerGraded`
    commits; those events are not durable, so reads and `FullTestSittingSweeper`
    (every 10 minutes, `app.exam.full-test-sweep.*`) catch up and close sittings past
    their deadline.
  - **Concurrency:** a sitting is settled under a row lock with `@Version`; one open
    sitting per learner and full test is a partial unique index.
  - **Results out:** both bands reach the learner profile through
    `user.api.PlacementRecorder.recordIeltsBand`. `exam.api.FullTestCompleted` announces
    a final band and `exam.api.CompletedFullTestReader` reads it; the roadmap no longer uses either (D-EXAM-1 step 5a).
  - **Why:** the full test must exist without a roadmap, and exam already owns mock
    papers and sittings. The grouping has no rules beyond combining bands, so a module
    of its own would only add wiring. `assessment` does not depend on `exam`, so the
    new dependency makes no cycle.
  - **Revisit if:** the full test gains rules of its own (retake policy, pricing, a
    review workflow unlike a paper's), or `assessment` ever needs to read exam data.

IELTS release hardening (V092–V094): `exam` additionally owns `full_test_component_attempts`
and `full_test_band_revisions`. Component attempts are created through
`FullTestComponentService`, under the owning sitting's lock, with a unique attempt claim.
`assessment.api.FullTestAssessmentStarter` creates/resumes assessment-owned drafts and
upload tickets; assessment never depends on exam. Standalone practice is not inferred into
new full tests. V094 recovers only unambiguous pre-deployment submissions.

Completed full tests may be amended after an administrator corrects an attached grade;
the original completion time and before/after band audit are retained. Profile updates
retain measurement-time ordering. Passed roadmap milestones retain their historical
achievement; they are not silently revoked or reused to pass another stage.
The sweep performs a declared read-only join to `assessment_attempts.version` to detect
missed corrections independently of clocks, and rotates all open sittings by last
reconciliation time. Assessment bands are batch-read through their owning API.
History is paged (default 20, maximum 100) with one batched full-test lookup.
Account export's declared reads include component bindings and band revisions scoped
through the owner's `full_test_sittings` rows.

Publication uses `ExamBlueprintQuery`/`ExamBlueprint` for complete IELTS/TOEIC mock
structure, required audio/passage references and section times. Writing and Speaking parts are not counted among the
seven Listening and Reading parts, and the paper's duration is the sum of its sections' clocks, which for a Listening +
Reading paper is what it was. An IELTS mock may add one Writing and one Speaking section (`EXAM_BLUEPRINT_INVALID`, the
message names the rule): Writing runs exactly 3600 s and holds exactly one `TASK_1` and one `TASK_2` question; Speaking runs
660-840 s (11-14 minutes) and holds at least one `PART_1`, `PART_2` and `PART_3` question. Tasks and parts are told apart by
`questions.task_type` (`ExamBlueprintQuery.Part.taskTypes`), never by title or order number. Uploaded asset bytes
remain validated by their upload owner. IELTS full-test availability rechecks the gate.
Academic is the supported full-test variant; General Training remains unavailable until
its content and conversion references are supplied. Flexible seven-day completion is
retained; the UI does not claim a continuous timed mock. Full-test Speaking Part 2 has
one minute of preparation and a two-minute recording limit. Assessment validates the
sealed PCM WAV's actual duration before enqueueing; ordinary practice retains rerecording.

## `flashcard`

Owns flashcard authoring, vocabulary sets and cards, spaced repetition, review
history, learner statistics, and flashcard batch import.

- **Tables:** `flashcard_sets`, `flashcards`, `flashcard_reviews`, and
  `flashcard_review_logs`. Only this module writes them.
- **Entry points:** administrator authoring/review/import APIs, learner catalogue,
  study/rating lifecycle, and flashcard statistics.
- **Authoring contract:** staff content is saved through `/sets/authoring` and
  `/sets/{id}/authoring`; the old create-set/add-cards HTTP endpoints have been removed.
  The service methods remain shared by authoring, import and pipeline tooling.
- **Import:** `flashcard.helper.FlashcardImport` validates generated batches and
  `AdminFlashcardService` writes accepted cards into a draft set.
- **Learner-authored (personal) sets:** `flashcard_sets.kind` is `CATALOGUE` (staff
  content, reviewed) or `PERSONAL` (a learner's own). A personal set lives in the same
  tables so study, rating, SRS and statistics work on it unchanged; it is created
  `PUBLISHED`, never enters review (`FlashcardSet` refuses every lifecycle method), and
  authoring, the admin overview and the roadmap catalogue read `kind = 'CATALOGUE'` only.
  Editor: `/api/flashcards/my-sets` (create with cards in one batch, then add one card or
  append a validated batch through `/my-sets/{id}/cards/import`; edits stay in place,
  because review rows hang off the card id). Personal imports keep duplicates by default;
  `SKIP_EXACT` skips matching term/meaning pairs after NFC, outer-trim and line-ending
  normalization. Shelves:
  `GET /api/flashcards/sets?scope=CATALOGUE|MINE|COMMUNITY`.
- **Visibility of a personal set:** `PRIVATE`, `PUBLIC`, or `SELECTED_FRIENDS` with the
  chosen readers in `flashcard_set_shares` (written only by this module). The rule is
  `FlashcardSet.isVisibleTo(viewer, blockedEitherWay, selectedFriend)`: the owner always;
  nobody blocked either way; a share row counts only while the reader is still the
  owner's friend, so unfriending withdraws access without touching the row and
  befriending again restores it. Every read path - detail, summary, study queue,
  rating - goes through it and answers `FLASHCARD_SET_NOT_FOUND` otherwise.
  `FlashcardCatalogueQuery.VISIBLE` is the same rule in SQL for lists; keep the two in
  step. A friend list must be non-empty for `SELECTED_FRIENDS`, empty otherwise, and
  every id on it a current friend when saved (`FLASHCARD_SHARE_NOT_FRIEND`).
- **Talks to:** `friendship` via `FriendshipReader` (`friendIdsOf`, `areFriends`,
  `isBlockedEitherWay`, `blockedEitherWay`) and `user` via `PublicProfileReader` (owner
  and shared-with names for a page in one call). It reads neither module's tables.
- **Erasure and export:** a learner's personal sets (with cards, shares and everyone's
  progress on them, by cascade) are deleted by `AccountServiceImpl` before the user row,
  because `created_by_user_id` restricts; the export includes them.

## `quiz`

Owns quiz authoring, all five question shapes, attempts, deterministic matching
shuffle, and grading.

- **Tables:** `quizzes`, `quiz_questions`, `quiz_question_options`,
  `quiz_question_tokens`, `quiz_question_pairs`, `quiz_attempts`, and
  `quiz_attempt_answers`. Only this module writes them.
- **Entry points:** administrator authoring/review APIs plus learner catalogue,
  start/resume, submission, and result APIs.
- **Authoring contract:** `/api/admin/quizzes/authoring` and `/{id}/authoring`
  replace the old create-quiz/add-questions HTTP endpoints.
- **Answer keys:** a paper delivered mid-attempt carries no correct answer. Each
  audience gets its own projection rather than a shared record with fields blanked
  out.

## `dictation`

Owns dictation authoring, sentence/audio metadata, attempts, scoring, the mistake
queue, learner statistics, and shadowing batch import.

- **Tables:** `dictation_lessons`, `dictation_sentences`, and
  `dictation_attempts`. Only this module writes them.
- **Entry points:** administrator authoring/review/import APIs plus learner
  catalogue, practice/submission, mistake queue, and statistics APIs.
- **Paged catalogue:** `/api/dictation/catalogue` filters topic, title, CEFR level and
  owner progress before pagination; sort values are allowlisted. A single metadata
  query returns the page, filtered total and the caller's latest published lesson.
  It does not hydrate sentence transcripts or sign audio URLs. The older `/lessons`
  contract remains available to existing mobile clients.
- **Authoring contract:** `/lessons/authoring` and `/lessons/{id}/authoring`
  replace the old create-lesson/add-sentences HTTP endpoints.
- **Public API:** `dictation.api.DictationCompletionPolicy` exposes the completion
  rule needed by `progress` without exporting the scorer or its internal types.
- **Submission retries:** an optional client `submissionId` identifies one submission per learner
  (`dictation_attempts.client_submission_id`, V110). Replaying the same sentence and answer returns
  its stored score; reusing the id for different content is refused. Older clients without an id
  retain one row per submission. Practice queues omit unpublished lessons while history is retained.
- **Statistics:** sentence totals count distinct sentences; daily activity and history count submissions.
  Audio seconds are estimated from clip durations per submission, not measured playback time.
- **Import:** `dictation.helper.DictationImport` validates generated batches and
  `AdminDictationService` writes accepted lessons as drafts.

## `progress`

Owns the read-only composition behind Daily Path, XP/level, streaks, daily quests,
and the administrator overview. It owns no business write table and maps no other
module's table as a JPA entity.

The lifetime XP and today's quest counters share one owner-scoped aggregate query;
results are not globally cached. Other independent dashboard reads remain bounded
by the existing connection pool through `ParallelReads`.

- **Entry points:** `GET /api/daily-path` and `GET /api/admin/overview`.
- **Cross-module read:** `DailyPathQuery` reads activity from flashcard, quiz,
  dictation, exam and assessment tables, and for Writing/Speaking suggestions the exam paper tree
  (`exams`, `exam_sections`, `section_parts`, `question_sets`, `questions`), `exam_attempt_parts`,
  `attempt_section_results` and the learner's `learner_profiles`/`user_learning_purposes`.
  `AdminOverviewQuery` reads user, speaking, exam (including the paper tree for Writing/Speaking
  questions), flashcard, quiz, dictation and assessment tables. Both are documented read-only
  joins; no `progress` code writes those tables.
- **Writing and Speaking suggestions (D-EXAM-1 step 5c):** `DailyPathQuery.productiveTasks` suggests parts of
  published IELTS `MOCK` papers (certificate `IELTS`) whose questions are `WRITTEN_RESPONSE` or
  `SPOKEN_RESPONSE`, and only to a learner with the certificate purpose and an IELTS target (the rule
  `LearnerGoalReader` serves, applied in the same SQL); every other learner gets none, and `assessment_tasks` are no
  longer read. A part is practised once a `PRACTICE` attempt of the learner covers it (`exam_attempt_parts`) and that
  attempt's `attempt_section_results` row for the part's skill is `SUBMITTED`; a chosen but unsubmitted section does
  not count. Parts practised today show as done, parts never practised are suggested, parts practised on an earlier day
  are not. Order: practised today first, then newest paper, then paper order. A node carries `targetId` = exam id
  and `partId` = part to practise (`partId` is null for every other kind); the client starts a PRACTICE attempt over
  that part. Handing in its section earns XP and a streak day (see Productive practice); a practice of other parts
  adds neither.
- **Admin overview:** `WRITING_ASSESSMENT` and `SPEAKING_ASSESSMENT` count the `WRITTEN_RESPONSE` / `SPOKEN_RESPONSE`
  questions held by exam papers, split by the status of their paper (drafts, pending review, published).
- **Productive practice:** a valid first submission on each attempt counts once for study activity and the existing practice-attempt XP rate. Regrading, retrying a grader and reading a report do not add another submission. Drafts count for neither XP nor streak.
  Since D-EXAM-1 the same holds for a `SUBMITTED` WRITING or SPEAKING `attempt_section_results` row of a `PRACTICE`
  `exam_attempts` row: each earns `QUIZ_ATTEMPT_XP` (20, what an `assessment` attempt paid) and the day of its
  `submitted_at` is a study day. `DailyPathQuery` counts these with `assessment_attempts` as `productive_attempts`, until
  the `assessment` tables are removed. An opened but unsubmitted section, Listening/Reading practice and FULL attempts
  add nothing of their own; a FULL attempt still counts once when SCORED. One section is paid once however many parts it
  covers, which equals the node's advertised reward because a node practises one part per attempt.
- **Roadmap:** with an active roadmap, the outstanding work is cards due, then the
  current stage's unfinished content due by this week of the stage (from
  `roadmap.api.RoadmapTodayReader`), then the stage's milestone once its required
  content is done. Without one, the general rules above choose the work. A roadmap item of kind `EXAM_PART`
  (D-EXAM-1 step 5d) is a WRITING/SPEAKING node with `targetId` = exam id and `partId` = part id, as the suggestions
  above; node identity includes the part, so the two never list one part twice.
- **Derived, not stored:** plans, experience, levels, streaks, and quests are
  computed on every read. There is no points ledger or persisted daily path to
  drift out of step with activity.

## `roadmap`

> **Đã làm một phần:** [D-EXAM-1](decisions.md) bước 5b - level check là lượt thi đề `LEVEL_CHECK` ba section trong `exam`; `roadmap` không còn đọc/ghi `level_checks`, `level_check_conversions`, `level_check_weights` (bảng bỏ ở bước 7).

Each sitting can pass at most one milestone of a roadmap, for every mock paper,
IELTS included. Settlement checks consumed result IDs under the roadmap
lock; timestamp equality never allows reuse. Explicit mock attachment also checks
the sitting's start time, rather than its later grading time.

Owns each learner's plan towards their goal: stages, the content scheduled in each,
the milestone that closes each stage, the level check, and the history
of how the plan changed.

- **Tables:** `learning_roadmaps`, `roadmap_stages`, `roadmap_items`,
  `roadmap_milestones`, `roadmap_adjustments`. Only this module writes them. `level_checks`,
  `level_check_conversions` and `level_check_weights` are no longer read or written (step 7 drops them);
  `roadmap_milestones.result_level_check_id` is no longer mapped either: a level-check milestone keeps its
  result attempt in `result_exam_attempt_id`.
- **Entry points:** `GET/POST/DELETE /api/roadmap`,
  `POST /api/roadmap/milestones/{id}/sittings`, and `/api/roadmap/level-checks`
  (`POST` starts, or returns the open, attempt of the published `LEVEL_CHECK` paper and answers with the attempt
  and exam ids; `GET /latest` is the learner's latest such attempt as a level-check view). Skipping Speaking is
  the exam route `POST /api/exam-attempts/{id}/sections/SPEAKING/skip`.
- **Generation:** `ROADMAP_GENERATION` jobs on the `ai` queue, outside the
  learner's daily allowance but limited to five a day each. The payload carries the
  goal and the candidate content; `RoadmapGenerationHandler` asks the LLM and
  `helper.RoadmapPlanValidator` refuses any plan that schedules content not offered,
  skips a level, misses the goal, runs past the target date or asks for more minutes
  a week than the learner has. A refused plan is retried; the last failure marks a
  first plan `FAILED` and leaves an adjusted plan as it was. A token on the roadmap
  fences out results of requests that were replaced.
- **Adjustment:** a failed milestone, falling a week behind a stage's planned end,
  or a changed goal of the same kind replaces the stages not yet passed. Passed
  stages are never replaced. A different goal supersedes the plan.
- **Level check (D-EXAM-1 step 5b):** a level check is a full attempt of the published `LEVEL_CHECK` exam paper,
  not a row of the roadmap: `LevelCheckService.start` opens it through `exam.api.FullAttemptStarter` (a paper the
  learner has not sat where there is one, else the open attempt; a certificate learner is refused with
  `LEVEL_CHECK_NOT_FOR_CERTIFICATE`, since the level would overwrite their placement) and `latest` shows the learner's newest attempt:
  its own status, each section's band so far, the written parts alone as a provisional level while Speaking
  awaits marks, the final level once scored, and whether Speaking was skipped. `LevelCheckRecorder` runs when
  the attempt is scored (`ExamSittingScored`, full) and in the sweep: each section's percentage of points
  becomes a band through `LevelBandQuery` (certificate-less `score_conversions` rows, see `exam`), and
  `helper.LevelCombiner` combines them as a weighted mean on A1 = 1 .. C2 = 6, rounded down, with **fixed
  weights: vocabulary 40, listening 30, speaking 30**; without a Speaking section marked (skipped, or none on the
  paper) the written weights are scaled up. The level goes to the learner profile through
  `user.api.PlacementRecorder.recordLevelCheck` keyed by the attempt id, and, when the learner's active roadmap's
  current stage has a `LEVEL_CHECK` milestone not yet passed and the attempt began at or after the stage opened
  (`RoadmapProgression.openedAt`, as for a mock), `RoadmapProgression.recordLevelCheck` records level and
  attempt on the milestone and settles it. A sitting counts once: the profile ignores a measurement it has
  already taken or an older one, and the milestone refuses an attempt it already holds or one that passed a
  milestone of the roadmap. `assessment.api.SpeakingLevelReader` is no longer used here.
- **IELTS mock milestones:** milestones point at exam papers for every certificate (`exam_id`). An IELTS
  roadmap's mocks are published `MOCK` papers with all four sections, passed on the overall band
  (`converted_score` of the latest scored full attempt since the stage opened; D-IELTS-6, D-EXAM-1 step 5a),
  so the plan writer is never offered a Listening + Reading-only IELTS paper. `roadmap_milestones.full_test_id`
  and `result_full_test_sitting_id` are no longer mapped (a step 7 migration drops them); a row that still has
  only `full_test_id` is ignored by progression and replaced by the next replan.
- **Writing/Speaking items (D-EXAM-1 step 5d):** a roadmap item of kind `EXAM_PART` is one part of a published IELTS
  `MOCK` paper (`contentId` = `section_parts.id`, `skill` WRITING or SPEAKING, title = paper title + " - " + part
  title); the paper is derived by join (`ContentCatalogQuery.examIdsOfParts`) and returned as `examId` on the roadmap
  item and on `RoadmapTodayReader.TodayItem`, never stored. `ContentCatalogQuery.candidates` offers such parts, the
  ones holding a `WRITTEN_RESPONSE` or `SPOKEN_RESPONSE` question, only when the roadmap's certificate is IELTS (a
  roadmap has one only for a learner with the certificate purpose, the rule `DailyPathQuery.productiveTasks` applies);
  a level-goal or TOEIC roadmap is offered no Writing or Speaking. Parts are not filtered by the stage's levels.
  `assessment_tasks` are no longer offered. `RoadmapPlanValidator` accepts `EXAM_PART` and refuses `ASSESSMENT_TASK`
  in a new plan. An `EXAM_PART` item is 100% once a `PRACTICE` attempt of the learner covers the part
  (`exam_attempt_parts`) and that attempt's `attempt_section_results` row for the part's skill is `SUBMITTED` (the
  daily path's rule), else 0. The daily path turns it into a WRITING/SPEAKING node with `targetId` = exam id and
  `partId` = part id, so it is the same node as the suggestion of that part (listed once). `roadmap_items.content_kind`
  (V116) allows `EXAM_PART` and still `ASSESSMENT_TASK`: rows written before step 5d are skipped, not migrated -
  `RoadmapServiceImpl.assemble` and `RoadmapTodayReaderImpl` leave out legacy items (so they are never required,
  never counted in a stage's percent, never listed), `ItemProgressQuery` is never asked about them, the daily path
  maps no node for an unknown kind, and the sweep and milestone logic never read items. Step 7 drops the kind.
- **Cross-module read:** `ContentCatalogQuery` reads published
  `flashcard_sets`, `dictation_lessons`, `quizzes`, `speaking_prompts`, `exams`, `exam_sections`, `section_parts`,
  `question_sets` and `questions`; `LevelBandQuery` reads the certificate-less rows of
  `score_conversions`; `ItemProgressQuery` reads `flashcards`,
  `flashcard_reviews`, `dictation_sentences`, `dictation_attempts`,
  `quiz_attempts`, `speaking_attempts`, and for exam parts `section_parts`, `exam_sections`, `exam_attempt_parts`,
  `exam_attempts` and `attempt_section_results`. Both are
  documented read-only joins; no roadmap code writes those tables.
- **Results without a page view:** `exam` publishes `exam.api.ExamSittingScored`
  (when an attempt reaches SCORED). `RoadmapResultListener` hears it after commit and
  records a level check and moves mock milestones on at once. `RoadmapResultSweeper` (every 10
  minutes, `app.roadmap.sweep.*`) re-offers level-check attempts scored in the last 14 days
  (`ScoredExamAttemptReader.scoredFullSince`) and re-checks active
  roadmaps, catching lost announcements and roadmaps a week behind. Reading the
  roadmap catches mock milestones up too. `exam` does not depend on `roadmap`.
- **Derived, not stored:** item progress is computed from activity on every read.

## `ai`

Owns the durable job queue that every provider call goes through. It owns no
business vocabulary of its own: it knows a job has a type, a target and a payload,
and nothing about what any of those mean.

- **Tables:** `ai_jobs`.
- **Allowance:** every job counts against the requesting learner's daily allowance
  except `ROADMAP_GENERATION`, which has its own per-learner daily limit and `CONTENT_GENERATION`, which
  staff ask for. `ANSWER_GRADING` (marking an exam's Writing and Speaking answers) is counted, but `enqueueAnswerGrading`
  never refuses: `grading` checks `remainingDailyAllowance` under `lockBudget` and routes the answer to a teacher when it
  is spent, since a hand-in cannot be turned away. `remainingDailyAllowance(userId)` is the limit (paid plan aware) less
  the requests counted since the start of the learner's day, zero while the platform ceiling is reached;
  `hasDailyAllowance` is whether it is above zero. The per-minute guard of the tutor counts the same set of jobs.
- **Entry points:** none. Other modules enqueue; nothing outside the worker reads.
- **Public API:** `ai.api.AiJobQueue` exposes enqueue/quota capabilities and
  `ai.api.AiJobHandler` is the handler contract. `AiJob`, `AiJobType`, and
  `AiJobStatus` are internal AI models; they do not cross module boundaries.
- **Dispatch:** the worker maps internal `AiJobType` values to a handler's stable
  job-type string; handlers do not see the internal enum.
- **Latency:** a content-free `AiJobQueued` signal wakes the local worker only
  after commit. Signals are coalesced on the bounded worker executor; completion
  checks for the next job. The scheduled scan still recovers missed signals and
  work from other instances. No provider I/O runs in an enqueue transaction.
- **Retry:** the queue decides whether a failure is worth repeating; the handler
  reports which kind it was. A transient failure is left pending rather than shown
  to the learner as failed.
- **Claiming:** `for update skip locked`, so two workers never take the same row.
- **Daily budget:** owned here, because every provider call passes through this
  table. Each job records who asked (`requested_by_user_id`), and speaking and the
  tutor both ask the queue rather than counting their own work - which is what they
  used to do, each against the full limit, letting a learner spend it twice.
- **Giving up:** when a job ends without a result - a refusal, the last retry, a
  stall reclaimed once too often, or the handler throwing - the worker calls the
  handler's `onGaveUp`, and that is the only place the learner is told. Telling
  them from inside a handler's run covered one of those four and left the other
  three waiting forever.

## `translation`

Owns Vietnamese-to-English translation practice: sets of sentences to translate,
and each learner's graded attempts.

- **Tables:** `translation_sets`, `translation_items`, `translation_attempts`.
- **Entry points:** the learner library, practice and attempt history under
  `/api/translation`, plus the admin authoring API under `/api/admin/translation`.
- **Review workflow:** the same shape as the other authored content, through its
  own status enum. Sentences are replaced wholesale on save, which is safe because
  only a never-published set is editable.
- **Grading:** a `TRANSLATION_ASSESSMENT` job through `ai`, counted against the
  shared daily allowance. `TranslationRubric` validates the model's four part
  scores and computes the total and verdict itself. The reference translation is
  returned only once the attempt is no longer waiting.
- **Account data:** `AccountServiceImpl` includes `translation_attempts` in the
  personal export (declared read-only); attempts cascade with the user row.

## `speaking`

Owns pronunciation practice: what there is to say, the recording of someone saying
it, and what the assessment made of it.

- **Tables:** `speaking_prompts`, `speaking_attempts`, `speaking_attempt_words`.
- **Entry points:** the learner catalogue and attempt lifecycle, plus the admin
  authoring API.
- **Authoring contract:** `/prompts/authoring` and `/prompts/{id}/authoring`
  replace the old create-prompt HTTP endpoint.
- **Review workflow:** the same shape used by flashcard, quiz, and dictation,
  through its own status enum. Persistence types do not cross module boundaries,
  so the review columns are repeated here rather than borrowed.
- **Files:** recordings go from the browser straight to object storage through a
  presigned PUT bound to the declared size; nothing streams through the API.
- **AI:** enqueues through `ai`. It never calls a provider itself.

## `assessment`

> **Đã lên kế hoạch, chưa có trong code:** [D-EXAM-1](decisions.md) - module này được thay bởi `grading`; đề viết/nói chuyển sang `exam`.

Owns rubric-based productive practice for free Writing and Speaking responses.
Pronunciation read-aloud tasks remain in `speaking`; they measure a different
exercise and retain their existing percentage scores.

- **Tables:** `assessment_tasks`, `assessment_attempts`, `assessment_reviews`,
  `speaking_level_conversions`, `assessment_assignments`.
- **Level checks:** a `LEVEL_CHECK` task (Speaking only) is the spoken part of the
  roadmap's level check and stays out of the learner catalogue.
  `assessment.api.SpeakingLevelReader` turns a graded answer's four-criterion mean
  into a CEFR band using the conversion in force when it was graded. Since D-EXAM-1 step 5b the roadmap's level
  check is an exam attempt and nothing calls this reader or reads these tasks for it; step 7 removes both.
- **Task 1 charts:** a Writing Task 1 may carry a chart (`image_object_key`, V084) in
  the learning bucket, uploaded by its author while it is editable. `helper.TaskImages`
  checks the bytes, stores it, and signs a fresh URL whenever a task is shown; a
  snapshot keeps the key only. The figures the grader reads stay in `rubric_notes`.
- **Full test:** `assessment.api.AssessmentBandReader` gives the exam module's IELTS
  full test an answer's band (the four-criterion mean), when it was submitted, and a
  task's skill, type, certificate and whether it is published. Plain values only.
- **Roles:** staff author their own tasks. Admin can assign a waiting/failed submission
  to another Staff/Admin reviewer with an expected submission version and audit reason.
  The assigned reviewer has exclusive Staff grading access; an unassigned submission
  falls back to its task author. Nobody may grade their own submission. Queue lists,
  workload counts and detail/grade authorization use the same rule. Read-only submission,
  task and review-history access takes no write lock; assignment/grading writes still do.
  Administrators approve, reject or archive tasks and may correct a completed grade. Learners only read
  published tasks and their own drafts, submissions and reports.
- **Reporting:** `AssessmentQueueQuery` performs a declared read-only join to
  `users.display_name` for the authorized back-office search. Batched display-name
  lookup otherwise uses `user.api.UserDirectory`; no assessment code writes user rows.
- **Snapshots:** an attempt stores its task and rubric reference at creation;
  sample answers are hidden until completion. Published tasks cannot be edited.
- **Drafts:** Writing uses optimistic version checks, server persistence and a
  browser recovery copy. Submitted evidence cannot be edited.
- **Audio:** private recordings use size-bound upload tickets and are copied to
  an immutable submission key before grading; an old PUT ticket cannot replace
  the recording used for assessment.
- **AI:** `PRODUCTIVE_ASSESSMENT` jobs use the existing `ai` queue and provider
  boundary. Writing requests structured LLM feedback. Speaking adds transcript
  and acoustic evidence from Azure. All four rubric scores are validated; the
  server calculates the mean and labels the result an estimated practice score.
- **Recovery:** grading revision fences discard old results. A failed callback
  only changes an attempt when its current job actually failed. When automatic
  grading is disabled, submitted work goes directly to the human review queue.
- **Review:** human grading and administrator corrections save an audit row,
  including the previous report and the reviewer note.

## `grading`

> **Đã làm một phần (bước 2 của [D-EXAM-1](decisions.md)):** dữ liệu, luật, hợp đồng `grading.api`, job chấm AI, phân công người chấm, việc chấm của giáo viên và hàng đợi giáo viên (`/api/admin/gradings`, xem dưới). Chưa có tìm kiếm/khối lượng việc; `assessment` vẫn chạy việc chấm hiện tại và chưa gọi sang đây; `exam` gọi `request` khi nộp section Writing/Speaking và nhận kết quả qua `AnswerGraded` và `current`.

Chạy chấm bài Writing/Speaking: AI và hàng đợi giáo viên. Xem [D-EXAM-1](decisions.md).

- **Subdomain:** core, cùng `exam` (xem phần "Phân loại" của D-EXAM-1).
- **Owns writes to:** `answer_gradings` (mỗi lần chấm, chấm lại, admin sửa là một dòng),
  `answer_review_assignments` (mỗi lần giao là một dòng; đổi người thì dòng cũ kết thúc và được
  giữ lại).
- **Reads from:** không đọc bảng của module khác; đề đến qua bản chụp trong yêu cầu chấm.
- **Talks to:** `exam` gọi `grading.api.AnswerGrader` để yêu cầu chấm (`request`) và đọc lần
  chấm mới nhất của nhiều câu trong một lần gọi (`current`); `grading` phát
  `grading.api.AnswerGraded(answerId)` sau khi commit. Sự kiện không bền: `exam` hỏi lại bằng
  `current`. `grading` không phụ thuộc `exam`.
- **Chấm AI:** `request` xếp một job `ANSWER_GRADING` vào hàng đợi `ai` trong cùng transaction khi chấm tự động bật cho
  kỹ năng đó (`app.ai.enabled` và `app.assessment.automatic-writing|speaking`, giữ nguyên cờ cũ) **và** người học còn
  hạn mức AI hằng ngày; tắt hoặc hết hạn mức thì dòng chấm vào thẳng `NEEDS_REVIEW`, không gọi AI. Job `ANSWER_GRADING`
  tính vào hạn mức chung (`ai` đếm nó như mọi job khác); `request` khóa ngân sách của người học (`lockBudget`) rồi hỏi
  `hasDailyAllowance` trước khi xếp job, nên nộp section (kể cả job quét) không bao giờ bị từ chối vì hạn mức.
  `AnswerGrader.canAfford(userId, skill, n)` là phép đọc cho `exam` (không giữ chỗ): đúng khi kỹ năng do người chấm
  (chấm tự động tắt) hoặc hạn mức còn lại không ít hơn `n`; `exam` dùng nó để chặn mở section.
  `worker.AnswerGradingHandler` là bản chuyển từ `ProductiveAssessmentHandler`: Writing gửi văn bản cho LLM; Speaking
  tải file WAV theo khóa trong yêu cầu từ bucket `app.storage.speaking-bucket`, lấy bằng chứng âm học rồi mới gọi LLM.
  Kết quả đi qua `AnswerGradingService.recordResult`; job bỏ cuộc thì `fail` chuyển dòng chấm sang `NEEDS_REVIEW` để
  giáo viên chấm (an toàn khi gọi lặp); mã lỗi chỉ còn ở `ai_jobs`.
- **Lịch sử chấm:** một dòng `answer_gradings` đã có kết quả thì không sửa. Admin sửa điểm là
  dòng mới có `revision` kế tiếp. Trạng thái `QUEUED`, `NEEDS_REVIEW`, `COMPLETED`, `FAILED`
  (chuyển trạng thái ghi ở Javadoc của `AnswerGrading`); `FAILED` không còn được vào vì AI bỏ cuộc thì sang
  `NEEDS_REVIEW`, chỉ còn lại cho dòng đã lưu từ trước.
- **Điểm:** bốn tiêu chí theo rubric của kỹ năng; điểm tổng do server tính (trung bình, làm
  tròn nửa band) và gắn nhãn điểm luyện ước tính (`helper.GradingRubric`).
- **Ai được chấm:** lần chấm `NEEDS_REVIEW` do người được giao chấm; chưa ai được giao thì tác
  giả đề bài (`prompt_author_id`, `grading.api.AnswerGrader.Request.promptAuthorId`, có thể
  trống) chấm; đã giao người khác thì tác giả mất quyền đó. Admin chấm được mọi bài. Không ai
  chấm bài của chính mình. Admin giao người (cần `expectedRevision` và lý do), chỉ giao được lần
  chấm `NEEDS_REVIEW` hoặc `FAILED`, và chỉ cho staff/admin. Lần chấm `FAILED` phải được gửi cho
  người chấm (`sendToReview`) trước khi chấm. Chấm xong thì phân công kết thúc. Luật này nằm ở
  `AnswerGradingServiceImpl` vì cần vai trò và phân công; hàng đợi sẽ dùng lại đúng luật đó.
- **Bảng `answer_review_assignments` (V112):** `testing` đã tạo bảng này ở V108 với dạng khác (`released_at`, khóa ngoại
  `NOT NULL` không có `ON DELETE`); V112 đổi nó về dạng của ta: `ended_at`, `reviewer_id`/`assigned_by` được null và
  `ON DELETE SET NULL` (xóa tài khoản staff không xóa lịch sử chấm), CHECK `ended_at >= created_at`, một phân công đang
  hiệu lực trên mỗi lần chấm. Hai chỉ mục của V108 được giữ cho hàng đợi giáo viên: phân công đang hiệu lực theo người chấm
  (`idx_answer_review_assignments_reviewer`) và `idx_answer_gradings_queue(status, created_at, id)`.
- **Hàng đợi giáo viên (đã làm lại trên `grading`, thay bản SQL thô của `testing`):** `controller.GradingReviewController`
  (`/api/admin/gradings`, STAFF hoặc ADMIN, đúng hợp đồng web/mobile) gọi `GradingReviewService`; lỗi trả phản hồi chuẩn có `code`.
  - `GET /reviewers` (`UserDirectory.backOfficeUsers`), `GET ?status=&page=&size=` (mặc định `NEEDS_REVIEW`, `size` mặc định 20
    và kẹp 1-100, status lạ là `GRADING_STATUS_INVALID`), `GET /{id}` (`GRADING_NOT_FOUND`, `GRADING_NOT_ASSIGNED`),
    `POST /{id}/assign`, `POST /{id}/review`, `POST /{id}/correct` (chỉ ADMIN, staff nhận `GRADE_CORRECTION_FORBIDDEN`).
    Ghi đi qua `AnswerGradingService` (`assignReviewer`, `markByReviewer`, `correct`); `id` là id dòng chấm, `revision` trong
    thân phải đúng revision của dòng đó và là revision mới nhất của câu (`GRADE_CHANGED`).
  - **Đọc:** `query.GradingReviewQuery` là câu truy vấn chỉ đọc duy nhất cho danh sách và chi tiết, chỉ đọc bảng của
    `grading`: chỉ revision mới nhất của mỗi câu (`not exists` revision lớn hơn), người đang giữ bài lấy bằng `left join` phân công
    đang hiệu lực, sắp theo `created_at, id`. Link tải ghi âm (presign 10 phút, bucket `app.storage.speaking-bucket`) chỉ
    ký cho các dòng của trang, sau khi đọc xong, ngoài transaction.
  - **Ai thấy gì:** admin thấy tất cả. Người khác không bao giờ thấy bài của chính mình; ngoài ra thấy bài mình đang giữ, bài
    mình đã chấm, và bài `NEEDS_REVIEW` chưa ai giữ mà mình là tác giả đề bài (cùng luật với `markByReviewer`: tác giả là người chấm
    mặc định, mất quyền khi đã giao người khác). Bài chưa ai giữ và không rõ tác giả chỉ admin thấy và giao. Luật này có hai bản
    cùng nội dung, SQL ở `GradingReviewQuery` và `AnswerGradingServiceImpl.inQueueOf`; sửa cùng lúc.
  - Không có cờ `app.grading.automatic-enabled`.
- **DB bảo đảm:** một câu chỉ có một lần chấm đang chờ; `revision` duy nhất trên mỗi câu; một
  lần chấm chỉ có một phân công đang hiệu lực; điểm trong 0-9 theo nửa band; người chấm không
  phải người nộp bài.
- **Why:** "chấm" theo tiêu chí bằng AI hoặc giáo viên có vòng đời riêng (chờ, lỗi, chấm
  lại, sửa điểm, phân công), khác hẳn chấm so đáp án của `exam`; đề và bài làm vẫn là của
  bài thi.
- **Revisit if:** `grading` cần đọc dữ liệu của `exam` ngoài bản chụp đề.

## `tutor`

Owns the AI tutor conversation.

- **Tables:** `tutor_conversations`, `tutor_messages`, `tutor_requests`,
  `tutor_reply_versions`, `tutor_resources`, `tutor_reports`, `tutor_audit`,
  `tutor_recordings`, `tutor_deleted_requests`, `tutor_policy`, and `tutor_memories`.
- **Entry points:** `/api/tutor`, every route scoped to the caller; `/api/admin/tutor`
  for assigned report review and approved learning materials. Staff never receive
  an unfiltered learner conversation list.
- **Conversation lists:** `/api/tutor/history` is the paged, searchable contract for
  active and archived threads. The old unpaged `GET /api/tutor/conversations` has been removed;
  detail and message routes under `/conversations/{id}` remain.
- **Asking is synchronous, answering is not:** the question is stored and queued,
  and the screen polls the turn it created. A question is written before anything
  is asked of a provider, so a provider outage never loses what the learner typed.
- **Quota:** asks `ai` whether the learner has allowance left, and says no in its
  own words if not. It does not count its own work: the budget is shared with
  speaking, and only the queue sees both.
- **AI:** enqueues through `ai`. It never calls a provider itself.
- **Delivery:** durable account/request UUID receipts, revision and stream-epoch
  fences, immutable original answers with attached review corrections, and short
  database transactions. Explicitly edited questions create a new conversation.
- **Learning context:** reads minimal level/goal data through `user.api` and a
  selected SCORED quiz question through `quiz.api.SubmittedQuizContextReader`,
  completed Writing/Speaking through `assessment.api.SubmittedAssessmentContextReader`,
  and a scored exam question through `exam.api.SubmittedExamContextReader`.
  Each owner checks caller ownership and completion before exposing review data.
  Exam context includes bounded related passage/instructions, not private media URLs;
  productive context never exposes hidden criterion scores or reviewer-private fields.
  Profile and document text stay in untrusted context, never system instructions.
- **Knowledge:** Staff author/submit, Admin publish/withdraw; only published
  resource versions are retrieved. Historical citations retain their version.
- **Voice:** bounded private immutable WAV uploads; transcription uses the shared
  queue. A transcript never becomes a question without learner confirmation.
  Recordings expire after 24 hours. Cleanup and deletion intents run independently
  of the AI provider flag and never make provider calls.
- **Data:** owner-scoped paged JSON export; deleting Tutor data scrubs job content
  through the AI API, erases reports/revisions, and queues file cleanup. Non-content
  delivery tombstones last 30 days; daily allowance metadata is not refunded.
- **Memory:** learner-requested summaries use ordinary receipt/quota/worker delivery,
  bounded batches, versioned cursors and an epoch. Unverified notes stay in user
  context. Clear/review corrections fence late writes through a conversation memory
  advisory lock; correction races do not resurrect stale notes. Summaries are
  excluded from ordinary history input to avoid recursive compression.
- **Operations:** Admin metrics expose queue/end-to-end p95, terminal error codes
  and known/missing token usage without returning raw prompts or answers.
- **Release:** see `tutor-release-runbook.md`; memory, streaming and voice default off.

## `generation`

GenerationArtifacts commits the one paper draft and the assemble checkpoint in one short
database transaction under a generation-request row lock. The finish step likewise commits
the paper's review submission and its checkpoint together. A repeated job observes the
advanced checkpoint and creates nothing. Job completion and terminal
failure callbacks check both step and attempt; a late callback cannot fail newer work.
Provider calls and media uploads remain outside those transactions.

Owns AI content generation requests: an ADMIN or STAFF member presses "generate",
the server writes a whole set with a model, and the result lands as a draft in the
module that owns that content. Today the only kind is `IELTS_FULL_TEST`; the name is
general because TOEIC papers, flashcards or quizzes are the next likely kinds.

- **Subdomain:** supporting. It speeds up authoring; the product wins on the content
  and the review behind it, which stay where they are.
- **Owns writes to:** `generation_requests` - who asked, the kind, an optional
  author's brief (free text, at most 1000 characters, steering topics, difficulty and
  style), status, the step running and its attempt count, the components written so
  far, the id of the paper it produced and the failure reason. The `task_ids` and
  `full_test_id` columns are no longer mapped or written (D-EXAM-1 step 4b); a migration
  drops them later.
- **Owns no content:** the paper stays in `exam`. It is one four-section paper (Listening,
  Reading, Writing, Speaking) built by `ai_service/app/generation/ielts/build.py`, the same
  builder the offline pipeline uses. Generation creates it through `exam.api.GeneratedPaperWriter`
  as a draft authored by the requester, attaches the chart and audio, sends it for review,
  and keeps only its id. It no longer calls `assessment` or creates a full test. Nothing it
  makes reaches learners without an administrator approving it.
- **Requests made before step 4b:** a request persisted at `chart` or later holds a Listening
  and Reading draft and five task drafts. It cannot take the chart (the paper has no Writing
  Task 1), so it fails at the chart step with `GENERATED_PAPER_NO_TASK_1` and is not retried;
  one past the chart step fails at `finish`, where the review rules refuse a paper without
  Writing and Speaking. Neither crashes the worker; start a new request instead.
- **Entity with rules:** `GenerationRequest` - status only moves forward (`QUEUED ->
  RUNNING -> COMPLETED | FAILED`); a step is tried at most three times, then the whole
  request fails with its reason. Version column: the worker and the requester can
  touch one row.
- **Resume:** a `FAILED` request can be picked up again at the step it stopped at
  (`POST /api/admin/generation/requests/{id}/resume`, the button "Chạy tiếp từ bước lỗi"),
  at most three times (`resume_count`). The components, drafts and assembly already made are
  kept, so the model is not asked again for parts it wrote; the step's attempts restart from
  zero and its job key carries `:resume-<n>` so the queue makes a new job instead of handing
  back the failed one. It runs as the requester, so their limits apply: one in progress, and the
  resumed request counts against today's limit, whenever it was made (`started_at`, V102;
  `GENERATION_DAILY_LIMIT`).
- **Rules across rows (service, under a per-user lock):** at most three requests a day
  per user by default (`app.generation.daily-limit`, `GENERATION_DAILY_LIMIT`), counting
  queued, running and completed ones on the day each started (`started_at`: made, or
  last resumed) - a failed request does not count (decided 2026-11-07, accepting that
  repeated failures have no cost ceiling); one request in progress per user at a time.
- **Talks to:** `ai` by enqueueing one job per step (`CONTENT_GENERATION`, outside the
  learners' daily allowance); `exam` through its module API taking an explicit author id,
  because the worker has no signed-in user; `ai_service` over the internal HTTP contract.
- **Steps:** plan topics -> each Listening part, Reading passage, Writing Task 1,
  Task 2 and Speaking test (a rule failure retries that step with the problems fed
  back) -> assemble (the four-section paper as one draft) -> chart (draw, upload and
  attach to Task 1's question set) -> record each Listening part -> finish (submit the
  paper for review). One step per job keeps every job under the worker's run limit.
- **Prompts and rules:** live once in `ai_service` (moved from
  `data_pipeline/ielts`); the offline command-line generator reuses them. The model is
  configured on its own (`AI_SERVICE_GENERATION_*`), apart from grading and the tutor.
  The author's brief is added to every prompt; the structural rules still apply, so a
  brief cannot produce a paper without its 40 + 40 marks and question types.
- **Difficulty:** each part is written to a stated level, rising through the paper
  (Listening Part 1 at B1-B2 up to Part 4 at C1-C2; Reading Passage 1 at upper B2 up to
  Passage 3 at C1-C2), and the rules reject what makes a paper easier than the real one,
  checked by string matching against the text rather than by the model's word for it:
  every question quotes the `evidence` that settles it; a correct option, a statement
  or the notes beside a gap may not repeat the text word for word; a recording runs
  550-1100 words, answers its questions in order, and four questions in ten carry a
  `trap` - the tempting wrong words, quoted from the recording. Evidence and trap
  become each question's explanation, shown after marking. Recordings are made at the
  voice's own speed. The level of a question stays a prior (`EASY`/`MEDIUM`/`HARD` by
  part) until candidates' answers measure it.
- **Why:** a generation run has its own lifecycle and language (request, step,
  attempt, brief) that is neither a paper's nor a task's, and more kinds of generated
  content are expected.
- **Revisit if:** generation stays IELTS-only for long (fold it into `exam`), or failed
  runs start costing real money (add a ceiling on failed requests).
- **Left open:** cancelling a running request; regenerating one part of a finished
  set (resuming covers only a failed request, from the step it stopped at); similarity checks
  between passages of different sets.

## `friendship`

Implemented: friend requests, friendships, blocks and the learner search, behind
`/api/friends`. Owns who is connected to whom among learners.

- **Subdomain:** supporting. It keeps learners coming back; the product wins on
  practice and AI feedback, not on the social graph.
- **Owns writes to:** `friendships` (`id`, `requester_id`, `addressee_id`, `status`
  `PENDING` or `ACCEPTED`, the request/accept times) and `user_blocks` (`blocker_id`,
  `blocked_id`). Declining, cancelling and unfriending delete the row; no request
  history is kept. Columns are named for the roles rather than for a sorting trick.
- **Who:** learners only. Staff and Admin neither send nor receive requests, checked
  through `PublicProfileReader.isLearner` (a role of exactly `LEARNER`), not
  `UserDirectory.isBackOfficeUser`. Sending, accepting, blocking and searching require the
  caller and target to be current learners. Pending and accepted connections are suspended
  while either account is Staff/Admin: lists, badges, counts and `FriendshipReader.areFriends`
  all exclude them. The rows remain available for export and reactivate if both accounts
  become learners again. Withdrawing, unfriending and unblocking remain allowed after a
  role change, so either owner can still remove a retained connection by id. The
  relationship and friend-count reads never refuse on role: they answer `NOT_APPLICABLE`
  or a count, so a wall can always ask.
- **Entities with rules:** `Friendship` - nobody befriends themselves, only the
  addressee accepts, only a pending request can be accepted. A request from B while
  A's request to B is pending accepts it rather than creating a second row. Blocks are
  plain rows; their rule spans both tables and lives in the service: blocking deletes
  the pair's friendship or pending request, and no request is created or accepted
  while a block exists either way.
- **Concurrency:** a unique index on
  `(least(requester_id, addressee_id), greatest(requester_id, addressee_id))` makes a
  second row for one pair impossible, whichever side asked.
  Every write for a pair (request, accept, block, unfriend) takes a transaction
  advisory lock on the pair, so a block cannot race an accept.
  Sending, accepting and blocking first take shared role locks through `user` in id order,
  before the pair lock; role updates take an incompatible user-row write lock. Acceptance
  rechecks both people after obtaining those locks, including a requester's later promotion.
- **Talks to:** `user` via `user.api.PublicProfileReader` (name and picture for a whole
  page of people in one call, whether an id is a learner, and the learner search by
  display name - never by email) and `UserDirectory` (the caller's id). Publishes
  `friendship.api.FriendshipReader` - are two learners friends, who are a learner's
  friends, is either blocked, which ids has a learner blocked or been blocked by - for
  `chat`, `blog` and `flashcard` (sets shared with selected friends). It depends on
  none of them.
- **Erasure:** both tables cascade from `users`.
- **Read path:** repository only. Active list/count/relationship queries make a declared
  read-only join to `users.role` for both participants; only `user` writes those roles.
  Account export's declared read of friendship tables includes caller-involved rows and
  caller-owned blocks, including suspended relationships. The search itself runs in `user`, behind
  `PublicProfileReader`, because it reads `users`.
- **Entry points:** `/api/friends` (friends, requests, search, relationships, and
  `/users/{userId}/count` for a learner's friend count) and `/api/friends/blocks`.
- **Relationship as seen by a viewer:** `NONE`, `FRIENDS`, `REQUEST_SENT`,
  `REQUEST_RECEIVED`, `BLOCKED_BY_ME`, `UNAVAILABLE` (the other side blocked the viewer;
  the reason is never stated), `SELF`, and `NOT_APPLICABLE` (viewer or target is not a
  learner, so no friend actions apply).
- **Visibility:** anyone may read how many active friends a learner has; only the owner
  reads the list itself. A friend-count read is refused as not found when either account
  blocked the other. Private lists and badge totals contain only current learner pairs.
- **Wall (a screen, not a module):** each account's page is composed in the BFF. The
  relationship (`friendship`) is asked first; when it says `UNAVAILABLE` or
  `BLOCKED_BY_ME` the wall is unavailable and nothing else is fetched. Otherwise the
  public profile (`user`), the friend count (`friendship`) and posts by author (`blog`)
  are fetched in parallel, each as its own nullable field. Staff and Admin have walls
  with posts, no friend actions and no friend count. The posts themselves are already
  withheld by `blog`, so the only thing the BFF rule hides on its own is the public
  name and picture.
- **Why:** request, accept and block are a different vocabulary and lifecycle from a
  conversation's, and `blog` needs blocks without needing chat.
- **Revisit if:** group chat or following without friendship arrives, or blocks need a
  reason and a report trail.

## `chat`

Implemented: one-to-one conversations between friends - open a conversation, send text
and/or one image, history by `seq`, read marks, recall, the conversation list with unread
counts - over REST behind `/api/chat`, and a receive-only WebSocket at `/ws/chat` that pushes
new messages, recalls, read marks and typing. Owns one-to-one conversations between friends.

- **Subdomain:** supporting.
- **Owns writes to:** `chat_conversations` (`id`, `direct_key`, `last_seq`,
  `last_message_at`); `chat_participants` (`conversation_id`, `user_id`,
  `last_read_seq`, `joined_at`); `chat_messages` (`id`, `seq` within the
  conversation, `sender_id`, `client_id`, text, an optional image object key,
  `recalled_at`, `sent_at`); `chat_image_uploads` (`id`, `conversation_id`, `uploader_id`,
  `object_key`, `content_type`, `content_length`, `created_at`: an image a participant was
  given an upload URL for and has not yet attached to a message - sending consumes the row,
  and without it a learner could upload any number of images that are never sent and no job
  could find them); `chat_socket_tickets` (`token_hash`, `user_id`, `expires_at`,
  `used_at`, `created_at`: the single-use tickets a browser opens the socket with; only the
  SHA-256 of a ticket is stored). A conversation holds no user columns: who is in it, and
  how far each has read, are participant rows. Sending moves the sender's own read mark, so
  unread is `last_seq - last_read_seq` without counting rows.
- **One conversation per pair:** `direct_key` is `"<smaller uuid>:<larger uuid>"`,
  unique, so two friends opening a chat at the same moment get one conversation. It
  is the only place the pair is sorted.
- **Entities with rules:** `ChatConversation` hands out the next `seq`.
  `ChatMessage` - text (at most 4000 characters), one image, or both, never empty; only
  the sender recalls it, once; a recalled message loses its text and image and shows as
  recalled; no editing. `ChatParticipant` is plain: the read mark has no setter and is
  written only by `greatest(...)` in `ChatParticipantRepository.advanceReadMark`, which
  keeps it from moving backwards or past `last_seq` even when two tabs write at once.
  `ChatImageUpload` is a plain row.
- **Who may send:** the two must be friends with no block either way, asked through
  `FriendshipReader` on every send and never cached, so unfriending or blocking stops
  the next message. History stays readable after unfriending.
- **Concurrency:** a send takes the conversation row `FOR UPDATE`
  (`@Lock(PESSIMISTIC_WRITE)`) and `ChatConversation.nextSeq` increments `last_seq` in
  the entity; the lock is held to commit, so `seq` order is commit order. This replaces
  the single `UPDATE ... RETURNING` the first design named: the guarantee is the same,
  but the rule now lives in the entity and is tested without a database. Unique
  `(conversation_id, seq)` backs it. Unique `(sender_id, client_id)` makes a retried
  send return the first message (checked before and again under the lock). The read mark
  is written with `greatest(...)`. A recall takes the message row `FOR UPDATE`, so two
  recalls at once take turns and the second is refused as already recalled. Two friends
  opening a chat at once meet in `insert ... on conflict (direct_key) do nothing`.
- **Delivery:** sending, reading, recalling and history are REST through the
  existing proxy and BFF. Receiving is a receive-only WebSocket at `/ws/chat`, straight
  to Spring. The HTTP layer lets the handshake through (`permitAll` - the only route
  opened for it) and `ChatSocketHandshakeInterceptor` decides who the socket belongs to.
  The web asks the proxy (`POST /api/chat/socket-tickets`) for a ticket - random, stored
  hashed, valid 30 seconds, single use, redeemed by one conditional `UPDATE` so it works on
  any instance; mobile may send `Authorization: Bearer` instead. Neither is a 401. The
  handshake checks `Origin` against `app.cors.allowed-origins` (a 403). The only client
  frame is `{conversationId, active}` for typing, which is relayed to the other person
  while the two are still friends and never stored; any other frame, broken or unknown, is
  dropped without closing the socket. Pushes happen after commit (`AFTER_COMMIT`
  listeners; a failure is logged and never fails the request that committed): a new
  message, a recall and a read mark go to the other person and to the actor's own other
  sockets, to participants only. Sockets are held in memory - five per person at most, the
  oldest closed with a policy violation past that - each behind a decorator that
  serialises sends, with a ping every 25 seconds so an idle chat is not cut by a proxy.
  After every (re)connect the client catches up over REST: the
  conversation list carries each conversation's `last_seq`, and an open conversation
  fetches messages after its own `seq`. There is deliberately no single cursor across
  conversations: an id or sequence is handed out before commit, so a later one can
  commit first and a reconnect would skip the earlier message. Within one
  conversation `seq` is safe, because the `last_seq` row lock is held to commit.
- **Images:** presigned PUT through the shared storage client into the private `chat`
  bucket (`app.storage.chat-bucket`), bound to the declared type (JPEG, PNG, WebP) and
  size (at most 5 MB), keyed `conversations/{conversationId}/{uploadId}.{ext}`; read
  through short-lived presigned GETs issued only to the two participants. Object-key
  meaning stays in `chat`. Sending names the upload id: the object's existence is checked
  with a HEAD outside any transaction, then the upload row is consumed in the write
  transaction. Recalling deletes the object after commit. A cleanup job
  (`app.chat.cleanup-enabled`, hourly) removes uploads nobody sent within a day, with
  their objects, conversations nobody is in, and socket tickets that expired long ago; every removal is a conditional delete
  (the conversation delete re-checks that nobody is in it and says which it removed), and
  only the sweep whose delete took effect removes the objects, so it is safe on several
  instances. A sweep that fails is logged and does not stop the others.
- **Erasure:** messages stay and show as from a deleted user: `sender_id` is set to
  null and the erased learner's participant row cascades. A direct conversation left
  with one participant shows the other side as a deleted user; one left with none is
  cleaned up. Images the erased learner sent stay with their messages. An upload URL
  issued but never used goes with the account (its row cascades); if the file had already
  been PUT it stays in the bucket as a stray. The privacy policy has to say so.
- **Moderation:** none in this version. No reporting; a learner protects themselves by
  blocking, and staff never read private messages.
- **Talks to:** `friendship` via `FriendshipReader`; `user` via `UserDirectory` and
  `PublicProfileReader` (the other person's name and picture for a whole page of
  conversations in one call).
- **Entry points:** `/api/chat` - `conversations` (list, open, one, `messages` history and
  send, `read`, `image-uploads`), `messages/{id}/recall`, `unread-count` (conversations
  with something unread, not a message count) and `POST /api/chat/socket-tickets`; and the
  WebSocket `/ws/chat`.
- **Read path:** repository for everything but the conversation list; the list (last
  message, unread, newest first, only conversations that have a message) is
  `chat/query` because it is one join across three tables.
- **Why WebSocket, receive-only:** web and BFF run as Vercel functions - 60 seconds at
  most, no WebSocket - and the browser never holds the token (HttpOnly session
  cookie). SSE through them would keep two functions running for every learner with
  the app open and cannot carry typing cheaply. Sends stay on REST so a dropped socket
  never loses a message, and validation, errors and rate limits stay the existing ones.
- **Where the web listens:** the socket is opened only on the chat screens. Everywhere
  else the header shows a new-message indicator fed by `GET /api/chat/unread-count`,
  asked again on navigation, on returning to the tab and about once a minute - so a
  learner who is not chatting holds no connection to the backend.
- **Revisit if:** group chat (participant rows already allow it; `direct_key` becomes
  nullable for groups), presence, or send latency starts to matter (send over the
  socket too); abuse in chat is reported (a report flow that shows staff only the
  reported message); the backend runs more than one instance (see Still open).

## `blog`

Implemented: posts with Markdown, images and tags, flat comments, likes, saved posts, recommendations
and the post list, behind `/api/blog`; reports of posts and comments (`/api/blog/.../reports`) and their
moderation by Staff and Admin (`/api/admin/blog`). Owns knowledge-sharing posts, their comments, likes,
saves, reports and moderation.

- **Subdomain:** supporting.
- **Owns writes to:** `blog_posts` (title, Markdown body, author, status, version),
  `blog_post_tags`, `blog_post_images`, `blog_comments`, `blog_post_likes`, `blog_post_saves`, `blog_reports`
  (a reader's report of a post or a comment) and `blog_moderation_actions` (the append-only history
  of what moderators did). Comments are flat - no replies. A report and an action name their
  target by `(target_type, target_id)` with no foreign key, because the target is a post or a
  comment and its author may delete it.
- **Who:** every signed-in account posts, comments, likes and saves; nothing is readable
  without signing in (no route under `/api/blog` is public). Staff and Admin moderate through
  `/api/admin/blog`, a separate controller in this module - never content they wrote themselves.
- **Publishing:** a post is visible as soon as it is posted; moderation follows
  reports. Moderators hide (reversible) or remove (permanent) a post or comment, or
  dismiss its reports, always with a reason, recorded in `blog_moderation_actions`: all four
  actions are recorded, a dismissal included. Only moderation sets `HIDDEN` or `REMOVED`.
- **What an author sees:** their own posts and comments in every status, with the
  status shown, so a hidden or removed post is found in their own list rather than
  only by its link. Everyone else sees published posts and visible comments. In the API this
  is `GET /api/blog/posts?authorId=<the caller>`: the one list that includes every status
  (the query decides it from `authorId == viewer`, so no other filter combination can reach
  hidden posts), and the comment list returns the caller's own hidden or removed comments
  with their `status`. A hidden or removed post is opened only by its author, and then
  `canEdit` and `canInteract` are false.
- **One read rule:** a post that does not exist, is hidden from the caller, or is by someone
  the caller has a block with is the same `BLOG_POST_NOT_FOUND`, so neither moderation state
  nor a block is revealed. It applies to reading, editing, deleting (someone else's post the caller
  cannot read is `BLOG_POST_NOT_FOUND`, not a refusal that would show it exists), listing and writing
  comments, editing a comment and liking; unliking, deleting one's own post and deleting one's own
  comment are allowed in every status (an unlike of a post the caller cannot read reports a like count
  of 0). Saving follows the like: it needs a readable, published post, and an unsave is allowed in every
  status. One package-private collaborator, `BlogReadRule`, answers the question for every service.
- **Tags:** skill, level and certificate, as blog's own enums - never `exam`'s or
  `user`'s - used for filtering (a filter that is given must match; tags combine with AND).
  Attaching a specific exam or deck is not in this version.
- **Entities with rules:** `BlogPost` - only the author edits or deletes it; a hidden
  or removed post cannot be edited by its author or commented on; title 1-200 characters,
  body 1-20 000, at most 8 tags. `BlogComment` - the same author rule, 1-2000 characters, no
  edit once hidden or removed. `BlogTag` is an immutable embeddable checked against the
  kind's own enum. `BlogPost` and `BlogComment` also own the moves of moderation: hide (only
  from published or visible), restore (only from hidden - a removed one stays removed) and remove
  (from anything but removed), anything else `BLOG_MODERATION_INVALID_TRANSITION`; a post's move
  sets `updated_at` and never `edited_at`, which is the author's. `BlogReport` - one open report
  per reporter and target, closed once (resolved or dismissed); after it is closed the same
  reader may report that content again, because an edit can make dismissed content a problem
  later; the note is at most 500 characters. `BlogModerationAction` - recorded, never changed;
  the reason is 1-500 characters. Likes, saves and tags are plain rows; images are plain rows whose
  `post_id` is written only by a conditional update.
- **Blocks:** posts and comments by anyone blocked either way are left out of a
  learner's lists, and neither side can comment on, like or open the other's posts, via
  `FriendshipReader`. Blocking is learner-only, so for Staff and Admin the blocked set is
  normally empty. A block never hides a person's own posts from their own list. A post whose
  author is erased (null) is nobody's to hide and stays in every list, whatever blocks the viewer has.
- **Concurrency:** `@Version` on `blog_posts`, so an author's edit cannot silently
  undo a moderator's hide: the editor sends back the version it opened and a post that has
  changed since is refused as `BLOG_POST_STALE`; Hibernate's check on the write turns two saves that
  both passed it into `CONCURRENT_UPDATE`. A moderator's action locks the post or comment row
  (`select ... for update`) and reads it fresh, so two moderators acting at once are serialised
  and the second is told the content is already hidden. A comment has no version and Hibernate
  writes every column of a row it updates, so the author's side of a comment takes the same lock:
  an edit and a delete read the comment through `findByIdForUpdate` as their first and only read.
  An edit after a hide reads `HIDDEN` and is refused (`BLOG_COMMENT_NOT_EDITABLE`), a hide after
  an edit hides the text as edited, and a delete waits for an action in progress and then removes
  the row - an edit can never write `VISIBLE` back over a hide. A post is protected against an
  author's edit by `@Version` and the moderator's lock together (a post changed since the editor
  opened it is `BLOG_POST_STALE` or `CONCURRENT_UPDATE`); the author's delete reads it with the
  lock too, so it waits for a hide in progress and removes the post as it then is, where the
  version check alone would have failed it. Writing a comment or a like while a post is being hidden
  is a benign race and is not serialised. Like and save primary key `(post_id, user_id)` with
  an `on conflict do nothing` insert. Like and comment counts are counted for each page of posts,
  not stored: erasure removes likes by cascade, and a stored counter would drift. Unique
  `(reporter_id, target_type, target_id)` among open reports only (a partial unique index),
  filed with `on conflict ... where status = 'OPEN' do nothing`, so reporting twice is one report.
- **Saved posts:** a reader's private shelf, `blog_post_saves (post_id, user_id, created_at)`, rows
  made like likes (`insertIfAbsent`, primary key `(post_id, user_id)`, index `(user_id, created_at desc)`),
  cascading from the post and from the account. `PUT` and `DELETE /api/blog/posts/{id}/save` answer
  `{ saved }`; saving is rate limited (60 a minute), needs a post the caller may read
  (`BlogReadRule`) and `ensureOpenForInteraction`, and unsaving needs only that the post exists.
  `GET /api/blog/saved-posts` lists the caller's saves, latest save first, with the same summary as the
  post list: a post hidden or removed since, or by someone the caller now has a block with, is left out
  and comes back if that is undone (the save is not removed). Every summary carries `savedByMe`, and a
  saved post is never recommended. Saves are the caller's alone: no count, no list of who saved a post.
  They are not part of the account export (see Still open); they go with the account by cascade.
- **Recommendations:** `GET /api/blog/recommendations?limit=3` (3 by default, at most 10) answers
  `[{ post, reason: { kind, matchedTags } }]`, the best first, the same for the same data - nothing is
  rotated or drawn. The reader's declared learning is read through `user.api.LearnerGoalReader` as
  strings and mapped to blog's own enums in `helper/BlogRecommendationScore` (a value blog has no tag
  for, such as `PRONUNCIATION`, is dropped). A post is considered when it is published, readable by the
  caller, not theirs, neither saved nor liked by them and posted in the last 90 days (at most the 500 newest are
  weighed). Points: the target certificate +3, any target skill +2 (once), the current level +2 or the
  level next to it +1; a post without a level tag neither gains nor loses for level. A post needs 2
  points; of equal points the more liked comes first, then the newer. `matchedTags` are the post's tags
  that equal what the reader declared (the neighbouring level scores but is not named). When fewer
  posts reach the threshold than were asked for - or the caller declared nothing blog can use, which
  is the case for Staff and Admin - the rest of the list is filled, without repeating a post, first
  with the eligible posts most liked in the last 7 days (counted by `blog_post_likes.created_at`, index
  `idx_blog_post_likes_created`, V103; a post with no like that week does not qualify), kind
  `POPULAR_THIS_WEEK`, then with the newest eligible posts of any age, kind `LATEST`; both carry no
  matched tags. The list is short of the limit only when no eligible post is left. `BlogRecommendationScore` is pure and has its own test;
  `BlogRecommendationServiceImpl` takes a `Clock` so the 90 and 7 day windows can be tested.
- **Images:** the Markdown refers to an image as `blog-image:<id>`, never by URL, so the
  `blog` bucket stays private, a link that expires cannot break a saved post, and moving the
  storage domain changes no data. The read API returns the body as written plus
  `images: [{id, url}]` with presigned GETs (`app.storage.blog-image-url-ttl`, 3 hours) and the
  page swaps each reference for its URL. An upload is a presigned PUT
  (`POST /api/blog/images`, bound to the declared type - JPEG, PNG, WebP - and size - at most
  5 MB - and valid 10 minutes) into `app.storage.blog-bucket`, keyed `posts/{uploaderId}/{imageId}.{ext}`;
  the row is written with `post_id` null. At most 10 images per post. Saving a post names
  its images in the text: each must exist, be the caller's and be unattached or already this
  post's; the object's existence is checked with a HEAD outside any transaction; and the write
  attaches them with a conditional update whose row count must equal the number it expected, so a
  post is never saved pointing at an image it did not get (another post took it, or the sweep
  removed it) - that rolls the write back. An image taken out of the text on edit is deleted
  (row, then object after commit). Deleting a post removes its image rows by cascade but not their
  objects, so every path that deletes a post reads the keys first and deletes the objects after
  the commit. A cleanup job (`app.blog.cleanup-enabled`, hourly) removes images no post took
  within a day, with their objects, by conditional delete.
- **Excerpt:** the list reads the first 1200 characters of each body and `BlogMarkdown.excerpt`
  makes a plain-text excerpt of at most 200 characters (the ellipsis counts) at a word boundary.
  Text that ends inside an image or a link never reaches the excerpt, so no truncated
  `blog-image:` fragment leaks.
- **Erasure:** posts and comments stay and show as by a deleted user (`author_id`
  set to null) - confirmed by the product owner on 2026-11-16, the same choice as
  chat; likes and saves cascade; images stay with their post (an upload nobody used keeps a null
  `uploader_id` and is swept after a day); the erased user's reports are deleted by cascade,
  while the moderation history stays (an action then points at no report). `moderator_id` and
  `resolved_by_user_id` are `on delete restrict`: Staff accounts are removed by an Admin and cannot
  erase themselves (`AccountServiceImpl` refuses), so they never block a learner's erasure. The
  privacy policy has to say so.
- **Reports and moderation:** a reader reports a post they can read (published) or a visible
  comment on one, with a reason and an optional note, at most 10 an hour; never their own, and
  reporting again while their report is open returns that report (`200`, a new one is `201`).
  The queue is grouped by content: a post reported by five people is one row, with the number of
  open reports and their reasons, oldest first or most reported first. An action applies to the
  content and closes every open report of it at once with one `update`: hide and remove resolve
  them, dismiss dismisses them and leaves the content alone, restore leaves them. Every action
  records the most recent open report it closed. A moderator never acts on content they wrote -
  `BLOG_MODERATION_OWN_CONTENT`, checked before anything is locked or written, for all four
  actions - and another moderator does. Content its author deleted after it was reported stays in
  the queue as `DELETED` until someone dismisses it. The author of a hidden or removed post is
  given the reason of the last hide or removal as `moderationNote` on the post (no one else
  is: Staff read content through the admin routes, which show every status).
- **Talks to:** `friendship` via `FriendshipReader` (the blocked set for a list, whether two
  accounts are blocked for one post); `user` via `UserDirectory` (the caller's id),
  `PublicProfileReader` (name and picture for a whole page of authors in one call) and
  `LearnerGoalReader` (the declared level, certificate and skills, for recommendations).
- **Entry points:** `/api/blog` - `posts` (list, create, one, edit, delete), `posts/{id}/like`,
  `posts/{id}/save`, `saved-posts`, `recommendations`,
  `posts/{id}/comments`, `comments/{id}`, `images`, `tags`, and the reports
  `posts/{id}/reports` and `comments/{id}/reports`. `/api/admin/blog` (Staff and Admin, in
  `AdminBlogModerationController`) - `queue`, `targets/{post|comment}/{id}` (the content in any
  status with every report and the history), `targets/{post|comment}/{id}/actions` and `actions`
  (what moderators did).
- **Read path:** the post list - optional tag, title, author and sort filters with paging -
  lives in `blog/query/BlogPostListQuery`, read-only, `JdbcClient`, every value bound and no empty
  collection ever given to `in`; the same query reads the saved list and the rows of the posts
  chosen for recommendations, so every list shares one summary row (`BlogPostSummaries` turns rows into
  summaries for all of them, one call for the tags and one for the profiles of a page). The posts
  that may be recommended, and the popular ones, come from `blog/query/BlogRecommendationQuery` on the same
  terms; the moderation queue (open reports grouped by content, then the
  start of each post and comment in one query each) lives in `blog/query/BlogModerationQueueQuery`
  on the same terms; everything else is repository. The comment list is a repository
  query that always passes at least one id to `not in`.
- **Why:** posts, comments and moderation have their own lifecycle and reviewers;
  nothing here shares tables or vocabulary with the learning modules.
- **Revisit if:** learners need search beyond tags and title, attaching learning
  content, pre-moderation for new accounts, or folders for saved posts. Sorting by likes is slow - it
  counts the likes of every matching post on each call: store a reconciled counter or a
  statistics table. The same holds for the recommendations: the candidates' like counts and the
  week's likes are counted on each call, and up to 500 candidates are weighed in memory. Weighting
  in the skill the learner scored lowest in a recent level check is a possible next step and is
  not built. The comment count on a post card counts every visible comment whatever the
  viewer has blocked, so a block can leave it a little high; make it per viewer only if that is
  noticed.

## `shared` and `config`

These are technical packages, not business modules, and own no business tables.

- `shared/error` owns the common error response and HTTP exception translation.
- `shared/security` exposes authenticated token information without owning user
  roles or profile data.
- `shared/storage` provides generic object-storage operations without business key
  conventions.
- `shared/page` and `shared/logging` contain transport-level infrastructure.
- `config` wires security, OpenAPI, storage clients, and the chat WebSocket registration.

Business enums, business DTOs, authorization decisions, and table writes do not
belong in `shared`.

## AI boundary

`ai_service/` is a stateless FastAPI adapter for LLM, embedding, and speech
providers. It owns provider credentials and provider-specific HTTP contracts. It
does not own public APIs, users, business rules, or database tables.

Migration `V023__create_ai_jobs_table.sql` created `ai_jobs`, and the `ai` module
above now owns it. Speech assessment and tutor replies both ride that queue;
neither module calls a provider directly, and no module outside `ai` writes the
table.

Provider parsing and failure handling have automated coverage. Real-provider
acceptance requires separately configured credentials and is not implied by those
tests. Productive practice supports a human review path when automatic grading is
disabled; see `productive-assessment-walkthrough.md` for setup and role workflows.

Frontend and mobile clients must call the Spring API, never FastAPI directly.

## Data pipeline boundary

`data_pipeline/` is an offline authoring and validation toolchain, not a runtime
Spring module. It owns generators, schemas, validators, local output, and QA reports.
Runtime ingestion must go through an explicitly owned backend use case; the pipeline
does not become a second writer to application tables. The flashcard module owns
`POST /api/admin/flashcards/import`; dictation owns
`POST /api/admin/dictation/import`. Each offers a dry run first, because the check
has to be visible before anything is saved, and each writes only into a draft -
generated content is not reviewed content, and an import that could reach a
published set would be a way around the review workflow. The cross-feature command
line adapter lives in `tooling.pipeline` and calls those service contracts; it owns
no business table.

The importers read the generator's schema files directly in their tests. The two sides
live in one repository and otherwise never meet until someone uploads a file; the
flashcard importer was once written against a guessed shape, and its own tests agreed
with it because both came from the same guess.

## Adding ownership

Before introducing a table or module:

1. Confirm that an existing module does not already own the capability.
2. Name exactly one writer for every new table.
3. Record cross-module reads and IDs here.
4. Add schema changes through a new Flyway migration. Never edit one that has run:
   Flyway stores a checksum, and a rewritten migration stops every environment that
   already applied it from starting. `V010`/`V012` were rewritten in place once,
   while both tables were still empty everywhere - that is the only condition under
   which it is survivable, and it forced a full schema drop and re-migrate in every
   environment. Check `flyway_schema_history`, not the migrations folder, for what
   has actually run.
5. Keep runtime provider integration behind the AI boundary described above.

## Still open

Carried from the longer version of this file. Entries it held that described the
`ai` module as removed, `ai_jobs` as unowned, or quiz tables as undesigned are
gone rather than kept: all three describe a state that no longer exists.

- **Unstructured DOCX exam import.** Prepared Excel/CSV folders now have an explicit
  table/media contract and row-level checks in the web importer. DOCX conversion
  remains separate from that structured import workflow.
- **AI-generated exam questions.** The `ai` module that would carry them exists
  now, so this is a handler and a prompt rather than a module.
- **AI grading** of anything the objective answer key cannot mark.
  `grading_criteria`, `attempt_answer_criterion_scores` and
  `exam_sections.is_scored_by_criteria` are exam-owned and unused by the current
  flow.
- **`@Version` columns** on `LearnerProfile` and `ExamAttempt`. The design calls
  for them; neither a migration nor an entity has one.
- **`spring.servlet.multipart.max-file-size`** is 12MB, raised for exam listening
  audio. Speaking no longer needs it raised further - recordings go straight to
  object storage through a presigned PUT and never pass through this application -
  but a 4-skills paper authored through the admin API still would.
- **`TargetSkill` against `questions.skill_type`**, where a value exists on only
  one side. The mapping lives in `user`; the enum is never shared across modules.
- **Unknown values in `user_target_skills.skill`** once the foreign key is gone:
  ignore on read, or a cleanup migration. Decide when a value is actually removed.
- **Snapshotting `skill_type` into `attempt_answers`** - not done. The
  recommendation is consumed during onboarding, so later reclassification is
  harmless today. Revisit when per-skill progress over time has to keep its
  meaning.
- **Chat across instances.** A push reaches only sockets on the instance that
  committed the message. Before the backend runs two instances, chat needs Postgres
  `LISTEN/NOTIFY` (or equivalent) between them. `LISTEN` holds a dedicated connection,
  which the session-mode pooler allows and transaction mode does not.
- **Chat socket sends run on shared threads.** A push runs on the request thread that
  committed the change and a ping on Boot's single scheduler thread; a half-open socket
  can block either for Tomcat's blocking-send timeout. Move push and ping to a dedicated
  executor (or lower the timeout) before chat traffic grows.
- **Notifications** for friend requests, new messages while offline, comments on
  one's posts, and what moderators decided about a blog report or a post (the author finds
  the reason on the post, the reporter is not told). No module owns notifications yet; decide
  when the first one is built.
- **Account export** covers `friendship`; `chat` and `blog` are not exported yet - which includes
  `blog_post_saves`, the one table a reader owns there that nobody else can see. When blog is added to
  the export, saves belong in it (`user_id = :u`).
- **Privacy policy text** for erasure: chat messages, their images, blog posts and
  comments stay after an account is erased, shown as by a deleted user. Decided; the
  policy page still has to state it.

## `support`

Owns technical support tickets, screenshots, staff responses and their lifecycle.
- **Account lifecycle:** the account export reads only the caller's tickets; account erasure reads screenshot keys for cleanup after commit and deletes rows through the reporter FK cascade.
- **Table:** `support_tickets`; reporter and handler are user UUIDs, with no cross-module JPA relationships.
- **Entry points:** `/api/support/tickets` creates and lists only the caller's tickets. `/api/admin/support/tickets` lists and updates tickets for Staff/Admin. Updates require the expected version.
- **Files:** private `englow3-support` bucket (`app.storage.support-bucket`); uploads go to `incoming/<user>/<image>`, accepted images are copied to immutable ticket keys and validated before persistence. Signed read URLs last ten minutes. Configure a one-day lifecycle for `incoming/` and allow application-origin PUT CORS. Never make the bucket public.
