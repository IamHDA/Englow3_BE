package com.englow3.exam.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.shared.time.StudyCalendar;
import com.englow3.exam.helper.DraftAnswers;
import com.englow3.exam.api.ExamSittingScored;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection.Question;
import com.englow3.exam.dto.result.ExamAttemptResult.OptionReviewResult;
import com.englow3.exam.dto.result.ExamAttemptResult.QuestionReviewResult;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptAnswerOption;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ScoreConversion;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.AttemptOwnership;
import com.englow3.exam.helper.BandConversion;
import com.englow3.exam.helper.QuestionNumbering;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.helper.ToeicScoring;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamOutlineQuery;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.PlacementRecorder;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.ObjectMapper;

/** Handing in a whole (unsectioned) attempt, scoring it, and reading its result. */
@Service
public class ExamAttemptScoringService {

    private final ExamRepository examRepo;
    private final ExamAttemptRepository attemptRepo;
    private final AttemptAnswerRepository answerRepo;
    private final AttemptAnswerOptionRepository answerOptionRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamAttemptDraftRepository draftRepo;
    private final ScoreConversionRepository conversionRepo;
    private final ExamGradingQuery gradingQuery;
    private final ExamOutlineQuery outlineQuery;
    private final UserDirectory userDirectory;
    private final PlacementRecorder placementRecorder;
    private final ApplicationEventPublisher events;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final StudyCalendar calendar;
    private final Duration fullAttemptGrace;

    public ExamAttemptScoringService(ExamRepository examRepo, ExamAttemptRepository attemptRepo,
            AttemptAnswerRepository answerRepo, AttemptAnswerOptionRepository answerOptionRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamAttemptDraftRepository draftRepo,
            ScoreConversionRepository conversionRepo, ExamGradingQuery gradingQuery, ExamOutlineQuery outlineQuery,
            UserDirectory userDirectory, PlacementRecorder placementRecorder, ApplicationEventPublisher events,
            ObjectMapper mapper, Clock clock, StudyCalendar calendar,
            @Value("${app.exam.full-attempt-grace}") Duration fullAttemptGrace) {
        this.examRepo = examRepo;
        this.attemptRepo = attemptRepo;
        this.answerRepo = answerRepo;
        this.answerOptionRepo = answerOptionRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.draftRepo = draftRepo;
        this.conversionRepo = conversionRepo;
        this.gradingQuery = gradingQuery;
        this.outlineQuery = outlineQuery;
        this.userDirectory = userDirectory;
        this.placementRecorder = placementRecorder;
        this.events = events;
        this.mapper = mapper;
        this.clock = clock;
        this.calendar = calendar;
        this.fullAttemptGrace = fullAttemptGrace;
    }

    @Transactional
    public ExamAttemptResult result(UUID attemptId) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        if (attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS && attempt.getDeadlineAt() == null
                && attempt.isPastHandIn(clock.instant())) {
            return scoreAttempt(attempt, storedAnswers(attemptId), attempt.getExpiresAt());
        }
        return scoredResult(attempt);
    }

    @Transactional
    public ExamAttemptResult submit(SubmitExamAttemptCommand command) {
        // ------------- [1]. Lock the attempt; a sectioned one is handed in per section -------------
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(command.attemptId()),
                command.attemptId());
        if (attempt.getDeadlineAt() != null) {
            throw new ConflictException("ATTEMPT_SUBMITTED_PER_SECTION",
                    "An attempt with a submission window is handed in section by section, not as a whole");
        }
        // ------------- [2]. Already scored: return the result again -------------
        Instant now = clock.instant();
        if (attempt.getStatus() == ExamAttemptStatus.SCORED) {
            return scoredResult(attempt);
        }
        if (attempt.getStatus() != ExamAttemptStatus.IN_PROGRESS) {
            throw new ConflictException("ATTEMPT_ALREADY_FINALIZED", "This exam attempt has already been finalized");
        }
        // ------------- [3]. Late or abandoned attempts score their saved draft, others what was sent -------------
        if (attempt.isPastHandIn(now)) {
            return scoreAttempt(attempt, storedAnswers(attempt.getId()), attempt.getExpiresAt());
        }
        if (attempt.isAbandoned(now, fullAttemptGrace)) {
            return scoreAttempt(attempt, storedAnswers(attempt.getId()), attempt.lastSeen());
        }
        // A hand-in within the grace counts as made when the clock ran out.
        Instant handedInAt = now.isBefore(attempt.getExpiresAt()) ? now : attempt.getExpiresAt();
        return scoreAttempt(attempt, command.answers(), handedInAt);
    }

    @Transactional
    public void finalizeAbandoned(UUID id) {
        finalizeAbandonedLocked(id, clock.instant());
    }

    @Transactional
    public void finalizeExpired(UUID id) {
        var candidate = attemptRepo.findByIdForUpdate(id);
        if (candidate.isEmpty()) {
            return;
        }
        var attempt = candidate.get();
        if (attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS && attempt.getDeadlineAt() == null
                && attempt.isPastHandIn(clock.instant())) {
            scoreAttempt(attempt, storedAnswers(id), attempt.getExpiresAt());
        }
    }

    /** Scores an attempt left abandoned past its grace period, as of when it was last seen; else does nothing. */
    public void finalizeAbandonedLocked(UUID id, Instant now) {
        var candidate = attemptRepo.findByIdForUpdate(id);
        if (candidate.isEmpty() || !candidate.get().isAbandoned(now, fullAttemptGrace)) {
            return;
        }
        ExamAttempt attempt = candidate.get();
        scoreAttempt(attempt, storedAnswers(id), attempt.lastSeen());
    }

    /** Grades the answers, scores the attempt and announces it; runs in the caller's transaction. */
    public ExamAttemptResult scoreAttempt(ExamAttempt attempt, List<SubmittedAnswer> submittedAnswers, Instant now) {
        // ------------- [1]. Validate and grade the answers -------------
        List<GradingQuestion> questions = gradingQuery.load(attempt);
        Map<UUID, GradingQuestion> questionById = questions.stream().collect(
                Collectors.toMap(GradingQuestion::id, Function.identity(), (left, right) -> left, LinkedHashMap::new));
        SubmissionGrader.validate(submittedAnswers, questionById);

        SubmissionGrader.Graded graded = SubmissionGrader.grade(attempt.getId(), submittedAnswers, questionById, now);
        List<AttemptAnswer> storedAnswers = graded.answers();
        List<AttemptAnswerOption> storedOptions = graded.options();

        // ------------- [2]. Save them and score the attempt with per-section results -------------
        answerRepo.saveAll(storedAnswers);
        answerOptionRepo.saveAll(storedOptions);
        attempt.score(graded.rawScore(), graded.correctCount(), now);
        Exam exam = examRepo.findById(attempt.getExamId()).orElseThrow(() -> examNotFound(attempt.getExamId()));
        List<AttemptSectionResult> sections = sectionResults(exam, attempt, questions, storedAnswers, now);
        sectionResultRepo.saveAll(sections);
        if (exam.getCertificateType() == CertificateType.TOEIC && !attempt.isPractice()) {
            ToeicScoring.total(sections).ifPresent(attempt::recordConvertedScore);
        }
        // ------------- [3]. Tell other modules, and record a placement result -------------
        events.publishEvent(new ExamSittingScored(attempt.getId(), attempt.getUserId(), attempt.getExamId(),
                !attempt.isPractice()));

        if (exam.getExamType() == ExamType.PLACEMENT && !attempt.isPractice()) {
            placementRecorder.record(attempt.getUserId(), attempt.getId(), attempt.getScorePercentage(),
                    attempt.getStartedAt());
        }

        // ------------- [4]. Return the score with the review -------------
        return named(ExamAttemptResult.scored(attempt,
                buildReview(exam, attempt, questions, storedAnswers, storedOptions), sectionScores(sections)));
    }

    private List<AttemptSectionResult> sectionResults(Exam exam, ExamAttempt attempt, List<GradingQuestion> questions,
            List<AttemptAnswer> answers, Instant now) {
        // ------------- [1]. Answers by question, questions by section, conversion tables in force -------------
        Map<UUID, AttemptAnswer> answerByQuestion = answers.stream()
                .collect(Collectors.toMap(AttemptAnswer::getQuestionId, Function.identity()));
        Map<SectionType, List<GradingQuestion>> bySection = questions.stream()
                .collect(Collectors.groupingBy(GradingQuestion::sectionType, LinkedHashMap::new, Collectors.toList()));
        List<ScoreConversion> conversions = exam.getCertificateType() == null || attempt.isPractice() ? List.of()
                : conversionRepo.findByCertificateType(exam.getCertificateType());
        LocalDate scoredOn = calendar.dayOf(now);
        List<AttemptSectionResult> results = new ArrayList<>();
        // ------------- [2]. Per section: add up points, then convert to a band where the paper allows -------------
        bySection.forEach((sectionType, sectionQuestions) -> {
            BigDecimal max = BigDecimal.ZERO;
            BigDecimal raw = BigDecimal.ZERO;
            int correct = 0;
            for (GradingQuestion question : sectionQuestions) {
                max = max.add(question.maxRawScore());
                AttemptAnswer answer = answerByQuestion.get(question.id());
                if (answer != null) {
                    raw = raw.add(answer.getAwardedRawScore());
                    correct += answer.isCorrect() ? 1 : 0;
                }
            }
            boolean toeic = exam.getCertificateType() == CertificateType.TOEIC;
            boolean toeicShape = !toeic
                    || sectionQuestions.stream().allMatch(q -> q.questionType() == QuestionType.SINGLE_CHOICE);
            BigDecimal band = toeicShape ? BandConversion.convert(conversions, exam.getCertificateVariant(),
                    sectionType, toeic ? BigDecimal.valueOf(correct) : raw,
                    toeic ? BigDecimal.valueOf(sectionQuestions.size()) : max, scoredOn).orElse(null) : null;
            results.add(AttemptSectionResult.of(attempt.getId(), sectionType, raw, max, band, correct,
                    sectionQuestions.size(), now));
        });
        return results;
    }

    private static List<ExamAttemptResult.SectionScore> sectionScores(List<AttemptSectionResult> sections) {
        return sections.stream().map(ExamAttemptResult.SectionScore::of).toList();
    }

    private ExamAttemptResult scoredResult(ExamAttempt attempt) {
        // ------------- [1]. Only a scored attempt has a result -------------
        UUID attemptId = attempt.getId();
        if (attempt.getStatus() != ExamAttemptStatus.SCORED) {
            throw new ConflictException("ATTEMPT_RESULT_NOT_READY", "This exam attempt has not been scored yet");
        }
        // ------------- [2]. Load the answers, chosen options, paper and section scores -------------
        List<AttemptAnswer> answers = answerRepo.findByExamAttemptId(attemptId);
        List<UUID> answerIds = answers.stream().map(AttemptAnswer::getId).toList();
        List<AttemptAnswerOption> selectedOptions = answerIds.isEmpty() ? List.of()
                : answerOptionRepo.findByAttemptAnswerIdIn(answerIds);
        Exam exam = examRepo.findById(attempt.getExamId()).orElseThrow(() -> examNotFound(attempt.getExamId()));
        List<ExamAttemptResult.SectionScore> sections = sectionScores(sectionResultRepo.findByExamAttemptId(attemptId))
                .stream().sorted(Comparator.comparing(ExamAttemptResult.SectionScore::sectionType)).toList();
        // ------------- [3]. Build the reviewed result -------------
        return named(ExamAttemptResult.scored(attempt,
                buildReview(exam, attempt, gradingQuery.load(attempt), answers, selectedOptions), sections));
    }

    private List<QuestionReviewResult> buildReview(Exam exam, ExamAttempt attempt, List<GradingQuestion> questions,
            List<AttemptAnswer> answers, List<AttemptAnswerOption> selectedOptions) {
        // ------------- [1]. Question numbers from the whole paper, chosen options by question -------------
        // A full attempt's questions already are the whole paper; only a practice, which holds its parts alone, reads
        // the paper again to be numbered as the learner saw it. Each load costs several queries.
        List<GradingQuestion> wholePaper = attempt.isPractice() && !questions.isEmpty()
                ? gradingQuery.load(exam.getId())
                : questions;
        Map<UUID, QuestionNumbering.Numbers> numbers = QuestionNumbering.forPaper(wholePaper,
                exam.getCertificateType() == CertificateType.IELTS);
        Map<UUID, AttemptAnswer> answerByQuestion = answers.stream()
                .collect(Collectors.toMap(AttemptAnswer::getQuestionId, Function.identity()));
        Map<UUID, List<UUID>> optionsByAnswer = new HashMap<>();
        if (!answers.isEmpty()) {
            Map<UUID, UUID> answerQuestionIds = answers.stream()
                    .collect(Collectors.toMap(AttemptAnswer::getId, AttemptAnswer::getQuestionId));
            for (AttemptAnswerOption option : selectedOptions) {
                UUID answerId = option.getAttemptAnswerId();
                optionsByAnswer.computeIfAbsent(answerQuestionIds.get(answerId), ignored -> new ArrayList<>())
                        .add(option.chosenId());
            }
        }

        // ------------- [2]. One review entry per question -------------
        return questions.stream().map(question -> {
            AttemptAnswer answer = answerByQuestion.get(question.id());
            List<UUID> correctIds = question.options().stream().filter(option -> option.correct())
                    .map(option -> option.id()).toList();
            List<OptionReviewResult> options = question.options().stream()
                    .map(option -> new OptionReviewResult(option.id(), option.correct(), option.explanation()))
                    .toList();
            QuestionNumbering.Numbers number = numbers.getOrDefault(question.id(), new QuestionNumbering.Numbers(0, 0));
            return new QuestionReviewResult(question.id(), optionsByAnswer.getOrDefault(question.id(), List.of()),
                    correctIds, answer != null && answer.isCorrect(),
                    answer == null ? BigDecimal.ZERO : answer.getAwardedRawScore(), question.explanation(), options,
                    answer == null ? null : answer.getTextAnswer(),
                    question.acceptedAnswers().stream().map(ExamGradingQuery.GradingAcceptedAnswer::text).toList(),
                    number.from(), number.to());
        }).toList();
    }

    /** The result with the titles of the parts a practice covers. */
    public ExamAttemptResult named(ExamAttemptResult result) {
        if (result.parts().isEmpty()) {
            return result;
        }
        return result.withParts(
                outlineQuery.describe(result.parts().stream().map(ExamAttemptResult.AttemptPart::id).toList()));
    }

    /** The answers of the attempt's saved draft; none when nothing was saved. */
    public List<SubmittedAnswer> storedAnswers(UUID id) {
        return DraftAnswers.read(mapper, draftRepo.findById(id).map(d -> d.getAnswers()).orElse("[]"));
    }

    private ExamAttempt requireOwnedAttempt(Optional<ExamAttempt> candidate, UUID attemptId) {
        return AttemptOwnership.requireOwned(candidate, userDirectory.requireCurrentUserId(), attemptId);
    }

    private static NotFoundException examNotFound(UUID examId) {
        return new NotFoundException("No published exam with id %s".formatted(examId));
    }
}
