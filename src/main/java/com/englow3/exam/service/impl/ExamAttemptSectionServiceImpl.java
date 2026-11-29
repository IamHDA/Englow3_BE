package com.englow3.exam.service.impl;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.ScoreConversion;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.BandConversion;
import com.englow3.exam.helper.IeltsBand;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.exam.service.ExamAttemptSectionService;
import com.englow3.exam.service.ExamRecordingService;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.ObjectMapper;

/**
 * Every write takes the attempt's row lock, so two requests on one attempt cannot both see the sections as they were;
 * {@code @Version} on the attempt catches a writer that skipped it.
 * <p>
 * A section of Writing or Speaking questions is handed in with its answers stored awaiting marks and one request to
 * {@code grading} for each. Recordings are sealed first, outside the hand-in's transaction, because sealing is object
 * storage I/O; that is why {@link #submitSection} runs its transaction through a {@link TransactionTemplate}.
 */
@Service
public class ExamAttemptSectionServiceImpl implements ExamAttemptSectionService {

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamRepository examRepo;
    private final ExamSectionRepository examSectionRepo;
    private final ScoreConversionRepository conversionRepo;
    private final ExamGradingQuery gradingQuery;
    private final AttemptAnswerRepository answerRepo;
    private final AttemptAnswerOptionRepository answerOptionRepo;
    private final UserDirectory userDirectory;
    private final ExamRecordingService recordingService;
    private final AnswerGrader answerGrader;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ExamAttemptSectionServiceImpl(ExamAttemptRepository attemptRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamRepository examRepo,
            ExamSectionRepository examSectionRepo, ScoreConversionRepository conversionRepo,
            ExamGradingQuery gradingQuery, AttemptAnswerRepository answerRepo,
            AttemptAnswerOptionRepository answerOptionRepo, UserDirectory userDirectory,
            ExamRecordingService recordingService, AnswerGrader answerGrader, TransactionTemplate transactions,
            ObjectMapper mapper, Clock clock) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.examRepo = examRepo;
        this.examSectionRepo = examSectionRepo;
        this.conversionRepo = conversionRepo;
        this.gradingQuery = gradingQuery;
        this.answerRepo = answerRepo;
        this.answerOptionRepo = answerOptionRepo;
        this.userDirectory = userDirectory;
        this.recordingService = recordingService;
        this.answerGrader = answerGrader;
        this.transactions = transactions;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public ExamAttemptResult openSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        Exam exam = requireExam(attempt);
        int limitSeconds = examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), sectionType)
                .map(ExamSection::getTimeLimitSeconds).orElse(exam.getDurationSeconds());
        attempt.openSection(section, limitSeconds, clock.instant());
        return ExamAttemptResult.sectioned(attempt, false, sections);
    }

    public ExamAttemptResult submitSection(SubmitExamAttemptCommand command, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(command.attemptId()), command.attemptId());
        List<GradingQuestion> questions = gradingQuery.load(attempt.getExamId()).stream()
                .filter(question -> question.sectionType() == sectionType).toList();
        Map<UUID, String> sealedKeys = sealRecordings(attempt, sectionType, questions, command.answers());
        return transactions.execute(status -> handIn(command, sectionType, questions, sealedKeys));
    }

    /**
     * The recording of every spoken question the learner listed, sealed under the key it is stored with. Sealing is
     * slow storage I/O, so it runs before the hand-in's transaction; a section that is no longer open is refused here
     * rather than sealed, and the transaction checks it again under the attempt's lock.
     */
    private Map<UUID, String> sealRecordings(ExamAttempt attempt, SectionType sectionType,
            List<GradingQuestion> questions, List<SubmittedAnswer> answers) {
        Set<UUID> listed = answers.stream().map(SubmittedAnswer::questionId).collect(Collectors.toSet());
        List<UUID> spoken = questions.stream().filter(
                question -> question.questionType() == QuestionType.SPOKEN_RESPONSE && listed.contains(question.id()))
                .map(GradingQuestion::id).toList();
        if (spoken.isEmpty()) {
            return Map.of();
        }
        AttemptSectionResult section = requireSection(sectionResultRepo.findByExamAttemptId(attempt.getId()),
                sectionType);
        attempt.requireSectionOpen(section, clock.instant());
        return spoken.stream().collect(
                Collectors.toMap(Function.identity(), id -> recordingService.sealRecording(attempt.getId(), id)));
    }

    private ExamAttemptResult handIn(SubmitExamAttemptCommand command, SectionType sectionType,
            List<GradingQuestion> sectionQuestions, Map<UUID, String> sealedKeys) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(command.attemptId()),
                command.attemptId());
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attempt.getId());
        AttemptSectionResult section = requireSection(sections, sectionType);
        Instant now = clock.instant();
        if (section.getStatus() == AttemptSectionStatus.IN_PROGRESS && !now.isBefore(section.getExpiresAt())) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
        Map<UUID, GradingQuestion> questions = sectionQuestions.stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(command.answers(), questions);
        Exam exam = requireExam(attempt);
        if (sectionQuestions.stream().anyMatch(question -> question.questionType().isProductive())) {
            handInResponses(attempt, exam, section, sectionQuestions, command.answers(), sealedKeys, now);
        } else {
            SubmissionGrader.Graded graded = SubmissionGrader.grade(attempt.getId(), command.answers(), questions, now);
            attempt.submitSection(section, graded.rawScore(), graded.correctCount(),
                    listeningOrReadingBand(exam, section, graded.rawScore(), now), now);
            answerRepo.saveAll(graded.answers());
            answerOptionRepo.saveAll(graded.options());
        }
        attempt.settle(sections, now);
        return ExamAttemptResult.sectioned(attempt, false, sections);
    }

    /**
     * The band of a Listening or Reading section handed in, which only an IELTS paper has: the conversion a single
     * sitting's section gets. No other windowed paper gets one.
     */
    private BigDecimal listeningOrReadingBand(Exam exam, AttemptSectionResult section, BigDecimal rawScore,
            Instant now) {
        if (exam.getCertificateType() != CertificateType.IELTS) {
            return null;
        }
        List<ScoreConversion> conversions = conversionRepo.findByCertificateType(CertificateType.IELTS);
        return BandConversion.convert(conversions, exam.getCertificateVariant(), section.getSectionType(), rawScore,
                section.getMaxRawScore(), LocalDate.ofInstant(now, ZoneOffset.UTC)).orElse(null);
    }

    /**
     * Stores every question of a Writing or Speaking section and asks {@code grading} to mark the answered ones. A
     * question without text or a recording is unanswered: worth nothing and not sent. The section awaits marks while
     * any answer does, and is scored at once when none was given.
     */
    private void handInResponses(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            List<GradingQuestion> questions, List<SubmittedAnswer> submitted, Map<UUID, String> sealedKeys,
            Instant now) {
        Map<UUID, String> texts = submitted.stream()
                .filter(answer -> answer.textAnswer() != null && !answer.textAnswer().isBlank())
                .collect(Collectors.toMap(SubmittedAnswer::questionId, SubmittedAnswer::textAnswer));
        List<AttemptAnswer> answers = new ArrayList<>();
        List<AnswerGrader.Request> requests = new ArrayList<>();
        for (GradingQuestion question : questions) {
            String text = texts.get(question.id());
            String recording = sealedKeys.get(question.id());
            if (text == null && recording == null) {
                answers.add(AttemptAnswer.graded(attempt.getId(), question.id(), false, BigDecimal.ZERO, now));
                continue;
            }
            boolean written = question.questionType() == QuestionType.WRITTEN_RESPONSE;
            AttemptAnswer answer = written ? AttemptAnswer.written(attempt.getId(), question.id(), text, now)
                    : AttemptAnswer.spoken(attempt.getId(), question.id(), recording, now);
            answers.add(answer);
            requests.add(new AnswerGrader.Request(answer.getId(), attempt.getUserId(), exam.getCreatedByUserId(),
                    written ? "WRITING" : "SPEAKING", promptSnapshot(question), text, recording));
        }
        attempt.submitSection(section, now);
        if (requests.isEmpty()) {
            markResponses(attempt, exam, section, answers,
                    questions.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity())));
        }
        answerRepo.saveAll(answers);
        requests.forEach(answerGrader::request);
    }

    /**
     * Scores a handed-in Writing or Speaking section from its answers, once all of them are marked, and gives it its
     * band if the paper is an IELTS one.
     */
    private void markResponses(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            List<AttemptAnswer> answers, Map<UUID, GradingQuestion> questions) {
        if (answers.stream().anyMatch(AttemptAnswer::isAwaitingMarks)) {
            return;
        }
        BigDecimal band = exam.getCertificateType() == CertificateType.IELTS
                ? responseBand(section.getSectionType(), answers, questions)
                : null;
        attempt.markSection(section, answers, band);
    }

    /**
     * Writing: Task 2 counts twice Task 1. Speaking: the mean of its parts. An answer's band is the share of its
     * question's points it earned on the 9-band scale; one left unanswered earned none. A Writing section that is not
     * one Task 1 and one Task 2 has no band rather than a made-up one.
     */
    private static BigDecimal responseBand(SectionType sectionType, List<AttemptAnswer> answers,
            Map<UUID, GradingQuestion> questions) {
        if (sectionType == SectionType.SPEAKING) {
            return IeltsBand.mean(answers.stream().map(answer -> bandOf(answer, questions)).toList());
        }
        List<BigDecimal> task1 = bandsOf(ResponseTaskType.TASK_1, answers, questions);
        List<BigDecimal> task2 = bandsOf(ResponseTaskType.TASK_2, answers, questions);
        return task1.size() == 1 && task2.size() == 1 ? IeltsBand.writing(task1.get(0), task2.get(0)) : null;
    }

    private static List<BigDecimal> bandsOf(ResponseTaskType taskType, List<AttemptAnswer> answers,
            Map<UUID, GradingQuestion> questions) {
        return answers.stream().filter(answer -> questions.get(answer.getQuestionId()).taskType() == taskType)
                .map(answer -> bandOf(answer, questions)).toList();
    }

    private static BigDecimal bandOf(AttemptAnswer answer, Map<UUID, GradingQuestion> questions) {
        return IeltsBand.bandFor(answer.getAwardedRawScore(), questions.get(answer.getQuestionId()).maxRawScore());
    }

    /** What the grader is told about the prompt. The sample answer is not sent: the grading prompt does not use it. */
    private String promptSnapshot(GradingQuestion question) {
        var snapshot = mapper.createObjectNode();
        snapshot.put("prompt", question.content());
        snapshot.put("taskType", question.taskType().name());
        snapshot.put("rubricNotes", question.rubricNotes());
        if (question.minimumWords() != null) {
            snapshot.put("minimumWords", question.minimumWords());
        }
        return snapshot.toString();
    }

    @Transactional
    public ExamAttemptResult skipSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        attempt.skipSection(section, requireExam(attempt).getExamType());
        attempt.settle(sections, clock.instant());
        return ExamAttemptResult.sectioned(attempt, false, sections);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAnswer(UUID answerId) {
        answerRepo.findExamAttemptIdById(answerId)
                .ifPresent(attemptId -> takeInMarks(attemptId, answer -> answer.getId().equals(answerId)));
    }

    @Transactional
    public void reconcileMarks(UUID attemptId) {
        takeInMarks(attemptId, AttemptAnswer::isAwaitingMarks);
    }

    /**
     * Records the completed gradings of the chosen answers, then scores every Writing and Speaking section whose
     * answers are all marked and settles the attempt. Everything is read after the attempt's lock is taken, so two
     * results for one attempt are taken in one after the other.
     */
    private void takeInMarks(UUID attemptId, Predicate<AttemptAnswer> chosen) {
        Optional<ExamAttempt> locked = attemptRepo.findByIdForUpdate(attemptId);
        if (locked.isEmpty()) {
            return;
        }
        ExamAttempt attempt = locked.get();
        List<AttemptAnswer> answers = answerRepo.findByExamAttemptId(attemptId);
        Map<UUID, AnswerGrader.Grading> completed = answerGrader
                .current(answers.stream().filter(chosen).map(AttemptAnswer::getId).toList()).stream()
                .filter(grading -> "COMPLETED".equals(grading.status()))
                .collect(Collectors.toMap(AnswerGrader.Grading::answerId, Function.identity()));
        if (completed.isEmpty()) {
            return;
        }
        Exam exam = requireExam(attempt);
        Map<UUID, GradingQuestion> questions = gradingQuery.load(exam.getId()).stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        for (AttemptAnswer answer : answers) {
            AnswerGrader.Grading grading = completed.get(answer.getId());
            if (grading != null) {
                answer.mark(IeltsBand.pointsFor(grading.overall(), questions.get(answer.getQuestionId()).maxRawScore()),
                        grading.gradedAt());
            }
        }
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        answers.stream().filter(answer -> questions.get(answer.getQuestionId()).questionType().isProductive())
                .collect(Collectors.groupingBy(answer -> questions.get(answer.getQuestionId()).sectionType()))
                .forEach((sectionType, sectionAnswers) -> markResponses(attempt, exam,
                        requireSection(sections, sectionType), sectionAnswers, questions));
        attempt.settle(sections, clock.instant());
    }

    private ExamAttempt requireOwnedAttempt(Optional<ExamAttempt> candidate, UUID attemptId) {
        UUID userId = userDirectory.requireCurrentUserId();
        return candidate.filter(attempt -> attempt.getUserId().equals(userId))
                .orElseThrow(() -> new NotFoundException("EXAM_ATTEMPT_NOT_FOUND",
                        "No exam attempt with id %s".formatted(attemptId)));
    }

    private static AttemptSectionResult requireSection(List<AttemptSectionResult> sections, SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType).findFirst()
                .orElseThrow(() -> new NotFoundException("ATTEMPT_SECTION_NOT_FOUND",
                        "This attempt has no %s section".formatted(sectionType)));
    }

    private Exam requireExam(ExamAttempt attempt) {
        return examRepo.findById(attempt.getExamId()).orElseThrow(
                () -> new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(attempt.getExamId())));
    }
}
