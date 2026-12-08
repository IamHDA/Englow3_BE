package com.englow3.exam.service;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.ToIntFunction;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.AcceptedAnswerCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.OptionCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.PartCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.QuestionCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.QuestionSetCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.SectionCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.SetOptionCommand;
import com.englow3.exam.dto.projection.AdminExamPaperProjection;
import com.englow3.exam.dto.projection.AdminExamPaperProjection.Part;
import com.englow3.exam.dto.projection.AdminExamPaperProjection.Section;
import com.englow3.exam.dto.result.ExamDetailResult;
import com.englow3.exam.dto.result.ExamMediaResult;
import com.englow3.exam.dto.result.QuestionOptionResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.Question;
import com.englow3.exam.entity.QuestionAcceptedAnswer;
import com.englow3.exam.entity.QuestionMatchingAnswer;
import com.englow3.exam.entity.QuestionSetOption;
import com.englow3.exam.entity.QuestionOption;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.QuestionSet;
import com.englow3.exam.entity.SectionPart;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.query.AdminExamPaperQuery;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.exam.repository.QuestionAcceptedAnswerRepository;
import com.englow3.exam.repository.QuestionMatchingAnswerRepository;
import com.englow3.exam.repository.QuestionSetOptionRepository;
import com.englow3.exam.repository.QuestionOptionRepository;
import com.englow3.exam.repository.QuestionRepository;
import com.englow3.exam.repository.QuestionSetRepository;
import com.englow3.exam.repository.SectionPartRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.AudioFileHeader;
import com.englow3.shared.storage.ImageFileHeader;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;
import java.io.InputStream;

@Service
public class ExamContentService {

    private static final Map<String, String> ALLOWED_MEDIA_TYPES = Map.of("audio/mpeg", "mp3", "audio/wav", "wav",
            "image/jpeg", "jpg", "image/png", "png");

    private final ExamRepository examRepo;
    private final ExamSectionRepository examSectionRepo;
    private final SectionPartRepository sectionPartRepo;
    private final QuestionSetRepository questionSetRepo;
    private final QuestionRepository questionRepo;
    private final QuestionOptionRepository questionOptionRepo;
    private final QuestionAcceptedAnswerRepository acceptedAnswerRepo;
    private final QuestionSetOptionRepository setOptionRepo;
    private final QuestionMatchingAnswerRepository matchingAnswerRepo;
    private final AdminExamPaperQuery examPaperQuery;
    private final ObjectStorageClient objectStorage;
    private final PresignedUrlResolver presignedUrls;
    private final String examBucket;
    private final Duration mediaUrlTtl;
    private final UserDirectory userDirectory;
    private final Clock clock;

    public ExamContentService(ExamRepository examRepo, ExamSectionRepository examSectionRepo,
            SectionPartRepository sectionPartRepo, QuestionSetRepository questionSetRepo,
            QuestionRepository questionRepo, QuestionOptionRepository questionOptionRepo,
            QuestionAcceptedAnswerRepository acceptedAnswerRepo, QuestionSetOptionRepository setOptionRepo,
            QuestionMatchingAnswerRepository matchingAnswerRepo, AdminExamPaperQuery examPaperQuery,
            ObjectStorageClient objectStorage, PresignedUrlResolver presignedUrls,
            @Value("${app.storage.exam-bucket}") String examBucket,
            @Value("${app.storage.exam-media-url-ttl:PT1H}") Duration mediaUrlTtl, UserDirectory userDirectory,
            Clock clock) {
        this.examRepo = examRepo;
        this.examSectionRepo = examSectionRepo;
        this.sectionPartRepo = sectionPartRepo;
        this.questionSetRepo = questionSetRepo;
        this.questionRepo = questionRepo;
        this.questionOptionRepo = questionOptionRepo;
        this.acceptedAnswerRepo = acceptedAnswerRepo;
        this.setOptionRepo = setOptionRepo;
        this.matchingAnswerRepo = matchingAnswerRepo;
        this.examPaperQuery = examPaperQuery;
        this.objectStorage = objectStorage;
        this.presignedUrls = presignedUrls;
        this.examBucket = examBucket;
        this.mediaUrlTtl = mediaUrlTtl;
        this.userDirectory = userDirectory;
        this.clock = clock;
    }

    public ExamMediaResult uploadMedia(UUID examId, MultipartFile file) {
        userDirectory.requireAuthorAccess(requireExam(examId).getCreatedByUserId());
        requireExam(examId).requireEditable();
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("MEDIA_REQUIRED", "No media file was uploaded");
        }
        try {
            return store(examId, file.getInputStream(), file.getSize(), file.getContentType());
        } catch (IOException e) {
            throw new BadRequestException("MEDIA_UNREADABLE", "The uploaded media could not be read");
        }
    }

    private ExamMediaResult store(UUID examId, InputStream input, long size, String contentType) {
        // ------------- [1]. Only the accepted media types, stored under the exam's folder -------------
        String extension = ALLOWED_MEDIA_TYPES.get(contentType);
        if (extension == null) {
            throw new BadRequestException("MEDIA_TYPE_NOT_SUPPORTED",
                    "Only MP3, WAV, JPEG and PNG media are accepted, got %s".formatted(contentType));
        }
        boolean audio = contentType.startsWith("audio/");
        String subfolder = audio ? "audios" : "images";
        String objectKey = "%s/%s/%s.%s".formatted(examId, subfolder, UUID.randomUUID(), extension);
        // ------------- [2]. The first bytes must match the declared type before anything is stored -------------
        try {
            var content = new BufferedInputStream(input);
            content.mark(ImageFileHeader.LENGTH);
            byte[] header = content.readNBytes(ImageFileHeader.LENGTH);
            content.reset();
            if (audio ? !AudioFileHeader.matches(header, contentType) : !ImageFileHeader.matches(header, contentType)) {
                throw new BadRequestException("MEDIA_CONTENT_MISMATCH", "The file does not match its declared format");
            }
            objectStorage.upload(examBucket, objectKey, content, size, contentType);
        } catch (IOException e) {
            throw new BadRequestException("MEDIA_UNREADABLE", "The uploaded media could not be read");
        }
        return new ExamMediaResult(objectKey);
    }

    @Transactional
    public ExamDetailResult replaceContent(UpdateExamContentCommand command) {
        Exam exam = examRepo.findByIdForUpdate(command.examId()).orElseThrow(() -> examNotFound(command.examId()));
        userDirectory.requireAuthorAccess(exam.getCreatedByUserId());
        return replaceContent(exam, command);
    }

    private ExamDetailResult replaceContent(Exam exam, UpdateExamContentCommand command) {
        exam.requireEditable();
        validateContentTree(exam.getId(), command.sections());
        exam.touchContent(clock.instant());
        examRepo.flush();

        deleteContent(exam.getId());
        createContent(exam.getId(), command.sections());

        return toResult(examPaperQuery.loadForAdmin(exam.getId()).orElseThrow(() -> examNotFound(exam.getId())));
    }

    private void deleteContent(UUID examId) {
        matchingAnswerRepo.deleteAllForExam(examId);
        acceptedAnswerRepo.deleteAllForExam(examId);
        questionOptionRepo.deleteAllForExam(examId);
        questionRepo.deleteAllForExam(examId);
        setOptionRepo.deleteAllForExam(examId);
        questionSetRepo.deleteAllForExam(examId);
        sectionPartRepo.deleteAllForExam(examId);
        examSectionRepo.deleteAllForExam(examId);
    }

    private void createContent(UUID examId, List<SectionCommand> sections) {
        // ------------- [1]. Build every row of the tree in memory -------------
        ContentRows rows = new ContentRows();
        for (SectionCommand s : sections) {
            ExamSection section = ExamSection.create(examId, s.sectionType(), s.orderNo(), s.maxRawScore(),
                    s.scoredByCriteria(), s.timeLimitSeconds());
            rows.sections.add(section);
            for (PartCommand p : s.parts()) {
                SectionPart part = SectionPart.create(section.getId(), p.orderNo(), p.title(), p.instruction(),
                        p.content(), p.audioObjectKey(), p.imageObjectKey());
                rows.parts.add(part);
                p.questionSets().forEach(qs -> addQuestionSet(rows, part.getId(), qs));
            }
        }

        // ------------- [2]. Insert parents before children, matching the foreign keys -------------
        examSectionRepo.saveAll(rows.sections);
        sectionPartRepo.saveAll(rows.parts);
        questionSetRepo.saveAll(rows.questionSets);
        setOptionRepo.saveAll(rows.setOptions);
        questionRepo.saveAll(rows.questions);
        questionOptionRepo.saveAll(rows.options);
        acceptedAnswerRepo.saveAll(rows.acceptedAnswers);
        matchingAnswerRepo.saveAll(rows.matchingAnswers);
    }

    private static void addQuestionSet(ContentRows rows, UUID partId, QuestionSetCommand qs) {
        // ------------- [1]. The question set and its shared list of entries -------------
        QuestionSet questionSet = QuestionSet.create(partId, qs.title(), qs.instruction(), qs.orderNo(), qs.content(),
                qs.audioObjectKey(), qs.imageObjectKey(), qs.sourceQuestionSetId());
        rows.questionSets.add(questionSet);
        Map<String, UUID> setOptionByLabel = new HashMap<>();
        for (SetOptionCommand o : qs.setOptions()) {
            QuestionSetOption entry = QuestionSetOption.create(questionSet.getId(), o.label().strip(), o.content(),
                    o.orderNo());
            rows.setOptions.add(entry);
            setOptionByLabel.put(entry.getLabel(), entry.getId());
        }

        // ------------- [2]. Its questions, which point into that list by label -------------
        qs.questions().forEach(q -> addQuestion(rows, questionSet.getId(), q, setOptionByLabel));
    }

    private static void addQuestion(ContentRows rows, UUID questionSetId, QuestionCommand q,
            Map<String, UUID> setOptionByLabel) {
        // ------------- [1]. The question itself -------------
        Question question = Question.create(questionSetId, q.questionType(), q.content(), q.difficultyLevel(),
                q.skillType(), q.questionCategory(), q.orderNo(), q.maxRawScore(), q.explanation(),
                q.sourceQuestionId(), q.rubricNotes(), q.sampleAnswer(), q.minimumWords(), q.taskType());
        rows.questions.add(question);

        // ------------- [2]. Its answer key: options, accepted answers or matching entries -------------
        q.options().forEach(o -> rows.options
                .add(QuestionOption.create(question.getId(), o.content(), o.orderNo(), o.correct(), o.explanation())));
        q.acceptedAnswers().forEach(a -> rows.acceptedAnswers.add(
                QuestionAcceptedAnswer.create(question.getId(), a.text().strip(), a.caseSensitive(), a.orderNo())));
        q.matchingLabels().forEach(label -> rows.matchingAnswers
                .add(QuestionMatchingAnswer.of(question.getId(), setOptionByLabel.get(label.strip()))));
    }

    private static final class ContentRows {
        final List<ExamSection> sections = new ArrayList<>();
        final List<SectionPart> parts = new ArrayList<>();
        final List<QuestionSet> questionSets = new ArrayList<>();
        final List<QuestionSetOption> setOptions = new ArrayList<>();
        final List<Question> questions = new ArrayList<>();
        final List<QuestionOption> options = new ArrayList<>();
        final List<QuestionAcceptedAnswer> acceptedAnswers = new ArrayList<>();
        final List<QuestionMatchingAnswer> matchingAnswers = new ArrayList<>();
    }

    public void validateContent(UpdateExamContentCommand command) {
        validateContentTree(command.examId(), command.sections());
    }

    private void validateContentTree(UUID examId, List<SectionCommand> sections) {
        String prefix = examId + "/";
        requireUniqueOrderNo("section", sections, SectionCommand::orderNo);
        for (SectionCommand section : sections) {
            requireUniqueOrderNo("part", section.parts(), PartCommand::orderNo);
            for (PartCommand part : section.parts()) {
                validatePart(prefix, section.sectionType(), part);
            }
        }
    }

    private static void validatePart(String prefix, SectionType sectionType, PartCommand part) {
        requireOwnedKey(prefix, part.audioObjectKey());
        requireOwnedKey(prefix, part.imageObjectKey());
        requireUniqueOrderNo("question set", part.questionSets(), QuestionSetCommand::orderNo);
        part.questionSets().forEach(questionSet -> validateQuestionSet(prefix, sectionType, questionSet));
    }

    private static void validateQuestionSet(String prefix, SectionType sectionType, QuestionSetCommand questionSet) {
        // ------------- [1]. Media keys and order numbers -------------
        requireOwnedKey(prefix, questionSet.audioObjectKey());
        requireOwnedKey(prefix, questionSet.imageObjectKey());
        requireUniqueOrderNo("question", questionSet.questions(), QuestionCommand::orderNo);
        requireUniqueOrderNo("list entry", questionSet.setOptions(), SetOptionCommand::orderNo);

        // ------------- [2]. The shared list: one entry per label -------------
        Set<String> labels = new HashSet<>();
        for (SetOptionCommand entry : questionSet.setOptions()) {
            if (!labels.add(entry.label().strip())) {
                throw new BadRequestException("DUPLICATE_SET_OPTION_LABEL",
                        "Two entries of a question set's list share the label %s".formatted(entry.label().strip()));
            }
        }

        // ------------- [3]. Each question, against that list -------------
        questionSet.questions().forEach(question -> validateQuestion(sectionType, question, labels));
    }

    private static void validateQuestion(SectionType sectionType, QuestionCommand question, Set<String> setLabels) {
        // ------------- [1]. Type fits the section; the entity checks its own fields -------------
        requireQuestionTypeFitsSection(sectionType, question.questionType());
        // Built only to run the entity's invariants before any row is deleted; the real row is made in createContent.
        Question.create(UUID.randomUUID(), question.questionType(), question.content(), question.difficultyLevel(),
                question.skillType(), question.questionCategory(), question.orderNo(), question.maxRawScore(),
                question.explanation(), question.sourceQuestionId(), question.rubricNotes(), question.sampleAnswer(),
                question.minimumWords(), question.taskType());

        // ------------- [2]. Answer key: order numbers and the shape its type allows -------------
        requireUniqueOrderNo("option", question.options(), OptionCommand::orderNo);
        requireUniqueOrderNo("accepted answer", question.acceptedAnswers(), AcceptedAnswerCommand::orderNo);
        requireAnswerShape(question);

        // ------------- [3]. Matching labels: no repeats, each one an entry of the set's list -------------
        List<String> labels = question.matchingLabels().stream().map(String::strip).toList();
        if (new HashSet<>(labels).size() != labels.size()) {
            throw new BadRequestException("DUPLICATE_MATCHING_LABEL",
                    "A matching question names the same list entry twice");
        }
        for (String label : labels) {
            if (!setLabels.contains(label)) {
                throw new BadRequestException("MATCHING_LABEL_NOT_IN_SET",
                        "Label %s is not an entry of this question set's list".formatted(label));
            }
        }
    }

    private static <T> void requireUniqueOrderNo(String level, List<T> items, ToIntFunction<T> orderNo) {
        long distinctCount = items.stream().mapToInt(orderNo).distinct().count();
        if (distinctCount != items.size()) {
            throw new BadRequestException("DUPLICATE_ORDER_NO",
                    "Two %ss under the same parent share an order_no".formatted(level));
        }
    }

    private static void requireQuestionTypeFitsSection(SectionType sectionType, QuestionType questionType) {
        boolean fits = switch (sectionType) {
            case WRITING -> questionType == QuestionType.WRITTEN_RESPONSE;
            case SPEAKING -> questionType == QuestionType.SPOKEN_RESPONSE;
            case LISTENING, READING -> !questionType.isProductive();
        };
        if (!fits) {
            throw new BadRequestException("QUESTION_TYPE_NOT_IN_SECTION",
                    "A %s question cannot be placed in a %s section".formatted(questionType, sectionType));
        }
    }

    private static void requireAnswerShape(QuestionCommand question) {
        // ------------- [1]. A written or spoken response has no answer key -------------
        if (question.questionType().isProductive() && (!question.options().isEmpty()
                || !question.acceptedAnswers().isEmpty() || !question.matchingLabels().isEmpty())) {
            throw new BadRequestException("RESPONSE_QUESTION_HAS_ANSWER_KEY",
                    "A written or spoken response is graded against a rubric; remove its options, accepted answers and matching labels");
        }
        // ------------- [2]. Options, matching labels and accepted answers each fit one question type -------------
        boolean typed = question.questionType() == QuestionType.TEXT_ENTRY;
        boolean matched = question.questionType() == QuestionType.MATCHING;
        if (typed && !question.options().isEmpty()) {
            throw new BadRequestException("TEXT_QUESTION_HAS_OPTIONS",
                    "A text-entry question is answered by typing; remove its options");
        }
        if (matched && !question.options().isEmpty()) {
            throw new BadRequestException("MATCHING_QUESTION_HAS_OPTIONS",
                    "A matching question chooses from its question set's list; remove its own options");
        }
        if (!matched && !question.matchingLabels().isEmpty()) {
            throw new BadRequestException("CHOICE_QUESTION_HAS_MATCHING_LABELS",
                    "Only a matching question names an entry of the set's list as its answer");
        }
        if (!typed && !question.acceptedAnswers().isEmpty()) {
            throw new BadRequestException("CHOICE_QUESTION_HAS_ACCEPTED_ANSWERS",
                    "Only a text-entry question has accepted answers");
        }
    }

    private static void requireOwnedKey(String prefix, String objectKey) {
        if (objectKey != null && (!objectKey.startsWith(prefix) || objectKey.startsWith(prefix + "incoming/"))) {
            throw new BadRequestException("MEDIA_KEY_NOT_IN_EXAM",
                    "Media key %s does not belong to this exam".formatted(objectKey));
        }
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

    private Exam requireExam(UUID examId) {
        return examRepo.findById(examId).orElseThrow(() -> examNotFound(examId));
    }

    private static NotFoundException examNotFound(UUID examId) {
        return new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(examId));
    }
}
