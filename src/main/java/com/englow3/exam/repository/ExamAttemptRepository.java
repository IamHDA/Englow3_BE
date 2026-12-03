package com.englow3.exam.repository;

import java.time.Instant;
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

import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;

import jakarta.persistence.LockModeType;

public interface ExamAttemptRepository extends JpaRepository<ExamAttempt, UUID> {
    /** A single sitting past its clock. An attempt with a deadline is settled from its sections, never from this. */
    List<ExamAttempt> findTop50ByStatusAndExpiresAtBeforeAndDeadlineAtIsNullOrderByExpiresAtAsc(
            ExamAttemptStatus status, Instant now);

    Optional<ExamAttempt> findFirstByUserIdAndExamIdAndModeAndStatusAndStartedAtGreaterThanEqualOrderByStartedAtDesc(
            UUID userId, UUID examId, ExamAttemptMode mode, ExamAttemptStatus status, Instant since);

    Optional<ExamAttempt> findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(UUID userId, UUID examId,
            ExamAttemptMode mode, ExamAttemptStatus status);

    /**
     * The learner's best score on each of these papers, and how many times they have sat it. Batched so a page of exams
     * costs one query rather than two per row. Full attempts only: a practice of one part is not a score on the paper.
     */
    @Query("""
            select a.examId, max(a.scorePercentage), count(a)
              from ExamAttempt a
             where a.userId = :userId and a.examId in :examIds
               and a.status = ExamAttemptStatus.SCORED
               and a.mode = ExamAttemptMode.FULL
             group by a.examId
            """)
    List<Object[]> findBestScoreByExam(@Param("userId") UUID userId, @Param("examIds") Collection<UUID> examIds);

    /** Whether a paper is currently open for this learner - what the catalogue card calls "in progress". */
    @Query("""
            select a.examId from ExamAttempt a
             where a.userId = :userId and a.examId in :examIds
               and a.status = ExamAttemptStatus.IN_PROGRESS
            """)
    List<UUID> findExamIdsWithLiveAttempt(@Param("userId") UUID userId, @Param("examIds") Collection<UUID> examIds);

    /** Full sittings nobody has been at since {@code cutoff}, the longest-abandoned first. */
    @Query("""
            select a from ExamAttempt a
             where a.mode = com.englow3.exam.entity.ExamAttemptMode.FULL
               and a.status = com.englow3.exam.entity.ExamAttemptStatus.IN_PROGRESS
               and a.deadlineAt is null
               and coalesce(a.lastSeenAt, a.startedAt) < :cutoff
             order by coalesce(a.lastSeenAt, a.startedAt)
            """)
    List<ExamAttempt> findAbandoned(@Param("cutoff") java.time.Instant cutoff, Pageable pageable);

    /**
     * Open attempts over a submission window with something due: past the deadline, or with a section open past its own
     * clock. The oldest deadline first.
     */
    @Query("""
            select a.id from ExamAttempt a
             where a.status = com.englow3.exam.entity.ExamAttemptStatus.IN_PROGRESS
               and a.deadlineAt is not null
               and (a.deadlineAt <= :now
                    or exists (select s.id from AttemptSectionResult s
                                where s.examAttemptId = a.id
                                  and s.status = com.englow3.exam.entity.AttemptSectionStatus.IN_PROGRESS
                                  and s.expiresAt <= :now))
             order by a.deadlineAt
            """)
    List<UUID> findIdsDueForSweep(@Param("now") Instant now, Pageable pageable);

    /** Attempts over a submission window waiting on marks, the oldest deadline first. */
    @Query("""
            select a.id from ExamAttempt a
             where a.status = com.englow3.exam.entity.ExamAttemptStatus.AWAITING_GRADES
             order by a.deadlineAt
            """)
    List<UUID> findIdsAwaitingGrades(Pageable pageable);

    /** The learner's newest full attempt of a paper of this type, in any state. */
    @Query("""
            select a from ExamAttempt a join Exam e on e.id = a.examId
             where a.userId = :userId and a.mode = com.englow3.exam.entity.ExamAttemptMode.FULL
               and e.examType = :examType
             order by a.startedAt desc
             limit 1
            """)
    Optional<ExamAttempt> findLatestFullOfType(@Param("userId") UUID userId,
            @Param("examType") com.englow3.exam.entity.ExamType examType);

    @Query("""
            select distinct a.examId from ExamAttempt a join Exam e on e.id = a.examId
             where a.userId = :userId and a.mode = com.englow3.exam.entity.ExamAttemptMode.FULL
               and e.examType = :examType
            """)
    List<UUID> findFullExamIdsOfType(@Param("userId") UUID userId,
            @Param("examType") com.englow3.exam.entity.ExamType examType);

    /** Attempt id and owner of full attempts of this paper type scored since {@code since}, oldest first. */
    @Query("""
            select a.id, a.userId from ExamAttempt a join Exam e on e.id = a.examId
             where a.mode = com.englow3.exam.entity.ExamAttemptMode.FULL
               and a.status = com.englow3.exam.entity.ExamAttemptStatus.SCORED
               and e.examType = :examType and a.scoredAt >= :since
             order by a.scoredAt, a.id
            """)
    List<Object[]> findScoredFullSince(@Param("examType") com.englow3.exam.entity.ExamType examType,
            @Param("since") Instant since, Pageable pageable);

    /** The learner's own attempt history, newest first. */
    Page<ExamAttempt> findByUserIdOrderByStartedAtDesc(UUID userId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from ExamAttempt a where a.id = :id")
    Optional<ExamAttempt> findByIdForUpdate(@Param("id") UUID id);
}
