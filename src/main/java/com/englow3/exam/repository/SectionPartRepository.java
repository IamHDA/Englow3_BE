package com.englow3.exam.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.exam.entity.SectionPart;

public interface SectionPartRepository extends JpaRepository<SectionPart, UUID> {

    @Modifying
    @Query("delete from SectionPart p where p.examSectionId in (select s.id from ExamSection s where s.examId = :examId)")
    void deleteAllForExam(@Param("examId") UUID examId);
}
