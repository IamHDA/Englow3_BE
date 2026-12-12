package com.englow3.exam.service;

import static com.englow3.exam.service.ExamAttemptSettlementService.requireSection;
import static com.englow3.exam.service.ExamSectionHandInService.listedSpoken;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.result.SectionSittingResult.AnswerResult;
import com.englow3.exam.dto.result.SectionSittingResult.SectionState;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptDraft;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.AttemptOwnership;
import com.englow3.exam.helper.DraftAnswers;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.ObjectMapper;

/** What a learner does with the sections of a sectioned attempt: look, open, save, hand in, skip. */
@Service
public class ExamAttemptSectionService {

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamRepository examRepo;
    private final ExamSectionRepository examSectionRepo;
    private final ExamGradingQuery gradingQuery;
    private final AttemptAnswerRepository answerRepo;
    private final ExamAttemptDraftRepository draftRepo;
    private final UserDirectory userDirectory;
    private final ExamRecordingService recordingService;
    private final AnswerGrader answerGrader;
    private final ExamSectionHandInService handIn;
    private final ExamAttemptSettlementService settlement;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ExamAttemptSectionService(ExamAttemptRepository attemptRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamRepository examRepo,
            ExamSectionRepository examSectionRepo, ExamGradingQuery gradingQuery, AttemptAnswerRepository answerRepo,
            ExamAttemptDraftRepository draftRepo, UserDirectory userDirectory, ExamRecordingService recordingService,
            AnswerGrader answerGrader, ExamSectionHandInService handIn, ExamAttemptSettlementService settlement,
            TransactionTemplate transactions, ObjectMapper mapper, Clock clock) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.examRepo = examRepo;
        this.examSectionRepo = examSectionRepo;
        this.gradingQuery = gradingQuery;
        this.answerRepo = answerRepo;
        this.draftRepo = draftRepo;
        this.userDirectory = userDirectory;
        this.recordingService = recordingService;
        this.answerGrader = answerGrader;
        this.handIn = handIn;
        this.settlement = settlement;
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
        List<SubmittedAnswer> merged = new ArrayList<>(DraftAnswers.read(mapper, draft.getAnswers()).stream()
                .filter(answer -> !questions.containsKey(answer.questionId())).toList());
        merged.addAll(command.answers());
        draft.replace(command.version(), DraftAnswers.write(mapper, merged), now);
        // ------------- [4]. Save and return the sitting -------------
        draftRepo.saveAndFlush(draft);
        return sitting(attempt, sections);
    }

    @Transactional
    public SectionSittingResult openSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        Exam exam = requireExam(attempt);
        List<ExamSection> paperOrder = examSectionRepo.findByExamIdOrderByOrderNo(exam.getId());
        attempt.requireTurn(section, inPaperOrder(paperOrder, sections), clock.instant());
        requireGradingAllowance(attempt, section);
        int limitSeconds = examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), sectionType)
                .map(ExamSection::getTimeLimitSeconds).orElse(exam.getDurationSeconds());
        attempt.openSection(section, limitSeconds, clock.instant());
        return sitting(attempt, sections);
    }

    private void requireGradingAllowance(ExamAttempt attempt, AttemptSectionResult section) {
        // ------------- [1]. Only opening a Writing or Speaking section of a live attempt is checked -------------
        SectionType sectionType = section.getSectionType();
        if (attempt.getStatus() != ExamAttemptStatus.IN_PROGRESS
                || section.getStatus() != AttemptSectionStatus.NOT_STARTED
                || (sectionType != SectionType.WRITING && sectionType != SectionType.SPEAKING)) {
            return;
        }
        // ------------- [2]. Count the answers AI must grade and check today's allowance -------------
        long productive = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType && question.questionType().isProductive())
                .count();
        if (productive > 0 && !answerGrader.canAfford(attempt.getUserId(), sectionType.name(), (int) productive)) {
            throw new ConflictException("GRADING_DAILY_LIMIT_REACHED",
                    "Today's AI grading allowance is used up; come back tomorrow to open this section");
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
        attempt.requireHandInOpen(section, clock.instant());
        return spoken.stream().collect(Collectors.toMap(GradingQuestion::id,
                question -> recordingService.sealRecording(attempt.getId(), question)));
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
        // ------------- [2]. Too late for this section, even with the hand-in grace -------------
        Instant now = clock.instant();
        attempt.requireHandInOpen(section, now);
        // ------------- [3]. Hand it in, then settle the attempt and announce a band change -------------
        BigDecimal provisionalBefore = attempt.provisionalBand(sections);
        handIn.handInSection(attempt, section, sectionQuestions, command.answers(), sealedKeys,
                section.handedInAt(now));
        settlement.settleAndAnnounce(attempt, sections, now, provisionalBefore);
        return sitting(attempt, sections);
    }

    @Transactional
    public SectionSittingResult skipSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        Instant now = clock.instant();
        attempt.skipSection(section, requireExam(attempt).getExamType(), now);
        settlement.settleAndAnnounce(attempt, sections, now);
        return sitting(attempt, sections);
    }

    private SectionSittingResult sitting(ExamAttempt attempt, List<AttemptSectionResult> sections) {
        // ------------- [1]. Sections in paper order, with the paper's own section ids -------------
        // The paper's sections are read once and give both the order and the ids.
        Exam exam = requireExam(attempt);
        List<ExamSection> paperOrder = examSectionRepo.findByExamIdOrderByOrderNo(exam.getId());
        Map<SectionType, ExamSection> paperSections = new EnumMap<>(SectionType.class);
        for (ExamSection paperSection : paperOrder) {
            paperSections.putIfAbsent(paperSection.getSectionType(), paperSection);
        }
        List<SectionState> states = inPaperOrder(paperOrder, sections).stream()
                .map(section -> new SectionState(
                        Optional.ofNullable(paperSections.get(section.getSectionType())).map(ExamSection::getId)
                                .orElse(null),
                        section.getSectionType(), section.getStatus(), section.getStartedAt(), section.getExpiresAt(),
                        section.getSubmittedAt(), section.getRawScore(), section.getMaxRawScore(),
                        section.getConvertedScore(), section.getQuestionCount()))
                .toList();

        // ------------- [2]. Handed-in answers, with the grader's report where there is one -------------
        List<AttemptAnswer> handedIn = answerRepo.findByExamAttemptId(attempt.getId());
        List<UUID> graded = handedIn.stream().filter(answer -> answer.getTextAnswer() != null
                || answer.getAudioObjectKey() != null || answer.isAwaitingGrade()).map(AttemptAnswer::getId).toList();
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
                draft.map(found -> DraftAnswers.read(mapper, found.getAnswers())).orElse(List.of()), states, answers,
                attempt.getConvertedScore(), attempt.getConvertedScore() == null && open);
    }

    private List<AttemptSectionResult> inPaperOrder(List<ExamSection> paperOrder, List<AttemptSectionResult> sections) {
        Map<SectionType, Integer> position = new EnumMap<>(SectionType.class);
        for (ExamSection paperSection : paperOrder) {
            position.putIfAbsent(paperSection.getSectionType(), position.size());
        }
        return sections.stream()
                .sorted(Comparator.comparingInt((AttemptSectionResult section) -> position
                        .getOrDefault(section.getSectionType(), Integer.MAX_VALUE))
                        .thenComparing(AttemptSectionResult::getSectionType))
                .toList();
    }

    private ExamAttempt requireOwnedAttempt(Optional<ExamAttempt> candidate, UUID attemptId) {
        UUID userId = userDirectory.requireCurrentUserId();
        return AttemptOwnership.requireOwned(candidate, userId, attemptId);
    }

    private Exam requireExam(ExamAttempt attempt) {
        return examRepo.findById(attempt.getExamId())
                .orElseThrow(() -> new NotFoundException("No exam with id %s".formatted(attempt.getExamId())));
    }
}
