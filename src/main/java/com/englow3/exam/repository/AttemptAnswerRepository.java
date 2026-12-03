package com.englow3.exam.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.exam.entity.AttemptAnswer;

public interface AttemptAnswerRepository extends JpaRepository<AttemptAnswer, UUID> {
    List<AttemptAnswer> findByExamAttemptId(UUID examAttemptId);

    /** Which attempt an answer belongs to, without loading the answer ahead of the attempt's lock. */
    @Query("select a.examAttemptId from AttemptAnswer a where a.id = :id")
    Optional<UUID> findExamAttemptIdById(@Param("id") UUID id);
}
