package com.englow3.quiz.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.quiz.entity.QuizAttempt;
import com.englow3.quiz.entity.QuizAttemptStatus;

import jakarta.persistence.LockModeType;

public interface QuizAttemptRepository extends JpaRepository<QuizAttempt, UUID> {

    Optional<QuizAttempt> findFirstByUserIdAndQuizIdAndStatusOrderByStartedAtDesc(UUID userId, UUID quizId,
            QuizAttemptStatus status);

    /** A learner's best score and scored-attempt count for one catalogue page, in one query. */
    @Query("""
            select a.quizId, max(a.scorePercentage), count(a)
              from QuizAttempt a
             where a.userId = :userId and a.quizId in :quizIds
               and a.status = :status
             group by a.quizId
            """)
    List<Object[]> findScoredStatsByQuizIds(@Param("userId") UUID userId, @Param("quizIds") Collection<UUID> quizIds,
            @Param("status") QuizAttemptStatus status);

    /** Only submitted attempts appear in learner history; the quiz id and caller are both part of the scope. */
    Page<QuizAttempt> findByQuizIdAndUserIdAndStatusOrderBySubmittedAtDescIdDesc(UUID quizId, UUID userId,
            QuizAttemptStatus status, Pageable pageable);

    /** Locked for submission: two submits of one attempt must not both score it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from QuizAttempt a where a.id = :id")
    Optional<QuizAttempt> findByIdForUpdate(@Param("id") UUID id);
}
