package com.englow3.dictation.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.dictation.entity.DictationAttempt;
import java.util.Optional;

public interface DictationAttemptRepository extends JpaRepository<DictationAttempt, UUID> {

    @Query("""
            select a.dictationSentenceId, max(a.accuracyPercent) from DictationAttempt a
            where a.userId = :userId and a.dictationSentenceId in :sentenceIds
            group by a.dictationSentenceId
            """)
    List<Object[]> findBestAccuracyBySentence(@Param("userId") UUID userId,
            @Param("sentenceIds") Collection<UUID> sentenceIds);

    @Query("""
            select a.dictationLessonId, max(a.attemptedAt) from DictationAttempt a
            where a.userId = :userId and a.dictationLessonId in :lessonIds
            group by a.dictationLessonId
            """)
    List<Object[]> findLastPractisedAtByLesson(@Param("userId") UUID userId,
            @Param("lessonIds") Collection<UUID> lessonIds);

    List<DictationAttempt> findTop20ByUserIdOrderByAttemptedAtDesc(UUID userId);

    @Modifying
    @Query(value = """
            insert into dictation_attempts (id, user_id, dictation_lesson_id, dictation_sentence_id,
                                            client_submission_id, response, accuracy_percent, correct_word_count,
                                            total_word_count, completed, attempted_at)
            values (:#{#attempt.id}, :#{#attempt.userId}, :#{#attempt.dictationLessonId},
                    :#{#attempt.dictationSentenceId}, :#{#attempt.clientSubmissionId}, :#{#attempt.response},
                    :#{#attempt.accuracyPercent}, :#{#attempt.correctWordCount}, :#{#attempt.totalWordCount},
                    :#{#attempt.completed}, :#{#attempt.attemptedAt})
            on conflict (user_id, client_submission_id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(@Param("attempt") DictationAttempt attempt);

    Optional<DictationAttempt> findByUserIdAndClientSubmissionId(UUID userId, UUID clientSubmissionId);

    long countByUserIdAndAttemptedAtGreaterThanEqual(UUID userId, Instant from);
}
