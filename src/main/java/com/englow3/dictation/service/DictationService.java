package com.englow3.dictation.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.dictation.dto.command.SubmitDictationCommand;
import com.englow3.dictation.dto.result.DictationLessonDetailResult;
import com.englow3.dictation.dto.result.DictationLessonSummaryResult;
import com.englow3.dictation.dto.result.DictationSentenceResult;
import com.englow3.dictation.dto.result.DictationSubmissionResult;
import com.englow3.dictation.entity.DictationAttempt;
import com.englow3.dictation.entity.DictationLesson;
import com.englow3.dictation.entity.DictationLessonStatus;
import com.englow3.dictation.entity.DictationSentence;
import com.englow3.dictation.helper.DictationScorer;
import com.englow3.dictation.repository.DictationAttemptRepository;
import com.englow3.dictation.repository.DictationLessonRepository;
import com.englow3.dictation.repository.DictationSentenceRepository;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;

@Service
public class DictationService {

    private final DictationLessonRepository lessonRepo;
    private final DictationSentenceRepository sentenceRepo;
    private final DictationAttemptRepository attemptRepo;
    private final UserDirectory userDirectory;
    private final PresignedUrlResolver presignedUrls;
    private final Clock clock;
    private final String learningBucket;
    private final Duration mediaUrlTtl;

    public DictationService(DictationLessonRepository lessonRepo, DictationSentenceRepository sentenceRepo,
            DictationAttemptRepository attemptRepo, UserDirectory userDirectory, PresignedUrlResolver presignedUrls,
            Clock clock, @Value("${app.storage.learning-bucket}") String learningBucket,
            @Value("${app.storage.learning-media-url-ttl:PT3H}") Duration mediaUrlTtl) {
        this.lessonRepo = lessonRepo;
        this.sentenceRepo = sentenceRepo;
        this.attemptRepo = attemptRepo;
        this.userDirectory = userDirectory;
        this.presignedUrls = presignedUrls;
        this.clock = clock;
        this.learningBucket = learningBucket;
        this.mediaUrlTtl = mediaUrlTtl;
    }

    @Transactional(readOnly = true)
    public Page<DictationLessonSummaryResult> searchPublished(String topic, String title, Pageable pageable) {
        // ------------- [1]. One page of published lessons -------------
        UUID userId = userDirectory.requireCurrentUserId();
        Page<DictationLesson> page = lessonRepo.searchByStatus(DictationLessonStatus.PUBLISHED, topic, title, pageable);

        // ------------- [2]. Their sentences, the learner's best scores and last practice -------------
        List<UUID> lessonIds = page.getContent().stream().map(DictationLesson::getId).toList();
        List<DictationSentence> allSentences = lessonIds.isEmpty() ? List.of()
                : sentenceRepo.findByDictationLessonIdInOrderByOrderNo(lessonIds);
        Map<UUID, List<DictationSentence>> sentencesByLesson = allSentences.stream()
                .collect(Collectors.groupingBy(DictationSentence::getDictationLessonId));
        Map<UUID, BigDecimal> best = bestAccuracyFor(userId, allSentences);
        Map<UUID, Instant> lastPractised = lastPractisedFor(userId, lessonIds);

        // ------------- [3]. Per lesson: how many sentences are cleared -------------
        return page.map(lesson -> {
            List<DictationSentence> sentences = sentencesByLesson.getOrDefault(lesson.getId(), List.of());
            long completed = sentences.stream().map(sentence -> best.get(sentence.getId()))
                    .filter(DictationScorer::cleared).count();
            return DictationLessonSummaryResult.of(lesson, sentences.size(), completed, totalDuration(sentences),
                    lastPractised.get(lesson.getId()));
        });
    }

    @Transactional(readOnly = true)
    public DictationLessonDetailResult lessonDetail(UUID lessonId) {
        // ------------- [1]. The published lesson and the learner's best score per sentence -------------
        UUID userId = userDirectory.requireCurrentUserId();
        DictationLesson lesson = requirePublished(lessonId);
        List<DictationSentence> sentences = sentenceRepo.findByDictationLessonIdOrderByOrderNo(lessonId);
        Map<UUID, BigDecimal> best = bestAccuracyFor(userId, sentences);

        // ------------- [2]. Each sentence with a signed audio link -------------
        return new DictationLessonDetailResult(
                DictationLessonSummaryResult.of(lesson, sentences.size(), completedCount(userId, sentences),
                        totalDuration(sentences), lastPractisedFor(userId, List.of(lessonId)).get(lessonId)),
                sentences.stream().map(sentence -> new DictationSentenceResult(sentence.getId(), sentence.getOrderNo(),
                        sentence.getText(), sentence.getTranslationVi(),
                        presignedUrls.resolve(learningBucket, sentence.getAudioObjectKey(), mediaUrlTtl),
                        sentence.getAudioDurationSeconds(), sentence.getHintWordCount(), sentence.getHintFirstLetters(),
                        sentence.getHintRevealWord(), sentence.getHintPartialTranscript(), sentence.getAudioStartMs(),
                        sentence.getAudioEndMs(), best.get(sentence.getId()))).toList());
    }

    @Transactional
    public DictationSubmissionResult submit(SubmitDictationCommand command) {
        // ------------- [1]. A sentence of a published lesson -------------
        UUID userId = userDirectory.requireCurrentUserId();
        DictationSentence sentence = sentenceRepo.findById(command.sentenceId())
                .orElseThrow(() -> new NotFoundException("DICTATION_SENTENCE_NOT_FOUND",
                        "No dictation sentence with id %s".formatted(command.sentenceId())));
        requirePublished(sentence.getDictationLessonId());

        // ------------- [2]. Score the answer -------------
        String response = command.response() == null ? "" : command.response();
        DictationScorer.Score score = DictationScorer.score(sentence.getText(), response);

        // ------------- [3]. Save it once per submission id; a resent id must carry the same answer -------------
        DictationAttempt attempt = DictationAttempt.of(userId, sentence.getDictationLessonId(), sentence.getId(),
                response, score.accuracyPercent(), score.correctWordCount(), score.totalWordCount(), clock.instant(),
                command.submissionId());
        if (command.submissionId() == null) {
            attemptRepo.save(attempt);
        } else if (attemptRepo.insertIfAbsent(attempt) == 0) {
            DictationAttempt existing = attemptRepo.findByUserIdAndClientSubmissionId(userId, command.submissionId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent dictation attempt disappeared"));
            if (!existing.getDictationSentenceId().equals(sentence.getId())
                    || !existing.getResponse().equals(response)) {
                throw new ConflictException("DICTATION_SUBMISSION_ID_REUSED",
                        "A submission id can only be used for the same sentence and answer");
            }
            score = new DictationScorer.Score(existing.getAccuracyPercent(), existing.getCorrectWordCount(),
                    existing.getTotalWordCount());
        }

        // ------------- [4]. Return the score -------------
        return new DictationSubmissionResult(sentence.getId(), sentence.getText(), sentence.getTranslationVi(),
                response, score.accuracyPercent(), score.correctWordCount(), score.totalWordCount(),
                DictationScorer.cleared(score.accuracyPercent()));
    }

    private long completedCount(UUID userId, List<DictationSentence> sentences) {
        return bestAccuracyFor(userId, sentences).values().stream().filter(DictationScorer::cleared).count();
    }

    private static int totalDuration(List<DictationSentence> sentences) {
        return sentences.stream().mapToInt(DictationSentence::getAudioDurationSeconds).sum();
    }

    private Map<UUID, BigDecimal> bestAccuracyFor(UUID userId, List<DictationSentence> sentences) {
        if (sentences.isEmpty()) {
            return Map.of();
        }
        return attemptRepo.findBestAccuracyBySentence(userId, sentences.stream().map(DictationSentence::getId).toList())
                .stream().collect(Collectors.toMap(row -> (UUID) row[0], row -> (BigDecimal) row[1]));
    }

    private Map<UUID, Instant> lastPractisedFor(UUID userId, Collection<UUID> lessonIds) {
        if (lessonIds.isEmpty()) {
            return Map.of();
        }
        return attemptRepo.findLastPractisedAtByLesson(userId, lessonIds).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (Instant) row[1]));
    }

    private DictationLesson requirePublished(UUID lessonId) {
        return lessonRepo.findById(lessonId).filter(lesson -> lesson.getStatus() == DictationLessonStatus.PUBLISHED)
                .orElseThrow(() -> new NotFoundException("DICTATION_LESSON_NOT_FOUND",
                        "No published dictation lesson with id %s".formatted(lessonId)));
    }
}
