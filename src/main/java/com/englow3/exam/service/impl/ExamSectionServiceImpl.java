package com.englow3.exam.service.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.context.ApplicationEventPublisher;
import com.englow3.exam.service.*;
import com.englow3.exam.entity.*;
import com.englow3.exam.repository.*;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.dto.result.SectionSittingResult.*;
import com.englow3.exam.helper.BandConversion;
import com.englow3.exam.helper.IeltsBand;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.*;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;
import com.englow3.user.api.PlacementRecorder;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ExamSectionServiceImpl implements ExamSectionService {
    private final ExamAttemptRepository attemptRepo;
    private final ExamRepository examRepo;
    private final ExamSectionRepository sectionRepo;
    private final AttemptSectionResultRepository resultRepo;
    private final AttemptAnswerRepository answerRepo;
    private final AttemptAnswerOptionRepository optionRepo;
    private final ExamAttemptDraftRepository draftRepo;
    private final ScoreConversionRepository conversionRepo;
    private final ExamGradingQuery questions;
    private final AnswerGrader grader;
    private final UserDirectory users;
    private final PlacementRecorder placement;
    private final Clock clock;
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;
    private final ObjectStorageClient storage;
    @org.springframework.beans.factory.annotation.Value("${app.storage.speaking-bucket:speaking}")
    private String bucket;

    private ExamAttempt locked(UUID id, boolean owned) {
        ExamAttempt a = attemptRepo.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("ATTEMPT_NOT_FOUND", "Attempt not found"));
        if (owned && !a.getUserId().equals(users.requireCurrentUserId()))
            throw new NotFoundException("ATTEMPT_NOT_FOUND", "Attempt not found");
        return a;
    }

    private List<GradingQuestion> questions(ExamAttempt a) {
        return a.isPractice() ? questions.load(a.getExamId(), a.getPartIds()) : questions.load(a.getExamId());
    }

    private List<AttemptSectionResult> initialize(ExamAttempt a) {
        List<AttemptSectionResult> states = resultRepo.findByExamAttemptId(a.getId());
        if (a.getDeadlineAt() == null || !states.isEmpty())
            return states;
        Map<SectionType, List<GradingQuestion>> byType = questions(a).stream()
                .collect(Collectors.groupingBy(GradingQuestion::sectionType, LinkedHashMap::new, Collectors.toList()));
        states = byType.entrySet().stream()
                .map(e -> AttemptSectionResult.notStarted(a.getId(), e.getKey(), e.getValue().stream()
                        .map(GradingQuestion::maxRawScore).reduce(BigDecimal.ZERO, BigDecimal::add),
                        e.getValue().size()))
                .toList();
        return resultRepo.saveAll(states);
    }

    @Transactional
    public void initialize(UUID id) {
        initialize(locked(id, false));
    }

    private static SectionType type(String value) {
        try {
            return SectionType.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("SECTION_INVALID", "Unknown section");
        }
    }

    private AttemptSectionResult state(List<AttemptSectionResult> states, SectionType type) {
        return states.stream().filter(s -> s.getSectionType() == type).findFirst()
                .orElseThrow(() -> new NotFoundException("SECTION_NOT_FOUND", "Section not part of this attempt"));
    }

    private void requireOpen(ExamAttempt a, AttemptSectionResult s) {
        if (a.getStatus() != ExamAttemptStatus.IN_PROGRESS || s.getStatus() != AttemptSectionStatus.IN_PROGRESS)
            throw new ConflictException("SECTION_NOT_OPEN", "This section is not open");
        if (!clock.instant().isBefore(s.getExpiresAt()))
            throw new ConflictException("SECTION_EXPIRED", "This section has expired");
    }

    @Transactional
    public SectionSittingResult inspect(UUID id) {
        ExamAttempt a = locked(id, true);
        if (a.getDeadlineAt() != null)
            settle(a);
        return view(a);
    }

    @Transactional
    public SectionSittingResult open(UUID id, String skill) {
        ExamAttempt a = locked(id, true);
        settle(a);
        var s = state(initialize(a), type(skill));
        if (s.getStatus() == AttemptSectionStatus.IN_PROGRESS)
            return view(a);
        Exam exam = examRepo.findById(a.getExamId()).orElseThrow();
        ExamSection definition = sectionRepo.findByExamIdOrderByOrderNo(exam.getId()).stream()
                .filter(d -> d.getSectionType() == s.getSectionType()).findFirst().orElseThrow();
        int seconds = a.isPractice() && a.getTimeLimitSeconds() != null ? a.getTimeLimitSeconds()
                : definition.getTimeLimitSeconds() == null ? exam.getDurationSeconds()
                        : definition.getTimeLimitSeconds();
        a.openSection(s, seconds, clock.instant());
        return view(a);
    }

    private List<SubmittedAnswer> stored(ExamAttempt a) {
        return draftRepo.findById(a.getId()).map(
                d -> json.readValue(d.getAnswers(), new tools.jackson.core.type.TypeReference<List<SubmittedAnswer>>() {
                })).orElse(List.of());
    }

    private List<GradingQuestion> in(ExamAttempt a, SectionType skill) {
        return questions(a).stream().filter(q -> q.sectionType() == skill).toList();
    }

    private void validate(ExamAttempt a, List<GradingQuestion> qs, List<SubmittedAnswer> submitted) {
        if (submitted == null || submitted.size() > 500)
            throw new BadRequestException("ANSWERS_INVALID", "Too many answers");
        var byId = qs.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        Set<UUID> seen = new HashSet<>();
        for (var value : submitted) {
            var q = byId.get(value.questionId());
            if (q == null || !seen.add(value.questionId()))
                throw new BadRequestException("QUESTION_NOT_IN_SECTION", "Unknown or repeated question");
            boolean written = q.questionType() == QuestionType.WRITTEN_RESPONSE,
                    spoken = q.questionType() == QuestionType.SPOKEN_RESPONSE;
            String text = value.textAnswer();
            if (written || spoken) {
                if (!value.selectedOptionIds().isEmpty() || written && value.audioUploadId() != null
                        || spoken && text != null && !text.isBlank())
                    throw new BadRequestException("ANSWER_SHAPE_INVALID", "Incorrect response shape");
                if (written && text != null && text.length() > 30000)
                    throw new BadRequestException("ANSWER_TOO_LONG", "Writing exceeds 30000 characters");
                if (value.audioUploadId() != null)
                    sealedKey(a, q, value.audioUploadId());
            } else {
                if (value.audioUploadId() != null || text != null && text.length() > 200)
                    throw new BadRequestException("ANSWER_SHAPE_INVALID", "Invalid objective response");
                var allowed = q.options().stream().map(ExamGradingQuery.GradingOption::id).collect(Collectors.toSet());
                var selected = new HashSet<>(value.selectedOptionIds());
                if (selected.size() != value.selectedOptionIds().size() || !allowed.containsAll(selected)
                        || selected.size() > q.key().choiceLimit()
                        || q.questionType() != QuestionType.TEXT_ENTRY && text != null && !text.isBlank()
                        || q.questionType() == QuestionType.TEXT_ENTRY && !selected.isEmpty())
                    throw new BadRequestException("ANSWER_SHAPE_INVALID", "Invalid objective response");
            }
        }
    }

    private String sealedKey(ExamAttempt a, GradingQuestion q, UUID upload) {
        return jdbc.sql(
                "select sealed_object_key from exam_answer_uploads where id=:id and attempt_id=:a and question_id=:q and user_id=:u and sealed_at is not null")
                .param("id", upload).param("a", a.getId()).param("q", q.id()).param("u", a.getUserId())
                .query(String.class).optional().orElseThrow(() -> new BadRequestException("RECORDING_NOT_READY",
                        "Seal the recording before saving or submitting"));
    }

    @Transactional
    public SectionSittingResult save(UUID id, String skill, long revision, List<SubmittedAnswer> values) {
        ExamAttempt a = locked(id, true);
        var s = state(initialize(a), type(skill));
        requireOpen(a, s);
        var qs = in(a, s.getSectionType());
        validate(a, qs, values);
        var ids = qs.stream().map(GradingQuestion::id).collect(Collectors.toSet());
        var merged = new ArrayList<>(stored(a).stream().filter(v -> !ids.contains(v.questionId())).toList());
        merged.addAll(values);
        var draft = draftRepo.findById(id).orElseGet(() -> draftRepo.save(ExamAttemptDraft.empty(id, clock.instant())));
        draft.replace(revision, json.writeValueAsString(merged), clock.instant());
        return view(a);
    }

    @Transactional
    public SectionSittingResult submit(UUID id, String skill, List<SubmittedAnswer> values) {
        ExamAttempt a = locked(id, true);
        var s = state(initialize(a), type(skill));
        if (s.getStatus() == AttemptSectionStatus.SUBMITTED || s.getStatus() == AttemptSectionStatus.SKIPPED) {
            settle(a);
            return view(a);
        }
        if (s.getStatus() != AttemptSectionStatus.IN_PROGRESS)
            throw new ConflictException("SECTION_NOT_OPEN", "Open the section first");
        boolean expired = !clock.instant().isBefore(s.getExpiresAt());
        var qs = in(a, s.getSectionType());
        var accepted = expired
                ? stored(a).stream().filter(v -> qs.stream().anyMatch(q -> q.id().equals(v.questionId()))).toList()
                : values;
        handIn(a, s, qs, accepted, expired ? s.getExpiresAt() : clock.instant());
        settle(a);
        return view(a);
    }

    private String snapshot(GradingQuestion q) {
        return jdbc
                .sql("""
                        select jsonb_build_object('questionId',q.id,'title',p.title,'taskType',coalesce(q.question_category,p.title),
                          'instructions',concat_ws(E'\\n',p.instruction,qs.instruction,q.content),'rubricNotes',q.rubric_notes,
                          'sampleAnswer',q.sample_answer,'minimumWords',q.minimum_words,'imageObjectKey',coalesce(qs.image_object_key,p.image_object_key))::text
                        from questions q join question_sets qs on qs.id=q.question_set_id join section_parts p on p.id=qs.section_part_id where q.id=:id
                        """)
                .param("id", q.id()).query(String.class).single();
    }

    private void handIn(ExamAttempt a, AttemptSectionResult s, List<GradingQuestion> qs, List<SubmittedAnswer> values,
            Instant at) {
        validate(a, qs, values);
        var byId = values.stream().collect(Collectors.toMap(SubmittedAnswer::questionId, Function.identity()));
        for (var q : qs) {
            var v = byId.getOrDefault(q.id(), new SubmittedAnswer(q.id(), List.of()));
            String text = v.textAnswer() == null || v.textAnswer().isBlank() ? null : v.textAnswer();
            boolean productive = q.questionType() == QuestionType.WRITTEN_RESPONSE
                    || q.questionType() == QuestionType.SPOKEN_RESPONSE;
            if (productive && (text != null || v.audioUploadId() != null)) {
                String key = v.audioUploadId() == null ? null : sealedKey(a, q, v.audioUploadId());
                AttemptAnswer answer = answerRepo
                        .save(AttemptAnswer.pending(a.getId(), q.id(), text, key, snapshot(q), at));
                if (v.audioUploadId() != null)
                    jdbc.sql("update exam_answer_uploads set consumed_at=:at where id=:id")
                            .param("at", java.sql.Timestamp.from(at)).param("id", v.audioUploadId()).update();
                grader.request(new AnswerGrader.Request(answer.getId(), a.getUserId(), s.getSectionType().name(),
                        answer.getPromptSnapshot(), text, key));
            } else {
                var grade = productive ? new com.englow3.exam.helper.AnswerKey.Grade(false, BigDecimal.ZERO)
                        : q.key().grade(new HashSet<>(v.selectedOptionIds()), text);
                var answer = answerRepo
                        .save(AttemptAnswer.graded(a.getId(), q.id(), text, grade.correct(), grade.awarded(), at));
                optionRepo.saveAll(v.selectedOptionIds().stream()
                        .map(option -> q.questionType() == QuestionType.MATCHING
                                ? AttemptAnswerOption.selectedFromSet(answer.getId(), option)
                                : AttemptAnswerOption.selected(answer.getId(), option))
                        .toList());
            }
        }
        a.submitSection(s, at);
    }

    @Transactional
    public SectionSittingResult skip(UUID id, String skill) {
        var a = locked(id, true);
        var s = state(initialize(a), type(skill));
        a.skipSection(s, examRepo.findById(a.getExamId()).orElseThrow().getExamType());
        settle(a);
        return view(a);
    }

    private void settle(ExamAttempt a) {
        if (a.getDeadlineAt() == null)
            return;
        var states = initialize(a);
        var qs = questions(a);
        Instant now = clock.instant();
        if (a.getStatus() == ExamAttemptStatus.IN_PROGRESS) {
            for (var s : states)
                if (s.getStatus() == AttemptSectionStatus.IN_PROGRESS && !now.isBefore(s.getExpiresAt())) {
                    var subset = qs.stream().filter(q -> q.sectionType() == s.getSectionType()).toList();
                    var ids = subset.stream().map(GradingQuestion::id).collect(Collectors.toSet());
                    handIn(a, s, subset, stored(a).stream().filter(v -> ids.contains(v.questionId())).toList(),
                            s.getExpiresAt());
                }
        }
        var answers = answerRepo.findByExamAttemptId(a.getId());
        var qById = qs.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        var aById = answers.stream().collect(Collectors.toMap(AttemptAnswer::getId, Function.identity()));
        List<UUID> productive = answers.stream().filter(v -> v.getPromptSnapshot() != null).map(AttemptAnswer::getId)
                .toList();
        for (var grade : grader.current(productive)) {
            var answer = aById.get(grade.answerId());
            if (answer != null && "COMPLETED".equals(grade.status()) && (a.getStatus() == ExamAttemptStatus.SCORED
                    || !grade.gradedAt().isAfter(a.getDeadlineAt().plus(ExamAttempt.GRADING_WINDOW)))) {
                if (answer.applyGrading(grade.revision(), grade.overall(),
                        qById.get(answer.getQuestionId()).maxRawScore(), grade.report(), grade.gradedAt()))
                    writeCriteria(a, answer, grade.report());
            }
        }
        Exam exam = examRepo.findById(a.getExamId()).orElseThrow();
        var conversions = exam.getCertificateType() == null ? List.<ScoreConversion> of()
                : conversionRepo.findByCertificateType(exam.getCertificateType());
        var answerByQuestion = answers.stream()
                .collect(Collectors.toMap(AttemptAnswer::getQuestionId, Function.identity()));
        for (var s : states) {
            if (s.getStatus() != AttemptSectionStatus.SUBMITTED)
                continue;
            var sectionQuestions = qs.stream().filter(q -> q.sectionType() == s.getSectionType()).toList();
            var responses = sectionQuestions.stream().map(q -> answerByQuestion.get(q.id())).filter(Objects::nonNull)
                    .toList();
            boolean pending = responses.stream().anyMatch(v -> v.getGradingStatus() == AnswerGradingStatus.PENDING);
            if (pending) {
                s.recordMarks(null, 0, null);
                continue;
            }
            BigDecimal raw = responses.stream().map(AttemptAnswer::getAwardedRawScore).reduce(BigDecimal.ZERO,
                    BigDecimal::add);
            int correct = (int) responses.stream().filter(AttemptAnswer::isCorrect).count();
            BigDecimal band = null;
            if (!a.isPractice()) {
                if (s.getSectionType() == SectionType.WRITING || s.getSectionType() == SectionType.SPEAKING) {
                    var bands = sectionQuestions.stream().map(q -> answerByQuestion.get(q.id()))
                            .map(v -> v.getGradingReport() == null ? BigDecimal.ZERO
                                    : json.readTree(v.getGradingReport()).path("overall").decimalValue())
                            .toList();
                    band = exam.getCertificateType() == CertificateType.IELTS
                            && s.getSectionType() == SectionType.WRITING && bands.size() == 2
                                    ? IeltsBand.writing(bands.get(0), bands.get(1))
                                    : IeltsBand.mean(bands);
                } else
                    band = BandConversion.convert(conversions, exam.getCertificateVariant(), s.getSectionType(),
                            exam.getCertificateType() == CertificateType.TOEIC ? BigDecimal.valueOf(correct) : raw,
                            exam.getCertificateType() == CertificateType.TOEIC
                                    ? BigDecimal.valueOf(s.getQuestionCount())
                                    : s.getMaxRawScore(),
                            LocalDate.ofInstant(a.getStartedAt(), ZoneOffset.UTC)).orElse(null);
            }
            s.recordMarks(raw, correct, band);
        }
        ExamAttemptStatus before = a.getStatus();
        a.reconcileSectionMarks(states, now);
        if (a.getStatus() == ExamAttemptStatus.SCORED && !a.isPractice()) {
            var bands = states.stream().map(AttemptSectionResult::getConvertedScore).filter(Objects::nonNull).toList();
            if (exam.getCertificateType() == CertificateType.IELTS && states.size() == 4 && bands.size() == 4) {
                var overall = IeltsBand.mean(bands);
                placement.recordIeltsBand(a.getUserId(), a.getId(), IeltsBand.cefr(overall), overall, a.getStartedAt(),
                        true);
            }
            if (exam.getExamType() == ExamType.PLACEMENT)
                placement.record(a.getUserId(), a.getId(), a.getScorePercentage(), a.getStartedAt());
            if (before != ExamAttemptStatus.SCORED)
                events.publishEvent(
                        new com.englow3.exam.api.ExamSittingScored(a.getId(), a.getUserId(), a.getExamId(), true));
        }
        jdbc.sql("update exam_attempts set last_reconciled_at=:at where id=:id")
                .param("at", java.sql.Timestamp.from(now)).param("id", a.getId()).update();
    }

    private void writeCriteria(ExamAttempt a, AttemptAnswer answer, String report) {
        String certificate = examRepo.findById(a.getExamId()).orElseThrow().getCertificateType() == null ? "GENERAL"
                : examRepo.findById(a.getExamId()).orElseThrow().getCertificateType().name();
        String skill = questions(a).stream().filter(q -> q.id().equals(answer.getQuestionId())).findFirst()
                .orElseThrow().sectionType().name();
        for (var c : json.readTree(report).path("criteria")) {
            jdbc.sql(
                    "insert into attempt_answer_criterion_scores(attempt_answer_id,grading_criterion_id,score,comment) select :a,id,:score,:comment from grading_criteria where certificate_type=:certificate and section_type=:skill and criterion_code=:code on conflict(attempt_answer_id,grading_criterion_id) do update set score=excluded.score,comment=excluded.comment")
                    .param("a", answer.getId()).param("score", c.path("score").decimalValue())
                    .param("comment", c.path("feedback").asString()).param("certificate", certificate)
                    .param("skill", skill).param("code", c.path("key").asString()).update();
        }
    }

    private SectionSittingResult view(ExamAttempt a) {
        var exam = examRepo.findById(a.getExamId()).orElseThrow();
        var states = resultRepo.findByExamAttemptId(a.getId());
        var definitions = sectionRepo.findByExamIdOrderByOrderNo(exam.getId());
        var statesByType = states.stream()
                .collect(Collectors.toMap(AttemptSectionResult::getSectionType, Function.identity()));
        var sections = definitions.stream().filter(d -> statesByType.containsKey(d.getSectionType())).map(d -> {
            var s = statesByType.get(d.getSectionType());
            return new SectionState(d.getId(), d.getSectionType().name(), s.getStatus().name(), s.getStartedAt(),
                    s.getExpiresAt(), s.getSubmittedAt(), s.getRawScore(), s.getMaxRawScore(), s.getConvertedScore(),
                    s.getQuestionCount());
        }).toList();
        var draft = draftRepo.findById(a.getId());
        var answers = answerRepo.findByExamAttemptId(a.getId()).stream()
                .map(v -> new AnswerResult(v.getQuestionId(), v.getGradingStatus().name(), v.getTextAnswer(),
                        v.getAudioObjectKey() == null ? null
                                : storage.presignGet(bucket, v.getAudioObjectKey(), Duration.ofMinutes(10)).toString(),
                        v.getGradingReport(), v.getAwardedRawScore()))
                .toList();
        var bands = sections.stream().map(SectionState::band).filter(Objects::nonNull).toList();
        return new SectionSittingResult(a.getId(), exam.getId(), exam.getTitle(), a.getStatus().name(),
                a.getDeadlineAt() != null, a.getDeadlineAt(),
                a.getDeadlineAt() == null ? null : a.getDeadlineAt().plus(ExamAttempt.GRADING_WINDOW),
                draft.map(ExamAttemptDraft::getRevision).orElse(0L), stored(a), sections, answers,
                exam.getCertificateType() != CertificateType.IELTS || bands.isEmpty() ? null : IeltsBand.mean(bands),
                true);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reconcileAnswer(UUID answerId) {
        answerRepo.findById(answerId).ifPresent(v -> settle(locked(v.getExamAttemptId(), false)));
    }

    @Transactional
    public void synchronize(UUID id) {
        settle(locked(id, false));
    }
}
