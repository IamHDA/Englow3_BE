package com.englow3.exam.service;

import static com.englow3.exam.service.ExamSectionHandInService.listedSpoken;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptDraft;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.DraftAnswers;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.shared.error.DomainException;

import tools.jackson.databind.ObjectMapper;

/** What the sweeper does for an attempt nobody is at: hands in overdue sections and takes in lost grades. */
@Service
public class ExamSectionSweepService {

    private static final Logger log = LoggerFactory.getLogger(ExamSectionSweepService.class);

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamAttemptDraftRepository draftRepo;
    private final ExamGradingQuery gradingQuery;
    private final ExamRecordingService recordingService;
    private final ExamSectionHandInService handIn;
    private final ExamAttemptSettlementService settlement;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ExamSectionSweepService(ExamAttemptRepository attemptRepo, AttemptSectionResultRepository sectionResultRepo,
            ExamAttemptDraftRepository draftRepo, ExamGradingQuery gradingQuery, ExamRecordingService recordingService,
            ExamSectionHandInService handIn, ExamAttemptSettlementService settlement, TransactionTemplate transactions,
            ObjectMapper mapper, Clock clock) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.draftRepo = draftRepo;
        this.gradingQuery = gradingQuery;
        this.recordingService = recordingService;
        this.handIn = handIn;
        this.settlement = settlement;
        this.transactions = transactions;
        this.mapper = mapper;
        this.clock = clock;
    }

    private record OverdueSection(List<GradingQuestion> questions, List<SubmittedAnswer> answers,
            Map<UUID, String> sealedKeys) {
    }

    /** Sweeps as of the hand-in grace ago, so a learner's late hand-in still beats the hand-in from the draft. */
    public void sweep(UUID attemptId) {
        sweep(attemptId, clock.instant().minus(ExamAttempt.HAND_IN_GRACE));
    }

    /** Hands in what is overdue as of {@code asOf} and settles; storage I/O first, so never inside a transaction. */
    public void sweep(UUID attemptId, Instant asOf) {
        Map<SectionType, OverdueSection> overdue = prepareOverdueSections(attemptId, asOf);
        transactions.executeWithoutResult(status -> catchUp(attemptId, overdue, asOf));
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
            OverdueSection due = overdue.get(section.getSectionType());
            if (due != null && attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS && section.isOverdue(now)) {
                handIn.handInSection(attempt, section, due.questions(), due.answers(), due.sealedKeys(),
                        section.getExpiresAt());
            }
        }
        // ------------- [3]. Take in finished grades, then settle and announce -------------
        settlement.takeInGrades(attemptId, AttemptAnswer::isAwaitingGrade);
        settlement.settleAndAnnounce(attempt, sections, now, provisionalBefore);
    }

    private List<SubmittedAnswer> draftAnswers(UUID attemptId) {
        return DraftAnswers.read(mapper, draftRepo.findById(attemptId).map(ExamAttemptDraft::getAnswers).orElse("[]"));
    }
}
