package com.englow3.exam.service.impl;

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

import com.englow3.exam.dto.command.CreateExamCommand;
import com.englow3.exam.dto.command.ExamDetailCommand;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.SearchExamCommand;
import com.englow3.exam.dto.command.UpdateExamCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.dto.projection.AdminExamPaperProjection.Part;
import com.englow3.exam.dto.projection.AdminExamPaperProjection.Section;
import com.englow3.exam.dto.projection.AdminExamPaperProjection;
import com.englow3.exam.dto.result.AuthoringResult;
import com.englow3.exam.dto.result.ExamDetailResult;
import com.englow3.exam.dto.result.ExamListItemResult;
import com.englow3.exam.dto.result.ExamResult;
import com.englow3.exam.dto.result.QuestionOptionResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.query.AdminExamPaperQuery;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.service.AdminExamService;
import com.englow3.exam.service.ExamContentService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;

/** Exam metadata and authoring catalogue. */
@Service
public class AdminExamServiceImpl implements AdminExamService {

    private final ExamRepository examRepo;
    private final AdminExamPaperQuery examPaperQuery;
    private final UserDirectory userDirectory;
    private final PresignedUrlResolver presignedUrls;
    private final ExamContentService contentService;
    private final String examBucket;
    private final Duration mediaUrlTtl;

    public AdminExamServiceImpl(ExamRepository examRepo, AdminExamPaperQuery examPaperQuery,
            UserDirectory userDirectory, PresignedUrlResolver presignedUrls,
            @Value("${app.storage.exam-bucket}") String examBucket, ExamContentService contentService,
            @Value("${app.storage.exam-media-url-ttl:PT1H}") Duration mediaUrlTtl) {
        this.examRepo = examRepo;
        this.examPaperQuery = examPaperQuery;
        this.userDirectory = userDirectory;
        this.presignedUrls = presignedUrls;
        this.examBucket = examBucket;
        this.contentService = contentService;
        this.mediaUrlTtl = mediaUrlTtl;
    }

    @Transactional
    public ExamResult create(CreateExamCommand command) {
        return create(command, userDirectory.requireCurrentUserId());
    }

    private ExamResult create(CreateExamCommand command, UUID authorId) {
        Exam exam = Exam.draft(command.title(), command.description(), command.examType(), command.certificateType(),
                command.certificateVariant(), command.targetLevel(), command.durationSeconds(), command.maxRawScore(),
                command.passScore(), authorId);
        setSubmissionWindow(exam, command.submissionWindowSeconds());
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
    public ExamDetailResult detail(ExamDetailCommand command) {
        var paper = examPaperQuery.loadForAdmin(command.examId()).orElseThrow(() -> examNotFound(command.examId()));
        checkAccess(paper.exam());
        return toResult(paper);
    }

    @Transactional
    public ExamResult update(UpdateExamCommand command) {
        Exam exam = requireExam(command.examId());
        exam.updateDraft(command.title(), command.description(), command.examType(), command.certificateType(),
                command.certificateVariant(), command.targetLevel(), command.durationSeconds(), command.maxRawScore(),
                command.passScore());
        setSubmissionWindow(exam, command.submissionWindowSeconds());
        return ExamResult.of(exam);
    }

    private ExamDetailResult toResult(AdminExamPaperProjection paper) {
        return ExamDetailResult.of(paper.exam(), paper.sections().stream().map(this::toSection).toList());
    }

    private ExamDetailResult.AdminSection toSection(Section section) {
        return new ExamDetailResult.AdminSection(section.id(), section.sectionType(), section.orderNo(),
                section.maxRawScore(), section.scoredByCriteria(), section.timeLimitSeconds(),
                section.parts().stream().map(this::toPart).toList());
    }

    private ExamDetailResult.AdminPart toPart(Part part) {
        return new ExamDetailResult.AdminPart(part.id(), part.orderNo(), part.title(), part.instruction(),
                part.content(), presignedUrls.resolve(examBucket, part.audioObjectKey(), mediaUrlTtl),
                presignedUrls.resolve(examBucket, part.imageObjectKey(), mediaUrlTtl),
                part.questionSets().stream().map(this::toQuestionSet).toList());
    }

    private ExamDetailResult.QuestionSetResult toQuestionSet(AdminExamPaperProjection.QuestionSet questionSet) {
        return new ExamDetailResult.QuestionSetResult(questionSet.id(), questionSet.title(), questionSet.instruction(),
                questionSet.orderNo(), questionSet.content(),
                presignedUrls.resolve(examBucket, questionSet.audioObjectKey(), mediaUrlTtl),
                presignedUrls.resolve(examBucket, questionSet.imageObjectKey(), mediaUrlTtl),
                questionSet.sourceQuestionSetId(), questionSet.questions().stream().map(this::toQuestion).toList(),
                questionSet.setOptions().stream()
                        .map(o -> new ExamDetailResult.SetOptionResult(o.id(), o.label(), o.content(), o.orderNo()))
                        .toList());
    }

    private ExamDetailResult.QuestionResult toQuestion(AdminExamPaperProjection.Question question) {
        return new ExamDetailResult.QuestionResult(question.id(), question.questionType(), question.content(),
                question.difficultyLevel(), question.skillType(), question.questionCategory(), question.orderNo(),
                question.maxRawScore(), question.explanation(), question.sourceQuestionId(),
                question.options().stream()
                        .map(option -> new QuestionOptionResult(option.id(), option.content(), option.orderNo(),
                                option.correct(), option.explanation()))
                        .toList(),
                question.acceptedAnswers().stream()
                        .map(a -> new ExamDetailResult.AcceptedAnswerResult(a.id(), a.text(), a.caseSensitive(),
                                a.orderNo()))
                        .toList(),
                question.matchingLabels(), question.rubricNotes(), question.sampleAnswer(), question.minimumWords(),
                question.taskType());
    }

    @Transactional(readOnly = true)
    public AuthoringResult authoringDetail(UUID id) {
        return authoringDetail(id, null);
    }

    private AuthoringResult authoringDetail(UUID id, UUID generatedFor) {
        var paper = examPaperQuery.loadForAdmin(id).orElseThrow(() -> examNotFound(id));
        var e = paper.exam();
        if (generatedFor != null && !generatedFor.equals(e.getCreatedByUserId())) {
            throw new com.englow3.shared.error.ForbiddenException("CONTENT_NOT_OWNED",
                    "Generated content must belong to the job's author");
        }
        if (generatedFor == null)
            checkAccess(e);
        var metadata = new CreateExamCommand(e.getTitle(), e.getDescription(), e.getExamType(), e.getCertificateType(),
                e.getCertificateVariant(), e.getTargetLevel(), e.getDurationSeconds(), e.getMaxRawScore(),
                e.getPassScore(), e.getSubmissionWindowSeconds());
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
        return new AuthoringResult(id, e.getAuthoringVersion(), e.getStatus().name(), e.getReviewNote(), metadata,
                new UpdateExamContentCommand(id, sections), mediaUrls(paper));
    }

    private Map<String, String> mediaUrls(AdminExamPaperProjection paper) {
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
        return keys.stream().collect(
                Collectors.toMap(Function.identity(), key -> presignedUrls.resolve(examBucket, key, mediaUrlTtl)));
    }

    @Override
    @Transactional(readOnly = true)
    public AuthoringResult generatedAuthoringDetail(UUID id, UUID authorId) {
        return authoringDetail(id, java.util.Objects.requireNonNull(authorId));
    }

    @Transactional
    public AuthoringResult saveAuthoring(SaveAuthoringCommand command) {
        return saveAuthoring(command, null);
    }

    /**
     * @param authorId
     *            who a new paper is created for; null means the signed-in user. The generation worker has no signed-in
     *            user, so it names the person who asked for the paper.
     */
    @Transactional
    public AuthoringResult saveAuthoring(SaveAuthoringCommand command, UUID authorId) {
        UUID id = command.id();
        if (id == null) {
            id = create(command.metadata(), authorId != null ? authorId : userDirectory.requireCurrentUserId()).id();
        } else {
            if (command.version() == null) {
                throw new BadRequestException("CONTENT_VERSION_REQUIRED", "A version is required when editing");
            }
            var e = requireExam(id);
            e.requireAuthoringVersion(command.version());
            var m = command.metadata();
            e.updateDraft(m.title(), m.description(), m.examType(), m.certificateType(), m.certificateVariant(),
                    m.targetLevel(), m.durationSeconds(), m.maxRawScore(), m.passScore());
            setSubmissionWindow(e, m.submissionWindowSeconds());
        }
        if (authorId == null)
            contentService.replaceContent(new UpdateExamContentCommand(id, command.content().sections()));
        else
            contentService.replaceGeneratedContent(new UpdateExamContentCommand(id, command.content().sections()),
                    authorId);
        examRepo.flush();
        return authoringDetail(id, authorId);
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

    private void checkAccess(Exam exam) {
        if (exam.getStatus() != com.englow3.exam.entity.ExamStatus.PUBLISHED)
            userDirectory.requireAuthorAccess(exam.getCreatedByUserId());
    }

    @Override
    @Transactional(readOnly = true)
    public void requireAuthoringAccess(UUID id) {
        requireExam(id);
    }

    private static NotFoundException examNotFound(UUID examId) {
        return new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(examId));
    }
}
