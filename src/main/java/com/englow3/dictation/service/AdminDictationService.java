package com.englow3.dictation.service;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.dictation.dto.command.AddDictationSentencesCommand.NewSentence;
import com.englow3.dictation.dto.command.AddDictationSentencesCommand;
import com.englow3.dictation.dto.command.CreateDictationLessonCommand;
import com.englow3.dictation.dto.command.SaveAuthoringCommand;
import com.englow3.dictation.dto.result.AuthoringResult;
import com.englow3.dictation.dto.result.ContentReviewResult;
import com.englow3.dictation.dto.result.DictationImportResult;
import com.englow3.dictation.dto.result.DictationLessonSummaryResult;
import com.englow3.dictation.entity.DictationLesson;
import com.englow3.dictation.entity.DictationLessonStatus;
import com.englow3.dictation.entity.DictationSentence;
import com.englow3.dictation.helper.DictationImport;
import com.englow3.dictation.helper.DictationScorer;
import com.englow3.dictation.repository.DictationLessonRepository;
import com.englow3.dictation.repository.DictationSentenceRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.security.Roles;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;

@Service
@RequiredArgsConstructor
public class AdminDictationService {

    private final DictationLessonRepository lessonRepo;
    private final DictationSentenceRepository sentenceRepo;
    private final UserDirectory userDirectory;
    private final AuthoringDrafts authoringDrafts;
    private final CurrentUser currentUser;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final PresignedUrlResolver presignedUrls;
    @Value("${app.storage.learning-bucket}")
    private String learningBucket;

    @Transactional
    public DictationLessonSummaryResult create(CreateDictationLessonCommand command) {
        if (lessonRepo.existsBySlug(command.slug())) {
            throw new ConflictException("DICTATION_LESSON_SLUG_TAKEN",
                    "A lesson already uses the slug %s".formatted(command.slug()));
        }

        DictationLesson lesson = lessonRepo.save(DictationLesson.draft(command.slug(), command.title(), command.topic(),
                command.targetLevel(), userDirectory.requireCurrentUserId(), clock.instant()));
        lesson.prepareFor(command.certificateType());
        return summaryOf(lesson);
    }

    @Transactional
    public DictationLessonSummaryResult addSentences(AddDictationSentencesCommand command) {
        // ------------- [1]. Lock the lesson and check sentences may still be added -------------
        DictationLesson lesson = requireLessonForUpdate(command.lessonId());
        lesson.requireAppendable(currentUser.hasRole(Roles.ADMIN));
        lesson.touchContent(clock.instant());
        // ------------- [2]. Append them after the last sentence -------------
        int nextOrderNo = Math.toIntExact(sentenceRepo.countByDictationLessonId(lesson.getId())) + 1;

        List<DictationSentence> sentences = new ArrayList<>();
        for (NewSentence source : command.sentences()) {
            sentences.add(DictationSentence.of(lesson.getId(), nextOrderNo++, source.text(), source.translationVi(),
                    source.audioObjectKey(), source.audioDurationSeconds(), DictationScorer.words(source.text()).size(),
                    source.hintFirstLetters(), source.hintRevealWord(), source.hintPartialTranscript()));
        }
        sentenceRepo.saveAll(sentences);

        return summaryOf(lesson);
    }

    @Transactional(readOnly = true)
    public DictationImportResult validateImport(String json) {
        return DictationImportResult.of(DictationImport.read(objectMapper, json), false);
    }

    @Transactional
    public DictationImportResult importLessons(String json) {
        // ------------- [1]. Read the file -------------
        DictationImport.Report report = DictationImport.read(objectMapper, json);
        UUID authorId = userDirectory.requireCurrentUserId();
        List<DictationImport.Rejection> skipped = new ArrayList<>(report.rejections());
        List<DictationImport.Lesson> stored = new ArrayList<>();

        // ------------- [2]. Store each lesson whose slug is new; the rest are reported as skipped -------------
        int index = 0;
        for (DictationImport.Lesson lesson : report.lessons()) {
            index++;
            if (lessonRepo.existsBySlug(lesson.slug())) {
                skipped.add(new DictationImport.Rejection(index, lesson.slug(), "Already imported"));
                continue;
            }
            store(lesson, authorId);
            stored.add(lesson);
        }

        return DictationImportResult.of(new DictationImport.Report(List.copyOf(stored), List.copyOf(skipped)), true);
    }

    private void store(DictationImport.Lesson lesson, UUID authorId) {
        DictationLesson saved = lessonRepo.save(DictationLesson.draft(lesson.slug(), lesson.title(), lesson.topic(),
                lesson.targetLevel(), authorId, clock.instant()));

        List<DictationSentence> sentences = new ArrayList<>();
        int orderNo = 1;
        for (DictationImport.Segment segment : lesson.segments()) {
            sentences.add(DictationSentence.of(saved.getId(), orderNo++, segment.text(), segment.translationVi(),
                    lesson.audioObjectKey(), lesson.durationSeconds(), DictationScorer.words(segment.text()).size(),
                    null, null, null, segment.startMs(), segment.endMs()));
        }
        sentenceRepo.saveAll(sentences);
    }

    @Transactional(readOnly = true)
    public Page<ContentReviewResult> searchForAuthoring(DictationLessonStatus status, String title, Pageable pageable) {
        UUID scope = userDirectory.authoringScope();
        Page<DictationLesson> page = scope == null ? lessonRepo.searchForAuthoring(status, title, pageable)
                : lessonRepo.searchVisibleForAuthoring(status, title, scope, pageable);
        Map<UUID, Long> counts = sentenceRepo
                .countByLessonIds(page.getContent().stream().map(DictationLesson::getId).toList());

        return page.map(lesson -> ContentReviewResult.of(lesson, counts.getOrDefault(lesson.getId(), 0L)));
    }

    @Transactional
    public ContentReviewResult publish(UUID lessonId) {
        DictationLesson lesson = requireLessonForUpdate(lessonId);
        lesson.publish(sentenceRepo.countByDictationLessonId(lessonId), clock.instant());
        authoringDrafts.discardAll(DraftContentType.DICTATION_LESSON, lessonId);
        return reviewStateOf(lesson);
    }

    @Transactional
    public ContentReviewResult submitForReview(UUID lessonId) {
        DictationLesson lesson = requireLessonForUpdate(lessonId);
        lesson.submitForReview(sentenceRepo.countByDictationLessonId(lessonId), clock.instant());
        authoringDrafts.discardAll(DraftContentType.DICTATION_LESSON, lessonId);

        return reviewStateOf(lesson);
    }

    @Transactional
    public ContentReviewResult approve(UUID lessonId) {
        DictationLesson lesson = requireLessonForUpdate(lessonId);
        lesson.approve(userDirectory.requireCurrentUserId(), sentenceRepo.countByDictationLessonId(lessonId),
                clock.instant());

        return reviewStateOf(lesson);
    }

    @Transactional
    public ContentReviewResult reject(UUID lessonId, String note) {
        DictationLesson lesson = requireLessonForUpdate(lessonId);
        lesson.reject(userDirectory.requireCurrentUserId(), note, clock.instant());

        return reviewStateOf(lesson);
    }

    @Transactional
    public ContentReviewResult restore(UUID lessonId) {
        DictationLesson lesson = requireLessonForUpdate(lessonId);
        lesson.restore();
        return reviewStateOf(lesson);
    }

    @Transactional
    public ContentReviewResult archive(UUID lessonId) {
        DictationLesson lesson = requireLessonForUpdate(lessonId);
        lesson.archive();
        authoringDrafts.discardAll(DraftContentType.DICTATION_LESSON, lessonId);
        return reviewStateOf(lesson);
    }

    private ContentReviewResult reviewStateOf(DictationLesson lesson) {
        return ContentReviewResult.of(lesson, sentenceRepo.countByDictationLessonId(lesson.getId()));
    }

    private DictationLessonSummaryResult summaryOf(DictationLesson lesson) {
        List<DictationSentence> sentences = sentenceRepo.findByDictationLessonIdOrderByOrderNo(lesson.getId());
        return DictationLessonSummaryResult.of(lesson, sentences.size(), 0L,
                sentences.stream().mapToInt(DictationSentence::getAudioDurationSeconds).sum(), null);
    }

    @Transactional(readOnly = true)
    public AuthoringResult authoringDetail(UUID id) {
        var item = requireLesson(id);
        return new AuthoringResult(id, item.getVersion(), item.getStatus().name(), item.getReview().getReviewNote(),
                new CreateDictationLessonCommand(item.getSlug(), item.getTitle(), item.getTopic(),
                        item.getTargetLevel(), item.getCertificateType()),
                sentenceRepo.findByDictationLessonIdOrderByOrderNo(id).stream()
                        .map(c -> new SaveAuthoringCommand.Sentence(c.getText(), c.getTranslationVi(),
                                c.getAudioObjectKey(), c.getAudioDurationSeconds(), c.getHintFirstLetters(),
                                c.getHintRevealWord(), c.getHintPartialTranscript(), c.getAudioStartMs(),
                                c.getAudioEndMs()))
                        .toList(),
                mediaUrls(id));
    }

    private Map<String, String> mediaUrls(UUID id) {
        return sentenceRepo.findByDictationLessonIdOrderByOrderNo(id).stream().map(c -> c.getAudioObjectKey())
                .filter(Objects::nonNull).filter(k -> !k.isBlank()).distinct().collect(Collectors.toMap(
                        Function.identity(), key -> presignedUrls.resolve(learningBucket, key, Duration.ofHours(1))));
    }

    @Transactional
    public AuthoringResult saveAuthoring(SaveAuthoringCommand command) {
        // ------------- [1]. Create a new lesson, or lock and update one at the editor's version -------------
        UUID id = command.id();
        if (id == null) {
            id = create(command.metadata()).id();
        } else {
            if (command.version() == null) {
                throw new BadRequestException("CONTENT_VERSION_REQUIRED", "A version is required when editing");
            }
            var item = requireLessonForUpdate(id);
            if (lessonRepo.existsBySlugAndIdNot(command.metadata().slug(), id)) {
                throw new ConflictException("CONTENT_SLUG_TAKEN", "Another item uses this slug");
            }
            item.updateDraft(command.metadata(), command.version(), clock.instant());
            lessonRepo.flush();
        }
        // ------------- [2]. Replace all of its sentences -------------
        sentenceRepo.deleteAllInBatch(sentenceRepo.findByDictationLessonIdOrderByOrderNo(id));
        int order = 1;
        var rows = new ArrayList<DictationSentence>();
        for (var c : command.sentences()) {
            rows.add(DictationSentence.of(id, order++, c.text(), c.translationVi(), c.audioObjectKey(),
                    c.audioDurationSeconds(), DictationScorer.words(c.text()).size(), c.hintFirstLetters(),
                    c.hintRevealWord(), c.hintPartialTranscript(), c.audioStartMs(), c.audioEndMs()));
        }
        sentenceRepo.saveAll(rows);
        lessonRepo.flush();
        // ------------- [3]. Drop the author's autosave draft, which this save has made obsolete -------------
        authoringDrafts.discard(DraftContentType.DICTATION_LESSON, command.id(), userDirectory.requireCurrentUserId());
        // ------------- [4]. Return the fresh state -------------
        return authoringDetail(id);
    }

    private DictationLesson requireLesson(UUID lessonId) {
        return checked(lessonRepo.findById(lessonId), lessonId);
    }

    private DictationLesson requireLessonForUpdate(UUID lessonId) {
        return checked(lessonRepo.findByIdForUpdate(lessonId), lessonId);
    }

    private DictationLesson checked(Optional<DictationLesson> found, UUID lessonId) {
        DictationLesson lesson = found
                .orElseThrow(() -> new NotFoundException("No dictation lesson with id %s".formatted(lessonId)));
        if (lesson.getStatus() != DictationLessonStatus.PUBLISHED)
            userDirectory.requireAuthorAccess(lesson.getCreatedByUserId());
        return lesson;
    }
}
