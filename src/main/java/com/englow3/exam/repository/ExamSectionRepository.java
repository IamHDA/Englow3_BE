package com.englow3.exam.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.SectionType;
import java.util.List;

public interface ExamSectionRepository extends JpaRepository<ExamSection, UUID> {

    @Modifying
    @Query("delete from ExamSection s where s.examId = :examId")
    void deleteAllForExam(@Param("examId") UUID examId);

    List<ExamSection> findByExamIdOrderByOrderNo(UUID examId);

    Optional<ExamSection> findFirstByExamIdAndSectionTypeOrderByOrderNo(UUID examId, SectionType sectionType);
}
