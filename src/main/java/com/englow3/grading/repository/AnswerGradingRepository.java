package com.englow3.grading.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.grading.entity.AnswerGrading;

import jakarta.persistence.LockModeType;

public interface AnswerGradingRepository extends JpaRepository<AnswerGrading, UUID> {

    @Query(value = "select cast(pg_advisory_xact_lock(hashtextextended(:answer, 1)) as text)", nativeQuery = true)
    String lockAnswer(@Param("answer") String answer);

    Optional<AnswerGrading> findFirstByAnswerIdOrderByRevisionDesc(UUID answerId);

    List<AnswerGrading> findByAnswerIdIn(Collection<UUID> answerIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from AnswerGrading g where g.id=:id")
    Optional<AnswerGrading> lockById(@Param("id") UUID id);
}
