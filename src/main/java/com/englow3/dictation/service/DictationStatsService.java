package com.englow3.dictation.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.dictation.dto.result.DictationStatsResult;
import com.englow3.dictation.dto.result.MistakeQueueResult;
import com.englow3.dictation.dto.result.MistakeSentenceResult;
import com.englow3.dictation.helper.DictationScorer;
import com.englow3.dictation.helper.MissedWordCounter;
import com.englow3.dictation.helper.StudyStreak;
import com.englow3.dictation.query.DictationStatsQuery;
import com.englow3.shared.persistence.ParallelReads;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.UserDirectory;

@Service
public class DictationStatsService {

    private static final int DIFFICULT_SENTENCE_LIMIT = 10;
    private static final int MISSED_WORD_LIMIT = 12;
    private static final int HISTORY_LIMIT = 20;

    private static final int MISSED_WORD_SAMPLE = 200;

    private static final int STREAK_LOOKBACK_DAYS = 365;

    private static final int MISTAKE_QUEUE_LIMIT = 10;

    private final DictationStatsQuery statsQuery;
    private final UserDirectory userDirectory;
    private final ParallelReads reads;
    private final PresignedUrlResolver presignedUrls;
    private final Clock clock;
    private final StudyCalendar calendar;
    private final String learningBucket;
    private final Duration mediaUrlTtl;

    public DictationStatsService(DictationStatsQuery statsQuery, UserDirectory userDirectory, ParallelReads reads,
            PresignedUrlResolver presignedUrls, @Value("${app.storage.learning-bucket}") String learningBucket,
            @Value("${app.storage.learning-media-url-ttl:PT3H}") Duration mediaUrlTtl, Clock clock,
            StudyCalendar calendar) {
        this.statsQuery = statsQuery;
        this.userDirectory = userDirectory;
        this.reads = reads;
        this.presignedUrls = presignedUrls;
        this.clock = clock;
        this.calendar = calendar;
        this.learningBucket = learningBucket;
        this.mediaUrlTtl = mediaUrlTtl;
    }

    public DictationStatsResult statsFor(int periodDays) {
        // ------------- [1]. The period to look at -------------
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        LocalDate today = calendar.today();
        Instant from = now.minus(periodDays, ChronoUnit.DAYS);

        // ------------- [2]. Run every query in parallel -------------
        var attempts = reads.fork(() -> statsQuery.recentAttemptTexts(userId, from, MISSED_WORD_SAMPLE));
        var practiceDays = reads
                .fork(() -> statsQuery.practiceDays(userId, now.minus(STREAK_LOOKBACK_DAYS, ChronoUnit.DAYS)));
        var lessonsCompleted = reads
                .fork(() -> statsQuery.lessonsCompleted(userId, DictationScorer.COMPLETION_THRESHOLD));
        var averageAccuracy = reads.fork(() -> statsQuery.averageAccuracy(userId, from));
        var listeningSeconds = reads.fork(() -> statsQuery.listeningSeconds(userId, from));
        var sentencesPractised = reads.fork(() -> statsQuery.sentencesPractised(userId, from));
        var accuracyByDay = reads.fork(() -> statsQuery.accuracyByDay(userId, from));
        var difficultSentences = reads.fork(() -> statsQuery.difficultSentences(userId, DIFFICULT_SENTENCE_LIMIT));
        var history = reads.fork(() -> statsQuery.history(userId, HISTORY_LIMIT));

        // ------------- [3]. Derive the streak and the missed words, then assemble -------------
        List<String[]> attemptPairs = attempts.get().stream()
                .map(attempt -> new String[] { attempt.expected(), attempt.actual() }).toList();

        return new DictationStatsResult(periodDays, lessonsCompleted.get(), averageAccuracy.get(),
                listeningSeconds.get(), sentencesPractised.get(), StudyStreak.count(practiceDays.get(), today),
                accuracyByDay.get(), MissedWordCounter.count(attemptPairs, MISSED_WORD_LIMIT), difficultSentences.get(),
                history.get());
    }

    @Transactional(readOnly = true)
    public MistakeQueueResult mistakeQueue() {
        UUID userId = userDirectory.requireCurrentUserId();

        List<MistakeSentenceResult> sentences = statsQuery
                .mistakeQueue(userId, DictationScorer.COMPLETION_THRESHOLD, MISTAKE_QUEUE_LIMIT).stream()
                .map(sentence -> new MistakeSentenceResult(sentence.sentenceId(),
                        presignedUrls.resolve(learningBucket, sentence.audioObjectKey(), mediaUrlTtl),
                        sentence.audioDurationSeconds(), sentence.audioStartMs(), sentence.audioEndMs(),
                        sentence.lessonId(), sentence.lessonTitle(), sentence.bestAccuracyPercent(),
                        sentence.attemptCount(), sentence.lastResponse()))
                .toList();

        return new MistakeQueueResult(sentences);
    }
}
