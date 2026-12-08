package com.englow3.exam.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.dto.result.SectionSittingResult.AnswerResult;
import com.englow3.exam.dto.result.SectionSittingResult.SectionState;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptDraft;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ScoreConversion;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.AttemptOwnership;
import com.englow3.exam.helper.BandConversion;
import com.englow3.exam.helper.IeltsBand;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.PlacementRecorder;
import com.englow3.user.api.UserDirectory;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ExamAttemptSectionService {

    private static final Logger log = LoggerFactory.getLogger(ExamAttemptSectionService.class);

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamRepository examRepo;
    private final ExamSectionRepository examSectionRepo;
    private final ScoreConversionRepository conversionRepo;
    private final ExamGradingQuery gradingQuery;
    private final AttemptAnswerRepository answerRepo;
    private final AttemptAnswerOptionRepository answerOptionRepo;
    private final ExamAttemptDraftRepository draftRepo;
    private final UserDirectory userDirectory;
    private final ExamRecordingService recordingService;
    private final AnswerGrader answerGrader;
    private final ApplicationEventPublisher events;
    private final PlacementRecorder placementRecorder;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ExamAttemptSectionService(ExamAttemptRepository attemptRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamRepository examRepo,
            ExamSectionRepository examSectionRepo, ScoreConversionRepository conversionRepo,
            ExamGradingQuery gradingQuery, AttemptAnswerRepository answerRepo,
            AttemptAnswerOptionRepository answerOptionRepo, ExamAttemptDraftRepository draftRepo,
            UserDirectory userDirectory, ExamRecordingService recordingService, AnswerGrader answerGrader,
            ApplicationEventPublisher events, PlacementRecorder placementRecorder, TransactionTemplate transactions,
            ObjectMapper mapper, Clock clock) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.examRepo = examRepo;
        this.examSectionRepo = examSectionRepo;
        this.conversionRepo = conversionRepo;
        this.gradingQuery = gradingQuery;
        this.answerRepo = answerRepo;
        this.answerOptionRepo = answerOptionRepo;
        this.draftRepo = draftRepo;
        this.userDirectory = userDirectory;
        this.recordingService = recordingService;
        this.answerGrader = answerGrader;
        this.events = events;
        this.placementRecorder = placementRecorder;
        this.transactions = transactions;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public SectionSittingResult inspect(UUID attemptId) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(attemptId), attemptId);
        return sitting(attempt, sectionResultRepo.findByExamAttemptId(attemptId));
    }

    @Transactional
    public SectionSittingResult saveDraft(SaveExamDraftCommand command, SectionType sectionType) {
        // ------------- [1]. Lock the attempt and check this section can still be edited -------------
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(command.attemptId()),
                command.attemptId());
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attempt.getId());
        Instant now = clock.instant();
        attempt.requireSectionEditable(requireSection(sections, sectionType), now);
        // ------------- [2]. Validate the answers against this section's questions -------------
        Map<UUID, GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType)
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(command.answers(), questions);
        // ------------- [3]. Merge them into the draft, replacing this section's earlier answers -------------
        ExamAttemptDraft draft = draftRepo.findById(attempt.getId())
                .orElseGet(() -> ExamAttemptDraft.empty(attempt.getId(), now));
        List<SubmittedAnswer> merged = new ArrayList<>(parseDraft(draft.getAnswers()).stream()
                .filter(answer -> !questions.containsKey(answer.questionId())).toList());
        merged.addAll(command.answers());
        try {
            draft.replace(command.version(), mapper.writeValueAsString(merged), now);
        } catch (JacksonException failure) {
            throw new IllegalStateException("Cannot serialize exam draft");
        }
        // ------------- [4]. Save and return the sitting -------------
        draftRepo.saveAndFlush(draft);
        return sitting(attempt, sections);
    }

    @Transactional
    public SectionSittingResult openSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        requireMarkingAllowance(attempt, section);
        Exam exam = requireExam(attempt);
        int limitSeconds = examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), sectionType)
                .map(ExamSection::getTimeLimitSeconds).orElse(exam.getDurationSeconds());
        attempt.openSection(section, limitSeconds, clock.instant());
        return sitting(attempt, sections);
    }

    private void requireMarkingAllowance(ExamAttempt attempt, AttemptSectionResult section) {
        // ------------- [1]. Only opening a Writing or Speaking section of a live attempt is checked -------------
        SectionType sectionType = section.getSectionType();
        if (attempt.getStatus() != ExamAttemptStatus.IN_PROGRESS
                || section.getStatus() != AttemptSectionStatus.NOT_STARTED
                || (sectionType != SectionType.WRITING && sectionType != SectionType.SPEAKING)) {
            return;
        }
        // ------------- [2]. Count the answers AI must mark and check today's allowance -------------
        long productive = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType && question.questionType().isProductive())
                .count();
        if (productive > 0 && !answerGrader.canAfford(attempt.getUserId(), sectionType.name(), (int) productive)) {
            throw new ConflictException("GRADING_DAILY_LIMIT_REACHED",
                    "Today's AI marking allowance is used up; come back tomorrow to open this section");
        }
    }

    public SectionSittingResult submitSection(SubmitExamAttemptCommand command, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(command.attemptId()), command.attemptId());
        List<AttemptSectionResult> current = sectionResultRepo.findByExamAttemptId(attempt.getId());
        if (requireSection(current, sectionType).isComplete()) {
            return sitting(attempt, current);
        }
        List<GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType).toList();
        SubmissionGrader.validate(command.answers(),
                questions.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity())));
        Map<UUID, String> sealedKeys = sealRecordings(attempt, sectionType, questions, command.answers());
        return transactions.execute(status -> handIn(command, sectionType, questions, sealedKeys));
    }

    private Map<UUID, String> sealRecordings(ExamAttempt attempt, SectionType sectionType,
            List<GradingQuestion> questions, List<SubmittedAnswer> answers) {
        List<GradingQuestion> spoken = listedSpoken(questions, answers);
        if (spoken.isEmpty()) {
            return Map.of();
        }
        AttemptSectionResult section = requireSection(sectionResultRepo.findByExamAttemptId(attempt.getId()),
                sectionType);
        attempt.requireSectionOpen(section, clock.instant());
        return spoken.stream().collect(Collectors.toMap(GradingQuestion::id,
                question -> recordingService.sealRecording(attempt.getId(), question)));
    }

    private static List<GradingQuestion> listedSpoken(List<GradingQuestion> questions, List<SubmittedAnswer> answers) {
        Set<UUID> listed = answers.stream().map(SubmittedAnswer::questionId).collect(Collectors.toSet());
        return questions.stream().filter(
                question -> question.questionType() == QuestionType.SPOKEN_RESPONSE && listed.contains(question.id()))
                .toList();
    }

    private SectionSittingResult handIn(SubmitExamAttemptCommand command, SectionType sectionType,
            List<GradingQuestion> sectionQuestions, Map<UUID, String> sealedKeys) {
        // ------------- [1]. Lock the attempt; a section already in is returned as it is -------------
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(command.attemptId()),
                command.attemptId());
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attempt.getId());
        AttemptSectionResult section = requireSection(sections, sectionType);
        if (section.isComplete()) {
            return sitting(attempt, sections);
        }
        // ------------- [2]. Too late for this section -------------
        Instant now = clock.instant();
        if (section.isOverdue(now)) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
        // ------------- [3]. Hand it in, then settle the attempt and announce a band change -------------
        BigDecimal provisionalBefore = attempt.provisionalBand(sections);
        handInSection(attempt, section, sectionQuestions, command.answers(), sealedKeys, now);
        settleAndAnnounce(attempt, sections, now, provisionalBefore);
        return sitting(attempt, sections);
    }

    private void handInSection(ExamAttempt attempt, AttemptSectionResult section,
            List<GradingQuestion> sectionQuestions, List<SubmittedAnswer> submitted, Map<UUID, String> sealedKeys,
            Instant handedInAt) {
        // ------------- [1]. Validate the answers against this section's questions -------------
        Map<UUID, GradingQuestion> questions = sectionQuestions.stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(submitted, questions);
        Exam exam = requireExam(attempt);
        // ------------- [2]. Writing or Speaking goes to markers; Listening or Reading is graded now -------------
        if (sectionQuestions.stream().anyMatch(question -> question.questionType().isProductive())) {
            handInResponses(attempt, exam, section, sectionQuestions, submitted, sealedKeys, handedInAt);
        } else {
            SubmissionGrader.Graded graded = SubmissionGrader.grade(attempt.getId(), submitted, questions, handedInAt);
            attempt.submitSection(section, graded.rawScore(), graded.correctCount(),
                    listeningOrReadingBand(attempt, exam, section, graded.rawScore(), handedInAt), handedInAt);
            answerRepo.saveAll(graded.answers());
            answerOptionRepo.saveAll(graded.options());
        }
    }

    private BigDecimal listeningOrReadingBand(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            BigDecimal rawScore, Instant now) {
        if (attempt.isPractice() || exam.getCertificateType() != CertificateType.IELTS) {
            return null;
        }
        List<ScoreConversion> conversions = conversionRepo.findByCertificateType(CertificateType.IELTS);
        return BandConversion.convert(conversions, exam.getCertificateVariant(), section.getSectionType(), rawScore,
                section.getMaxRawScore(), LocalDate.ofInstant(now, ZoneOffset.UTC)).orElse(null);
    }

    private void handInResponses(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            List<GradingQuestion> questions, List<SubmittedAnswer> submitted, Map<UUID, String> sealedKeys,
            Instant now) {
        // ------------- [1]. The typed answers, by question -------------
        Map<UUID, String> texts = submitted.stream()
                .filter(answer -> answer.textAnswer() != null && !answer.textAnswer().isBlank())
                .collect(Collectors.toMap(SubmittedAnswer::questionId, SubmittedAnswer::textAnswer));
        List<AttemptAnswer> answers = new ArrayList<>();
        List<AnswerGrader.Request> requests = new ArrayList<>();
        // ------------- [2]. Unanswered questions score zero; the rest wait for a marker -------------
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
        // ------------- [3]. Close the section; with nothing to mark, score it at once -------------
        attempt.submitSection(section, now);
        if (requests.isEmpty()) {
            markResponses(attempt, exam, section, answers,
                    questions.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity())));
        }
        // ------------- [4]. Save the answers, then ask for marking -------------
        answerRepo.saveAll(answers);
        requests.forEach(answerGrader::request);
    }

    private void markResponses(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            List<AttemptAnswer> answers, Map<UUID, GradingQuestion> questions) {
        if (answers.stream().anyMatch(AttemptAnswer::isAwaitingMarks)) {
            return;
        }
        BigDecimal band = exam.getCertificateType() == CertificateType.IELTS && !attempt.isPractice()
                ? IeltsBand.responseBand(section.getSectionType(), answers, questions)
                : null;
        attempt.markSection(section, answers, band);
    }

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
    public SectionSittingResult skipSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        attempt.skipSection(section, requireExam(attempt).getExamType());
        settleAndAnnounce(attempt, sections, clock.instant());
        return sitting(attempt, sections);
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

    private record OverdueSection(List<GradingQuestion> questions, List<SubmittedAnswer> answers,
            Map<UUID, String> sealedKeys) {
    }

    public void sweep(UUID attemptId) {
        Instant now = clock.instant();
        Map<SectionType, OverdueSection> overdue = prepareOverdueSections(attemptId, now);
        transactions.executeWithoutResult(status -> catchUp(attemptId, overdue, now));
    }

    private Map<SectionType, OverdueSection> prepareOverdueSections(UUID attemptId, Instant now) {
        // ------------- [1]. Only an open attempt with an overdue section needs work -------------
        Optional<ExamAttempt> open = attemptRepo.findById(attemptId)
                .filter(attempt -> attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS);
        if (open.isEmpty()) {
            return Map.of();
        }
        List<AttemptSectionResult> overdue = sectionResultRepo.findByExamAttemptId(attemptId).stream()
                .filter(section -> section.isOverdue(now)).toList();
        if (overdue.isEmpty()) {
            return Map.of();
        }
        // ------------- [2]. Gather each overdue section's questions, drafted answers and recordings -------------
        List<GradingQuestion> paper = gradingQuery.load(open.get());
        List<SubmittedAnswer> draft = draftAnswers(attemptId);
        Map<SectionType, OverdueSection> prepared = new EnumMap<>(SectionType.class);
        for (AttemptSectionResult section : overdue) {
            List<GradingQuestion> questions = paper.stream()
                    .filter(question -> question.sectionType() == section.getSectionType()).toList();
            Set<UUID> questionIds = questions.stream().map(GradingQuestion::id).collect(Collectors.toSet());
            List<SubmittedAnswer> answers = draft.stream().filter(answer -> questionIds.contains(answer.questionId()))
                    .toList();
            prepared.put(section.getSectionType(),
                    new OverdueSection(questions, answers, sealWhatCan(attemptId, questions, answers)));
        }
        return prepared;
    }

    private Map<UUID, String> sealWhatCan(UUID attemptId, List<GradingQuestion> questions,
            List<SubmittedAnswer> answers) {
        Map<UUID, String> sealed = new HashMap<>();
        for (GradingQuestion question : listedSpoken(questions, answers)) {
            try {
                sealed.put(question.id(), recordingService.sealRecording(attemptId, question));
            } catch (DomainException unsealable) {
                log.info("Recording of question {} of attempt {} left unanswered at the section's end ({})",
                        question.id(), attemptId, unsealable.getCode());
            }
        }
        return sealed;
    }

    private void catchUp(UUID attemptId, Map<SectionType, OverdueSection> overdue, Instant now) {
        // ------------- [1]. Lock the attempt -------------
        Optional<ExamAttempt> locked = attemptRepo.findByIdForUpdate(attemptId);
        if (locked.isEmpty()) {
            return;
        }
        ExamAttempt attempt = locked.get();
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        BigDecimal provisionalBefore = attempt.provisionalBand(sections);
        // ------------- [2]. Hand in every section still overdue, as of its own expiry -------------
        for (AttemptSectionResult section : sections) {
            OverdueSection handIn = overdue.get(section.getSectionType());
            if (handIn != null && attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS && section.isOverdue(now)) {
                handInSection(attempt, section, handIn.questions(), handIn.answers(), handIn.sealedKeys(),
                        section.getExpiresAt());
            }
        }
        // ------------- [3]. Take in finished marks, then settle and announce -------------
        takeInMarks(attemptId, AttemptAnswer::isAwaitingMarks);
        settleAndAnnounce(attempt, sections, now, provisionalBefore);
    }

    private List<SubmittedAnswer> draftAnswers(UUID attemptId) {
        return parseDraft(draftRepo.findById(attemptId).map(ExamAttemptDraft::getAnswers).orElse("[]"));
    }

    private List<SubmittedAnswer> parseDraft(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<SubmittedAnswer>>() {
            });
        } catch (JacksonException failure) {
            throw new IllegalStateException("Stored exam draft is invalid");
        }
    }

    private void takeInMarks(UUID attemptId, Predicate<AttemptAnswer> chosen) {
        // ------------- [1]. Lock the attempt and find the answers whose marking has finished -------------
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
        // ------------- [2]. Turn each band into the question's points -------------
        Exam exam = requireExam(attempt);
        Map<UUID, GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        for (AttemptAnswer answer : answers) {
            AnswerGrader.Grading grading = completed.get(answer.getId());
            if (grading != null) {
                answer.mark(IeltsBand.pointsFor(grading.overall(), questions.get(answer.getQuestionId()).maxRawScore()),
                        grading.gradedAt(), grading.revision());
            }
        }
        // ------------- [3]. Re-mark each Writing or Speaking section, then settle the attempt -------------
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        answers.stream().filter(answer -> questions.get(answer.getQuestionId()).questionType().isProductive())
                .collect(Collectors.groupingBy(answer -> questions.get(answer.getQuestionId()).sectionType()))
                .forEach((sectionType, sectionAnswers) -> markResponses(attempt, exam,
                        requireSection(sections, sectionType), sectionAnswers, questions));
        settleAndAnnounce(attempt, sections, clock.instant());
    }

    private void settleAndAnnounce(ExamAttempt attempt, List<AttemptSectionResult> sections, Instant now) {
        settleAndAnnounce(attempt, sections, now, attempt.provisionalBand(sections));
    }

    private void settleAndAnnounce(ExamAttempt attempt, List<AttemptSectionResult> sections, Instant now,
            BigDecimal provisionalBefore) {
        // ------------- [1]. Settle, keeping a record of the band -------------
        boolean wasScored = attempt.getStatus() == ExamAttemptStatus.SCORED;
        BigDecimal overallBefore = attempt.getConvertedScore();
        attempt.settle(sections, now);
        recordIeltsBand(attempt, sections, provisionalBefore, overallBefore);
        // ------------- [2]. First time it is scored: tell other modules, and record a placement result -------------
        if (wasScored || attempt.getStatus() != ExamAttemptStatus.SCORED) {
            return;
        }
        events.publishEvent(new ExamSittingScored(attempt.getId(), attempt.getUserId(), attempt.getExamId(),
                !attempt.isPractice()));
        if (!attempt.isPractice() && requireExam(attempt).getExamType() == ExamType.PLACEMENT) {
            placementRecorder.record(attempt.getUserId(), attempt.getId(), attempt.getScorePercentage(),
                    attempt.getStartedAt());
        }
    }

    private void recordIeltsBand(ExamAttempt attempt, List<AttemptSectionResult> sections, BigDecimal provisionalBefore,
            BigDecimal overallBefore) {
        // ------------- [1]. Only a full sectioned attempt records a band -------------
        if (attempt.isPractice() || !attempt.isSectioned()) {
            return;
        }
        // ------------- [2]. Scored: record the final band when it changed -------------
        BigDecimal overall = attempt.getConvertedScore();
        if (attempt.getStatus() == ExamAttemptStatus.SCORED) {
            if (overall != null && (overallBefore == null || overall.compareTo(overallBefore) != 0)) {
                placementRecorder.recordIeltsBand(attempt.getUserId(), attempt.getId(), IeltsBand.cefr(overall),
                        overall, attempt.getStartedAt(), true);
            }
            return;
        }
        // ------------- [3]. Not yet scored: record the first provisional band -------------
        BigDecimal provisional = attempt.provisionalBand(sections);
        if (provisional != null && provisionalBefore == null) {
            placementRecorder.recordIeltsBand(attempt.getUserId(), attempt.getId(), IeltsBand.cefr(provisional),
                    provisional, attempt.getStartedAt(), false);
        }
    }

    private SectionSittingResult sitting(ExamAttempt attempt, List<AttemptSectionResult> sections) {
        // ------------- [1]. Sections in paper order, with the paper's own section ids -------------
        Exam exam = requireExam(attempt);
        Map<SectionType, ExamSection> paperSections = new EnumMap<>(SectionType.class);
        Map<SectionType, Integer> position = new EnumMap<>(SectionType.class);
        for (ExamSection paperSection : examSectionRepo.findByExamIdOrderByOrderNo(exam.getId())) {
            position.putIfAbsent(paperSection.getSectionType(), position.size());
            paperSections.putIfAbsent(paperSection.getSectionType(), paperSection);
        }
        List<SectionState> states = sections.stream()
                .sorted(Comparator.comparingInt((AttemptSectionResult section) -> position
                        .getOrDefault(section.getSectionType(), Integer.MAX_VALUE))
                        .thenComparing(AttemptSectionResult::getSectionType))
                .map(section -> new SectionState(
                        Optional.ofNullable(paperSections.get(section.getSectionType())).map(ExamSection::getId)
                                .orElse(null),
                        section.getSectionType(), section.getStatus(), section.getStartedAt(), section.getExpiresAt(),
                        section.getSubmittedAt(), section.getRawScore(), section.getMaxRawScore(),
                        section.getConvertedScore(), section.getQuestionCount()))
                .toList();

        // ------------- [2]. Handed-in answers, with the marker's report where there is one -------------
        List<AttemptAnswer> handedIn = answerRepo.findByExamAttemptId(attempt.getId());
        List<UUID> graded = handedIn.stream().filter(answer -> answer.getTextAnswer() != null
                || answer.getAudioObjectKey() != null || answer.isAwaitingMarks()).map(AttemptAnswer::getId).toList();
        Map<UUID, AnswerGrader.Grading> gradings = graded.isEmpty() ? Map.of()
                : answerGrader.current(graded).stream()
                        .collect(Collectors.toMap(AnswerGrader.Grading::answerId, Function.identity()));
        List<AnswerResult> answers = handedIn.stream().map(answer -> {
            AnswerGrader.Grading grading = gradings.get(answer.getId());
            return new AnswerResult(answer.getQuestionId(), answer.getGradingStatus(), answer.getTextAnswer(),
                    answer.getAudioObjectKey() == null ? null
                            : recordingService.playbackUrl(answer.getAudioObjectKey()),
                    grading == null ? null : grading.report(),
                    answer.getAwardedRawScore() == null ? BigDecimal.ZERO : answer.getAwardedRawScore());
        }).toList();

        // ------------- [3]. The draft, and whether the band shown is still an estimate -------------
        Optional<ExamAttemptDraft> draft = draftRepo.findById(attempt.getId());
        boolean open = attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS
                || attempt.getStatus() == ExamAttemptStatus.AWAITING_GRADES;
        return new SectionSittingResult(attempt.getId(), exam.getId(), exam.getTitle(), attempt.getStatus(),
                attempt.isSectioned(), attempt.getMode(), attempt.getTimeLimitSeconds(), attempt.getDeadlineAt(),
                attempt.isSectioned() ? attempt.getDeadlineAt().plus(ExamAttempt.GRADING_WINDOW) : null,
                draft.map(ExamAttemptDraft::getRevision).orElse(0L),
                draft.map(found -> parseDraft(found.getAnswers())).orElse(List.of()), states, answers,
                attempt.getConvertedScore(), attempt.getConvertedScore() == null && open);
    }

    private ExamAttempt requireOwnedAttempt(Optional<ExamAttempt> candidate, UUID attemptId) {
        UUID userId = userDirectory.requireCurrentUserId();
        return AttemptOwnership.requireOwned(candidate, userId, attemptId);
    }

    private static AttemptSectionResult requireSection(List<AttemptSectionResult> sections, SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType).findFirst()
                .orElseThrow(() -> new NotFoundException("SECTION_NOT_FOUND",
                        "This attempt has no %s section".formatted(sectionType)));
    }

    private Exam requireExam(ExamAttempt attempt) {
        return examRepo.findById(attempt.getExamId()).orElseThrow(
                () -> new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(attempt.getExamId())));
    }
}
