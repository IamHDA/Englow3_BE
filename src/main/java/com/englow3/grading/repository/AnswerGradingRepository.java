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

    Optional<AnswerGrading> findFirstByAnswerIdOrderByRevisionDesc(UUID answerId);

    List<AnswerGrading> findByAnswerIdIn(Collection<UUID> answerIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from AnswerGrading g where g.id=:id")
    Optional<AnswerGrading> lockById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from AnswerGrading g where g.answerId=:answerId and g.revision="
            + "(select max(l.revision) from AnswerGrading l where l.answerId=:answerId)")
    Optional<AnswerGrading> lockLatestByAnswerId(@Param("answerId") UUID answerId);
}
