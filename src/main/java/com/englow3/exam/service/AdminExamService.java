package com.englow3.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.exam.dto.command.CreateExamCommand;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.SearchExamCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.dto.projection.AdminExamPaperProjection;
import com.englow3.exam.dto.result.AuthoringResult;
import com.englow3.exam.dto.result.ExamListItemResult;
import com.englow3.exam.dto.result.ExamResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.query.AdminExamPaperQuery;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;
import com.englow3.exam.entity.ExamStatus;

@Service
public class AdminExamService {

    private final ExamRepository examRepo;
    private final AdminExamPaperQuery examPaperQuery;
    private final UserDirectory userDirectory;
    private final AuthoringDrafts authoringDrafts;
    private final PresignedUrlResolver presignedUrls;
    private final ExamContentService contentService;
    private final String examBucket;
    private final Duration mediaUrlTtl;
    private final Clock clock;

    public AdminExamService(ExamRepository examRepo, AdminExamPaperQuery examPaperQuery, UserDirectory userDirectory,
            AuthoringDrafts authoringDrafts, PresignedUrlResolver presignedUrls,
            @Value("${app.storage.exam-bucket}") String examBucket, ExamContentService contentService,
            @Value("${app.storage.exam-media-url-ttl}") Duration mediaUrlTtl, Clock clock) {
        this.examRepo = examRepo;
        this.examPaperQuery = examPaperQuery;
        this.userDirectory = userDirectory;
        this.authoringDrafts = authoringDrafts;
        this.presignedUrls = presignedUrls;
        this.examBucket = examBucket;
        this.contentService = contentService;
        this.mediaUrlTtl = mediaUrlTtl;
        this.clock = clock;
    }

    @Transactional
    public ExamResult create(CreateExamCommand command) {
        Exam exam = Exam.draft(command.title(), command.description(), command.examType(), command.certificateType(),
                command.certificateVariant(), command.targetLevel(), command.durationSeconds(), command.maxRawScore(),
                command.passScore(), userDirectory.requireCurrentUserId(), clock.instant());
        setSubmissionWindow(exam, command.submissionWindowSeconds());
        exam.meantFor(command.learningPurpose());
        return ExamResult.of(examRepo.save(exam));
    }

    @Transactional(readOnly = true)
    public Page<ExamListItemResult> search(SearchExamCommand command, Pageable pageable) {
        UUID scope = userDirectory.authoringScope();
        var page = scope == null ? examRepo.search(command.status(), command.examType(), command.title(), pageable)
                : examRepo.searchVisibleForAuthoring(command.status(), command.examType(), command.title(), scope,
                        pageable);
        return page.map(ExamListItemResult::of);
    }

    @Transactional(readOnly = true)
    public AuthoringResult authoringDetail(UUID id) {
        // ------------- [1]. Load the paper and check the caller may author it -------------
        var paper = examPaperQuery.loadForAdmin(id).orElseThrow(() -> examNotFound(id));
        var exam = paper.exam();
        checkAccess(exam);
        // ------------- [2]. Rebuild the commands the editor saves, so it can round-trip them -------------
        var metadata = new CreateExamCommand(exam.getTitle(), exam.getDescription(), exam.getExamType(),
                exam.getCertificateType(), exam.getCertificateVariant(), exam.getTargetLevel(),
                exam.getDurationSeconds(), exam.getMaxRawScore(), exam.getPassScore(),
                exam.getSubmissionWindowSeconds(), exam.getLearningPurpose());
        var sections = paper.sections().stream().map(s -> new UpdateExamContentCommand.SectionCommand(s.sectionType(),
                s.orderNo(), s.maxRawScore(), s.scoredByCriteria(), s.timeLimitSeconds(),
                s.parts().stream().map(p -> new UpdateExamContentCommand.PartCommand(p.orderNo(), p.title(),
                        p.instruction(), p.content(), p.audioObjectKey(), p.imageObjectKey(),
                        p.questionSets().stream().map(qs -> new UpdateExamContentCommand.QuestionSetCommand(qs.title(),
                                qs.instruction(), qs.orderNo(), qs.content(), qs.audioObjectKey(), qs.imageObjectKey(),
                                qs.sourceQuestionSetId(),
                                qs.questions().stream().map(q -> new UpdateExamContentCommand.QuestionCommand(
                                        q.questionType(), q.content(), q.difficultyLevel(), q.skillType(),
                                        q.questionCategory(), q.orderNo(), q.maxRawScore(), q.explanation(),
                                        q.sourceQuestionId(),
                                        q.options().stream()
                                                .map(o -> new UpdateExamContentCommand.OptionCommand(o.content(),
                                                        o.orderNo(), o.correct(), o.explanation()))
                                                .toList(),
                                        q.acceptedAnswers().stream()
                                                .map(a -> new UpdateExamContentCommand.AcceptedAnswerCommand(a.text(),
                                                        a.caseSensitive(), a.orderNo()))
                                                .toList(),
                                        q.matchingLabels(), q.rubricNotes(), q.sampleAnswer(), q.minimumWords(),
                                        q.taskType())).toList(),
                                qs.setOptions().stream()
                                        .map(o -> new UpdateExamContentCommand.SetOptionCommand(o.label(), o.content(),
                                                o.orderNo()))
                                        .toList()))
                                .toList()))
                        .toList()))
                .toList();
        // ------------- [3]. Hand back the version to save against and signed media links -------------
        return new AuthoringResult(id, exam.getAuthoringVersion(), exam.getStatus().name(),
                exam.getReview().getReviewNote(), metadata, new UpdateExamContentCommand(id, sections),
                mediaUrls(paper));
    }

    private Map<String, String> mediaUrls(AdminExamPaperProjection paper) {
        // ------------- [1]. Every media key on parts and question sets -------------
        var keys = new HashSet<String>();
        for (var s : paper.sections())
            for (var p : s.parts()) {
                if (p.audioObjectKey() != null) {
                    keys.add(p.audioObjectKey());
                }
                if (p.imageObjectKey() != null) {
                    keys.add(p.imageObjectKey());
                }
                for (var q : p.questionSets()) {
                    if (q.audioObjectKey() != null) {
                        keys.add(q.audioObjectKey());
                    }
                    if (q.imageObjectKey() != null) {
                        keys.add(q.imageObjectKey());
                    }
                }
            }
        // ------------- [2]. A signed link for each -------------
        return keys.stream().collect(
                Collectors.toMap(Function.identity(), key -> presignedUrls.resolve(examBucket, key, mediaUrlTtl)));
    }

    @Transactional
    public AuthoringResult saveAuthoring(SaveAuthoringCommand command) {
        // ------------- [1]. Create a new paper, or update one at the version the editor loaded -------------
        UUID id = command.id();
        if (id == null) {
            id = create(command.metadata()).id();
        } else {
            if (command.version() == null) {
                throw new BadRequestException("CONTENT_VERSION_REQUIRED", "A version is required when editing");
            }
            var exam = requireExamForUpdate(id);
            exam.requireAuthoringVersion(command.version());
            // ------------- [2]. Overwrite its metadata -------------
            var metadata = command.metadata();
            exam.updateDraft(metadata.title(), metadata.description(), metadata.examType(), metadata.certificateType(),
                    metadata.certificateVariant(), metadata.targetLevel(), metadata.durationSeconds(),
                    metadata.maxRawScore(), metadata.passScore());
            setSubmissionWindow(exam, metadata.submissionWindowSeconds());
            exam.meantFor(metadata.learningPurpose());
        }
        // ------------- [3]. Replace the whole content tree -------------
        contentService.replaceContent(new UpdateExamContentCommand(id, command.content().sections()));
        examRepo.flush();
        // ------------- [4]. Drop the author's autosave draft, which this save has made obsolete -------------
        authoringDrafts.discard(DraftContentType.EXAM, command.id(), userDirectory.requireCurrentUserId());
        // ------------- [5]. Return the fresh state -------------
        return authoringDetail(id);
    }

    private static void setSubmissionWindow(Exam exam, Integer windowSeconds) {
        if (windowSeconds == null) {
            exam.clearSubmissionWindow();
        } else {
            exam.allowSittingsOver(windowSeconds);
        }
    }

    private Exam requireExam(UUID examId) {
        Exam exam = examRepo.findById(examId).orElseThrow(() -> examNotFound(examId));
        checkAccess(exam);
        return exam;
    }

    private Exam requireExamForUpdate(UUID examId) {
        Exam exam = examRepo.findByIdForUpdate(examId).orElseThrow(() -> examNotFound(examId));
        checkAccess(exam);
        return exam;
    }

    private void checkAccess(Exam exam) {
        if (exam.getStatus() != ExamStatus.PUBLISHED)
            userDirectory.requireAuthorAccess(exam.getCreatedByUserId());
    }

    @Transactional(readOnly = true)
    public void requireAuthoringAccess(UUID id) {
        requireExam(id);
    }

    @Transactional(readOnly = true)
    public void requireMediaAccess(UUID id) {
        var exam = requireExam(id);
        userDirectory.requireAuthorAccess(exam.getCreatedByUserId());
        exam.requireEditable();
    }

    public void validateAuthoring(SaveAuthoringCommand command) {
        var metadata = command.metadata();
        Exam draft = Exam.draft(metadata.title(), metadata.description(), metadata.examType(),
                metadata.certificateType(), metadata.certificateVariant(), metadata.targetLevel(),
                metadata.durationSeconds(), metadata.maxRawScore(), metadata.passScore(),
                userDirectory.requireCurrentUserId(), clock.instant());
        setSubmissionWindow(draft, metadata.submissionWindowSeconds());
        draft.meantFor(metadata.learningPurpose());
        contentService.validateContent(new UpdateExamContentCommand(UUID.randomUUID(), command.content().sections()));
    }

    private static NotFoundException examNotFound(UUID examId) {
        return new NotFoundException("No exam with id %s".formatted(examId));
    }
}
