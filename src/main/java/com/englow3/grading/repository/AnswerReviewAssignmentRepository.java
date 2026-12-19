package com.englow3.grading.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.englow3.grading.entity.AnswerReviewAssignment;

public interface AnswerReviewAssignmentRepository extends JpaRepository<AnswerReviewAssignment, UUID> {

    Optional<AnswerReviewAssignment> findByGradingIdAndEndedAtIsNull(UUID gradingId);
}
