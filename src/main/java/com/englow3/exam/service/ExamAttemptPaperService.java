package com.englow3.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.dto.projection.LearnerExamPaperProjection.Part;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection.Question;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection.QuestionSet;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection.Section;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection;
import com.englow3.exam.dto.result.LearnerExamPaperResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.AnswerKey;
import com.englow3.exam.helper.AttemptOwnership;
import com.englow3.exam.helper.QuestionNumbering;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.LearnerExamPaperQuery;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;

/**
 * The paper of an attempt, numbered as in the whole paper, with signed media links. While a sectioned attempt is in
 * progress it gets the content of the sections the learner has opened only, so the per-section clocks and order cannot
 * be read ahead of. Once handed in, the whole paper is read back beside its result.
 */
@Service
public class ExamAttemptPaperService {

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final LearnerExamPaperQuery paperQuery;
    private final ExamGradingQuery gradingQuery;
    private final UserDirectory userDirectory;
    private final PresignedUrlResolver presignedUrls;
    private final Clock clock;
    private final String examBucket;
    private final Duration mediaUrlTtl;
    private final Duration fullAttemptGrace;

    public ExamAttemptPaperService(ExamAttemptRepository attemptRepo, AttemptSectionResultRepository sectionResultRepo,
            LearnerExamPaperQuery paperQuery, ExamGradingQuery gradingQuery, UserDirectory userDirectory,
            PresignedUrlResolver presignedUrls, Clock clock, @Value("${app.storage.exam-bucket}") String examBucket,
            @Value("${app.storage.exam-media-url-ttl}") Duration mediaUrlTtl,
            @Value("${app.exam.full-attempt-grace}") Duration fullAttemptGrace) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.paperQuery = paperQuery;
        this.gradingQuery = gradingQuery;
        this.userDirectory = userDirectory;
        this.presignedUrls = presignedUrls;
        this.clock = clock;
        this.examBucket = examBucket;
        this.mediaUrlTtl = mediaUrlTtl;
        this.fullAttemptGrace = fullAttemptGrace;
    }

    @Transactional(readOnly = true)
    public LearnerExamPaperResult paperForAttempt(UUID attemptId) {
        // ------------- [1]. The caller's attempt: an open one must not be abandoned; a handed-in one is read back
        // -------------
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(attemptId), attemptId);
        boolean open = attempt.getStatus() == ExamAttemptStatus.IN_PROGRESS;
        if (open && !clock.instant().isBefore(attempt.getExpiresAt())) {
            throw new ConflictException("ATTEMPT_EXPIRED", "This exam attempt has expired");
        }
        if (open) {
            attempt.requireNotAbandoned(clock.instant(), fullAttemptGrace);
        }
        // ------------- [2]. The paper, or only the practised parts -------------
        var paper = attempt.isPractice() ? paperQuery.load(attempt.getExamId(), attempt.getPartIds())
                : paperQuery.load(attempt.getExamId());
        LearnerExamPaperProjection loaded = paper.orElseThrow(() -> examNotFound(attempt.getExamId()));
        // ------------- [3]. Numbered as in the whole paper -------------
        // A full attempt's paper is the whole paper already, so its numbers come from what was just read; only a
        // practice, which holds its parts alone, reads the whole paper again.
        boolean restartEachSection = loaded.exam().getCertificateType() == CertificateType.IELTS;
        Map<UUID, QuestionNumbering.Numbers> numbers = attempt.isPractice()
                ? QuestionNumbering.forPaper(gradingQuery.load(attempt.getExamId()), restartEachSection)
                : QuestionNumbering.assign(slotsOf(loaded.sections()), restartEachSection);
        // ------------- [4]. While open, unopened sections keep their outline only; media signed for opened ones
        // alone -------------
        List<Section> shown = open && attempt.isSectioned() ? withoutUnopenedContent(loaded.sections(), attemptId)
                : loaded.sections();
        return toResult(new LearnerExamPaperProjection(loaded.exam(), shown), numbers);
    }

    // The questions in paper order, each with the section it sits in and the numbers it takes up.
    private static List<QuestionNumbering.Slot> slotsOf(List<Section> sections) {
        return sections.stream()
                .flatMap(section -> section.parts().stream().flatMap(part -> part.questionSets().stream())
                        .flatMap(questionSet -> questionSet.questions().stream())
                        .map(question -> new QuestionNumbering.Slot(question.id(), section.id(),
                                AnswerKey.numberSpan(question.questionType(), question.correctOptionCount()))))
                .toList();
    }

    // An unopened section still shows its type and time limit in the section list, but none of its parts.
    private List<Section> withoutUnopenedContent(List<Section> sections, UUID attemptId) {
        Set<SectionType> opened = sectionResultRepo.findByExamAttemptId(attemptId).stream()
                .filter(result -> result.getStatus() != AttemptSectionStatus.NOT_STARTED)
                .map(AttemptSectionResult::getSectionType).collect(Collectors.toSet());
        return sections.stream()
                .map(section -> opened.contains(section.sectionType()) ? section
                        : new Section(section.id(), section.sectionType(), section.orderNo(), section.maxRawScore(),
                                section.scoredByCriteria(), section.timeLimitSeconds(), List.of()))
                .toList();
    }

    private record PaperNumbers(Map<UUID, QuestionNumbering.Numbers> numbers) {
    }

    private LearnerExamPaperResult toResult(LearnerExamPaperProjection paper,
            Map<UUID, QuestionNumbering.Numbers> numbers) {
        PaperNumbers extra = new PaperNumbers(numbers);
        return LearnerExamPaperResult.of(paper.exam(),
                paper.sections().stream().map(section -> toSection(section, extra)).toList());
    }

    private LearnerExamPaperResult.LearnerSection toSection(Section section, PaperNumbers extra) {
        return new LearnerExamPaperResult.LearnerSection(section.id(), section.sectionType(), section.orderNo(),
                section.maxRawScore(), section.scoredByCriteria(), section.timeLimitSeconds(),
                section.parts().stream().map(part -> toPart(part, extra)).toList());
    }

    private LearnerExamPaperResult.LearnerPart toPart(Part part, PaperNumbers extra) {
        return new LearnerExamPaperResult.LearnerPart(part.id(), part.orderNo(), part.title(), part.instruction(),
                part.content(), presignedUrls.resolve(examBucket, part.audioObjectKey(), mediaUrlTtl),
                presignedUrls.resolve(examBucket, part.imageObjectKey(), mediaUrlTtl),
                part.questionSets().stream().map(set -> toQuestionSet(set, extra)).toList());
    }

    private LearnerExamPaperResult.QuestionSetResult toQuestionSet(QuestionSet questionSet, PaperNumbers extra) {
        return new LearnerExamPaperResult.QuestionSetResult(questionSet.id(), questionSet.title(),
                questionSet.instruction(), questionSet.orderNo(), questionSet.content(),
                presignedUrls.resolve(examBucket, questionSet.audioObjectKey(), mediaUrlTtl),
                presignedUrls.resolve(examBucket, questionSet.imageObjectKey(), mediaUrlTtl),
                questionSet.questions().stream().map(question -> toQuestion(question, extra)).toList(),
                questionSet.setOptions().stream().map(entry -> new LearnerExamPaperResult.SetOptionResult(entry.id(),
                        entry.label(), entry.content(), entry.orderNo())).toList());
    }

    private LearnerExamPaperResult.QuestionResult toQuestion(Question question, PaperNumbers extra) {
        QuestionNumbering.Numbers number = extra.numbers().getOrDefault(question.id(),
                new QuestionNumbering.Numbers(question.orderNo(), question.orderNo()));
        int choiceLimit = question.questionType() == QuestionType.TEXT_ENTRY ? 0
                : AnswerKey.choiceLimit(question.questionType(), question.correctOptionCount());
        return new LearnerExamPaperResult.QuestionResult(question.id(), question.questionType(), question.content(),
                question.difficultyLevel(), question.skillType(), question.questionCategory(), question.orderNo(),
                question.maxRawScore(),
                question.options().stream()
                        .map(option -> new LearnerExamPaperResult.QuestionOptionResult(option.id(), option.content(),
                                option.orderNo()))
                        .toList(),
                number.from(), number.to(), choiceLimit, question.taskType());
    }

    private ExamAttempt requireOwnedAttempt(Optional<ExamAttempt> candidate, UUID attemptId) {
        return AttemptOwnership.requireOwned(candidate, userDirectory.requireCurrentUserId(), attemptId);
    }

    private static NotFoundException examNotFound(UUID examId) {
        return new NotFoundException("No published exam with id %s".formatted(examId));
    }
}
