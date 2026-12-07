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

/**
 * The sections of an attempt over a paper with a submission window: opened, handed in or skipped one at a time. Every
 * call by the learner answers with the whole sitting as {@link SectionSittingResult}.
 * <p>
 * Every write takes the attempt's row lock ({@code findByIdForUpdate}), so two requests on one attempt cannot both see
 * the sections as they were.
 * <p>
 * Opening a Writing or Speaking section is refused with GRADING_DAILY_LIMIT_REACHED when the learner's remaining daily
 * AI allowance is smaller than the productive questions the attempt covers in it, since marking them spends it. The
 * check is a local read; the hand-in itself is never refused for the allowance - an answer finds it spent and goes to a
 * teacher.
 * <p>
 * A section of Writing or Speaking questions is handed in with its answers stored awaiting marks and one request to
 * {@code grading} for each. Recordings are sealed first, outside the hand-in's transaction, because sealing is object
 * storage I/O; that is why {@link #submitSection} runs its transaction through a {@link TransactionTemplate}.
 * <p>
 * {@link #sweep} hands in a section whose clock ran out through the same code, from the last saved draft; it is the one
 * place that does not refuse a hand-in after the clock, which the learner's {@link #submitSection} still does.
 */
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

    /**
     * Where the caller's own attempt stands. Strictly a read: no lock, no hand-in of a section whose clock ran out, no
     * settling, no request to grading - the sweep does those. An attempt that is not sectioned answers with what it
     * has.
     */
    @Transactional(readOnly = true)
    public SectionSittingResult inspect(UUID attemptId) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(attemptId), attemptId);
        return sitting(attempt, sectionResultRepo.findByExamAttemptId(attemptId));
    }

    /**
     * Saves the answers of one open section on its clock, replacing that section's earlier draft and leaving every
     * other section's untouched. The draft is what the sweep hands in when the clock runs out.
     *
     * @param command
     *            the draft revision the caller last saw, and the answers of this section only
     *
     * @throws com.englow3.shared.error.ConflictException
     *             SECTION_NOT_OPEN, SECTION_EXPIRED, or EXAM_DRAFT_CHANGED when the revision is not the stored one
     */
    @Transactional
    public SectionSittingResult saveDraft(SaveExamDraftCommand command, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(command.attemptId()),
                command.attemptId());
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attempt.getId());
        Instant now = clock.instant();
        attempt.requireSectionEditable(requireSection(sections, sectionType), now);
        // For a practice the query holds only the chosen parts, so a question of another part is refused here.
        Map<UUID, GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType)
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(command.answers(), questions);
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
        draftRepo.saveAndFlush(draft);
        return sitting(attempt, sections);
    }

    /**
     * Starts the section's own clock; a section opens once. A Writing or Speaking section is not opened when the
     * learner's remaining daily AI allowance is smaller than the productive questions the attempt covers in it (marking
     * them spends it); nothing changes then.
     *
     * @throws com.englow3.shared.error.ConflictException
     *             GRADING_DAILY_LIMIT_REACHED when the allowance cannot cover the section's answers
     */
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

    /**
     * Refuses to open a Writing or Speaking section whose answers the learner's daily AI allowance could not mark: the
     * AI marks each productive answer and the call is counted. Only a read, before anything changes; the hand-in is
     * never refused for the allowance, an answer that finds it spent goes to a teacher. A section already open or
     * closed, or an attempt no longer open, falls through to the refusal {@code openSection} gives for it.
     */
    private void requireMarkingAllowance(ExamAttempt attempt, AttemptSectionResult section) {
        SectionType sectionType = section.getSectionType();
        if (attempt.getStatus() != ExamAttemptStatus.IN_PROGRESS
                || section.getStatus() != AttemptSectionStatus.NOT_STARTED
                || (sectionType != SectionType.WRITING && sectionType != SectionType.SPEAKING)) {
            return;
        }
        long productive = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType && question.questionType().isProductive())
                .count();
        if (productive > 0 && !answerGrader.canAfford(attempt.getUserId(), sectionType.name(), (int) productive)) {
            throw new ConflictException("GRADING_DAILY_LIMIT_REACHED",
                    "Today's AI marking allowance is used up; come back tomorrow to open this section");
        }
    }

    /**
     * Hands in the section's answers and marks them, which scores the attempt when every required section is in. A
     * Writing or Speaking section is sent to grading instead and awaits its marks, which leaves the attempt awaiting
     * grades once every section is in. A Speaking answer is a question listed in the answers: its recording is sealed
     * first (a no-op when the learner already sealed it). The hand-in is never refused for the daily AI allowance: an
     * answer that finds it spent goes to the teacher queue. Handing in a section already submitted or skipped is a
     * retry: it returns the current sitting and changes nothing.
     *
     * @param command
     *            the answers of this section only
     */
    public SectionSittingResult submitSection(SubmitExamAttemptCommand command, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(command.attemptId()), command.attemptId());
        // A retry of a hand-in that went through: answer with the sitting, before anything is validated or sealed.
        List<AttemptSectionResult> current = sectionResultRepo.findByExamAttemptId(attempt.getId());
        if (requireSection(current, sectionType).isComplete()) {
            return sitting(attempt, current);
        }
        List<GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .filter(question -> question.sectionType() == sectionType).toList();
        // Refuse a malformed answer before any recording is sealed; the transaction checks again.
        SubmissionGrader.validate(command.answers(),
                questions.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity())));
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

    /** The spoken questions the answers list: a recording is only looked for where the learner said they gave one. */
    private static List<GradingQuestion> listedSpoken(List<GradingQuestion> questions, List<SubmittedAnswer> answers) {
        Set<UUID> listed = answers.stream().map(SubmittedAnswer::questionId).collect(Collectors.toSet());
        return questions.stream().filter(
                question -> question.questionType() == QuestionType.SPOKEN_RESPONSE && listed.contains(question.id()))
                .toList();
    }

    private SectionSittingResult handIn(SubmitExamAttemptCommand command, SectionType sectionType,
            List<GradingQuestion> sectionQuestions, Map<UUID, String> sealedKeys) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(command.attemptId()),
                command.attemptId());
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attempt.getId());
        AttemptSectionResult section = requireSection(sections, sectionType);
        if (section.isComplete()) {
            // Another request handed it in between the early read and the lock: nothing more to do.
            return sitting(attempt, sections);
        }
        Instant now = clock.instant();
        if (section.isOverdue(now)) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
        BigDecimal provisionalBefore = attempt.provisionalBand(sections);
        handInSection(attempt, section, sectionQuestions, command.answers(), sealedKeys, now);
        settleAndAnnounce(attempt, sections, now, provisionalBefore);
        return sitting(attempt, sections);
    }

    /**
     * Hands in one section under the attempt's lock and stores what it earned, dated {@code handedInAt}. It does not
     * look at the section's clock: the learner's hand-in refuses a late one before calling this, the sweep hands in
     * exactly the ones that are late.
     */
    private void handInSection(ExamAttempt attempt, AttemptSectionResult section,
            List<GradingQuestion> sectionQuestions, List<SubmittedAnswer> submitted, Map<UUID, String> sealedKeys,
            Instant handedInAt) {
        Map<UUID, GradingQuestion> questions = sectionQuestions.stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(submitted, questions);
        Exam exam = requireExam(attempt);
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

    /**
     * The band of a Listening or Reading section handed in, which only an IELTS paper has: the conversion a single
     * sitting's section gets. No other windowed paper gets one, and a practice never does: the tables are written for
     * the whole section.
     */
    private BigDecimal listeningOrReadingBand(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            BigDecimal rawScore, Instant now) {
        if (attempt.isPractice() || exam.getCertificateType() != CertificateType.IELTS) {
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
     * band if the paper is an IELTS one and the attempt a full one: a practice has the points of its answers and no
     * band.
     */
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

    /** Leaves out a section the paper allows leaving out. */
    @Transactional
    public SectionSittingResult skipSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        attempt.skipSection(section, requireExam(attempt).getExamType());
        settleAndAnnounce(attempt, sections, clock.instant());
        return sitting(attempt, sections);
    }

    /**
     * Takes in the marks {@code grading} has for an answer after announcing them: records them on the answer, scores
     * its section once every answer of it is marked, and settles the attempt. A correction after the attempt is scored
     * recomputes the section and the overall band. Hearing the same result again, or one that is not in yet, changes
     * nothing; an answer that is no attempt's is ignored. Runs in a transaction of its own, for a listener that runs
     * after the announcing one has committed.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAnswer(UUID answerId) {
        answerRepo.findExamAttemptIdById(answerId)
                .ifPresent(attemptId -> takeInMarks(attemptId, answer -> answer.getId().equals(answerId)));
    }

    /**
     * Takes in the marks {@code grading} has for the attempt's answers that still await them, for when an announcement
     * was lost: those are not durable. Safe to repeat.
     */
    @Transactional
    public void reconcileMarks(UUID attemptId) {
        takeInMarks(attemptId, AttemptAnswer::isAwaitingMarks);
    }

    /**
     * What the server hands in for a section past its clock: its questions, the draft's answers, the recordings sealed.
     */
    private record OverdueSection(List<GradingQuestion> questions, List<SubmittedAnswer> answers,
            Map<UUID, String> sealedKeys) {
    }

    /**
     * Brings an attempt over a submission window up to date with the clock, with no learner acting. A section open past
     * its own clock is handed in from the last saved draft, with its recordings sealed first, as the learner's hand-in
     * would, and dated at the moment the clock ran out. The marks {@code grading} already holds are then taken in and
     * the attempt is settled, which expires it once the deadline or the grading window has passed. A listed recording
     * that cannot be sealed leaves its question unanswered. Like the learner's hand-in, never refused for the daily AI
     * allowance. Safe to repeat: an attempt with nothing due is unchanged.
     */
    public void sweep(UUID attemptId) {
        Instant now = clock.instant();
        Map<SectionType, OverdueSection> overdue = prepareOverdueSections(attemptId, now);
        transactions.executeWithoutResult(status -> catchUp(attemptId, overdue, now));
    }

    /**
     * Reads the draft and seals the recordings for every section of an open attempt that is past its clock. Storage
     * I/O, so it runs before the transaction, like the learner's hand-in.
     */
    private Map<SectionType, OverdueSection> prepareOverdueSections(UUID attemptId, Instant now) {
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

    /**
     * The learner's hand-in is refused when a recording cannot be sealed; the server's cannot refuse, so that question
     * is left unanswered. Only a rule broken by the recording itself counts: a storage failure propagates and the sweep
     * tries again.
     */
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

    /**
     * Under the attempt's lock: hands in each prepared section still open past its clock, takes in the marks grading
     * holds, and settles. The same {@code now} as the preparation, so a section that was not past its clock then is not
     * closed here without its draft.
     */
    private void catchUp(UUID attemptId, Map<SectionType, OverdueSection> overdue, Instant now) {
        Optional<ExamAttempt> locked = attemptRepo.findByIdForUpdate(attemptId);
        if (locked.isEmpty()) {
            return;
        }
        ExamAttempt attempt = locked.get();
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        BigDecimal provisionalBefore = attempt.provisionalBand(sections);
        for (AttemptSectionResult section : sections) {
            OverdueSection handIn = overdue.get(section.getSectionType());
            if (handIn != null && attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS && section.isOverdue(now)) {
                handInSection(attempt, section, handIn.questions(), handIn.answers(), handIn.sealedKeys(),
                        section.getExpiresAt());
            }
        }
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

    /**
     * Records the completed gradings of the chosen answers, then scores every Writing and Speaking section whose
     * answers are all marked and settles the attempt. Everything is read after the attempt's lock is taken, so two
     * results for one attempt are taken in turn.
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
        Map<UUID, GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        for (AttemptAnswer answer : answers) {
            AnswerGrader.Grading grading = completed.get(answer.getId());
            if (grading != null) {
                answer.mark(IeltsBand.pointsFor(grading.overall(), questions.get(answer.getQuestionId()).maxRawScore()),
                        grading.gradedAt(), grading.revision());
            }
        }
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        answers.stream().filter(answer -> questions.get(answer.getQuestionId()).questionType().isProductive())
                .collect(Collectors.groupingBy(answer -> questions.get(answer.getQuestionId()).sectionType()))
                .forEach((sectionType, sectionAnswers) -> markResponses(attempt, exam,
                        requireSection(sections, sectionType), sectionAnswers, questions));
        settleAndAnnounce(attempt, sections, clock.instant());
    }

    /**
     * The one way this service settles an attempt, so that every path - hand-in, skip, marks taken in, sweep -
     * announces a result the same way. Scoring is announced as a single sitting's is, in this transaction:
     * {@link ExamSittingScored} for the listeners, and for a placement paper the level for the learner's profile. A
     * practice is announced as not full and never sets a level. Only the move to SCORED is announced: an
     * administrator's correction of a scored attempt and an EXPIRED attempt are not, and settling again after the move
     * changes nothing. The IELTS band of a full four-skill attempt goes to the profile too, see
     * {@link #recordIeltsBand}.
     */
    private void settleAndAnnounce(ExamAttempt attempt, List<AttemptSectionResult> sections, Instant now) {
        settleAndAnnounce(attempt, sections, now, attempt.provisionalBand(sections));
    }

    /**
     * @param provisionalBefore
     *            the provisional band before the hand-in that led here, null if it had none
     */
    private void settleAndAnnounce(ExamAttempt attempt, List<AttemptSectionResult> sections, Instant now,
            BigDecimal provisionalBefore) {
        boolean wasScored = attempt.getStatus() == ExamAttemptStatus.SCORED;
        BigDecimal overallBefore = attempt.getConvertedScore();
        attempt.settle(sections, now);
        recordIeltsBand(attempt, sections, provisionalBefore, overallBefore);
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

    /**
     * An IELTS learner's placement: a full attempt over the four skills records the provisional band (lower of
     * Listening and Reading) once both are handed in, the overall band when SCORED, and the overall band again when a
     * correction changes it. Only an IELTS paper's sections have bands, so any other paper records nothing; a practice
     * never does. The profile ignores an older attempt and a provisional band after a final one.
     */
    private void recordIeltsBand(ExamAttempt attempt, List<AttemptSectionResult> sections, BigDecimal provisionalBefore,
            BigDecimal overallBefore) {
        if (attempt.isPractice() || !attempt.isSectioned()) {
            return;
        }
        BigDecimal overall = attempt.getConvertedScore();
        if (attempt.getStatus() == ExamAttemptStatus.SCORED) {
            if (overall != null && (overallBefore == null || overall.compareTo(overallBefore) != 0)) {
                placementRecorder.recordIeltsBand(attempt.getUserId(), attempt.getId(), IeltsBand.cefr(overall),
                        overall, attempt.getStartedAt(), true);
            }
            return;
        }
        BigDecimal provisional = attempt.provisionalBand(sections);
        if (provisional != null && provisionalBefore == null) {
            placementRecorder.recordIeltsBand(attempt.getUserId(), attempt.getId(), IeltsBand.cefr(provisional),
                    provisional, attempt.getStartedAt(), false);
        }
    }

    /**
     * The whole sitting as the learner's screen reads it. Reads only: the draft, the answers handed in so far, and for
     * those that grading marked, its report. Presigning a recording's link is local work, not a storage call.
     */
    private SectionSittingResult sitting(ExamAttempt attempt, List<AttemptSectionResult> sections) {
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

        List<AttemptAnswer> handedIn = answerRepo.findByExamAttemptId(attempt.getId());
        // Only a written or spoken answer can have a grading; asking for the choice answers too would be wasted rows.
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
