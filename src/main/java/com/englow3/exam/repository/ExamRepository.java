package com.englow3.exam.repository;

import java.math.BigDecimal;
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

import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.TargetLevel;

import jakarta.persistence.LockModeType;

public interface ExamRepository extends JpaRepository<Exam, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Exam e where e.id = :id")
    Optional<Exam> findByIdForUpdate(@Param("id") UUID id);

    // cast(:title as String) in the searches below: a null title otherwise reaches Postgres
    // untyped, is inferred as bytea, and lower() fails.
    @Query("select e from Exam e where (:status is null or e.status = :status) and (:examType is null or e.examType = :examType) and (:title is null or lower(e.title) like lower(concat('%', cast(:title as String), '%'))) and (e.createdByUserId = :author or e.status = com.englow3.exam.entity.ExamStatus.PUBLISHED)")
    Page<Exam> searchVisibleForAuthoring(@Param("status") ExamStatus status, @Param("examType") ExamType examType,
            @Param("title") String title, @Param("author") UUID author, Pageable pageable);

    @Query("""
            select e from Exam e
            where (:status is null or e.status = :status)
              and (:examType is null or e.examType = :examType)
              and (:title is null or lower(e.title) like lower(concat('%', cast(:title as String), '%')))
            """)
    Page<Exam> search(@Param("status") ExamStatus status, @Param("examType") ExamType examType,
            @Param("title") String title, Pageable pageable);

    @Query("""
            select e from Exam e
            where (:status is null or e.status = :status)
              and (:examType is null or e.examType = :examType)
              and e.examType <> com.englow3.exam.entity.ExamType.LEVEL_CHECK
              and (e.certificateType is null or e.certificateType <> com.englow3.exam.entity.CertificateType.IELTS
                   or (select count(distinct s.sectionType) from ExamSection s
                        where s.examId = e.id
                          and s.sectionType in (SectionType.LISTENING, SectionType.READING, SectionType.WRITING,
                                                SectionType.SPEAKING)) = 4)
              and (:certificateType is null or e.certificateType = :certificateType)
              and (:certificateVariant is null or e.certificateVariant = :certificateVariant)
              and (:targetLevel is null or e.targetLevel = :targetLevel)
              and (:title is null or lower(e.title) like lower(concat('%', cast(:title as String), '%')))
            """)
    Page<Exam> searchCatalogue(@Param("status") ExamStatus status, @Param("examType") ExamType examType,
            @Param("certificateType") CertificateType certificateType,
            @Param("certificateVariant") CertificateVariant certificateVariant,
            @Param("targetLevel") TargetLevel targetLevel, @Param("title") String title, Pageable pageable);

    @Query("""
            select e from Exam e
            where (:status is null or e.status = :status)
              and (:examType is null or e.examType = :examType)
              and e.examType <> com.englow3.exam.entity.ExamType.LEVEL_CHECK
              and (e.certificateType is null or e.certificateType <> com.englow3.exam.entity.CertificateType.IELTS
                   or (select count(distinct s.sectionType) from ExamSection s
                        where s.examId = e.id
                          and s.sectionType in (SectionType.LISTENING, SectionType.READING, SectionType.WRITING,
                                                SectionType.SPEAKING)) = 4)
              and (:certificateType is null or e.certificateType = :certificateType)
              and (:certificateVariant is null or e.certificateVariant = :certificateVariant)
              and (:targetLevel is null or e.targetLevel = :targetLevel)
              and (:title is null or lower(e.title) like lower(concat('%', cast(:title as String), '%')))
            order by (select max(a.scorePercentage) from ExamAttempt a
                       where a.examId = e.id and a.userId = :userId
                         and a.status = com.englow3.exam.entity.ExamAttemptStatus.SCORED
                         and a.mode = com.englow3.exam.entity.ExamAttemptMode.FULL) desc nulls last,
                     function('regexp_replace', e.title, '[0-9]+$', '') asc,
                     cast(nullif(function('regexp_replace', e.title, '^.*[^0-9]', ''), '') as long) asc,
                     e.id asc
            """)
    Page<Exam> searchCatalogueByBestScore(@Param("status") ExamStatus status, @Param("examType") ExamType examType,
            @Param("certificateType") CertificateType certificateType,
            @Param("certificateVariant") CertificateVariant certificateVariant,
            @Param("targetLevel") TargetLevel targetLevel, @Param("title") String title, @Param("userId") UUID userId,
            Pageable pageable);

    @Query("select count(s) from ExamSection s where s.examId = :examId")
    long countSections(@Param("examId") UUID examId);

    @Query("""
            select count(s) from ExamSection s
             where s.examId = :examId
               and s.sectionType in (SectionType.WRITING,
                                     SectionType.SPEAKING)
            """)
    long countProductiveSections(@Param("examId") UUID examId);

    @Query("""
            select s.sectionType from ExamSection s
             where s.examId = :examId
               and s.sectionType in (SectionType.WRITING,
                                     SectionType.SPEAKING)
               and (s.timeLimitSeconds is null or s.timeLimitSeconds <= 0)
             order by s.orderNo
            """)
    List<SectionType> findProductiveSectionTypesWithoutClock(@Param("examId") UUID examId);

    @Query("""
            select count(q) from Question q, QuestionSet qs, SectionPart sp, ExamSection s
             where q.questionSetId = qs.id and qs.sectionPartId = sp.id
               and sp.examSectionId = s.id and s.examId = :examId
            """)
    long countQuestions(@Param("examId") UUID examId);

    @Query("""
            select coalesce(sum(q.maxRawScore), 0) from Question q, QuestionSet qs, SectionPart sp, ExamSection s
             where q.questionSetId = qs.id and qs.sectionPartId = sp.id
               and sp.examSectionId = s.id and s.examId = :examId
            """)
    BigDecimal sumQuestionScores(@Param("examId") UUID examId);

    @Query("""
            select s.examId, count(q)
              from Question q, QuestionSet qs, SectionPart sp, ExamSection s
             where q.questionSetId = qs.id and qs.sectionPartId = sp.id
               and sp.examSectionId = s.id and s.examId in :examIds
             group by s.examId
            """)
    List<Object[]> countQuestionsForExams(@Param("examIds") Collection<UUID> examIds);

    Optional<Exam> findFirstByExamTypeAndStatusOrderByPublishedAtDesc(ExamType examType, ExamStatus status);

    @Query("""
            select s.orderNo from ExamSection s
             where s.examId = :examId
               and s.maxRawScore <> (select coalesce(sum(q.maxRawScore), 0)
                                       from Question q, QuestionSet qs, SectionPart sp
                                      where q.questionSetId = qs.id and qs.sectionPartId = sp.id
                                        and sp.examSectionId = s.id)
             order by s.orderNo
            """)
    List<Integer> findSectionOrderNosOffTheirScale(@Param("examId") UUID examId);

    @Query("select coalesce(sum(s.maxRawScore), 0) from ExamSection s where s.examId = :examId")
    BigDecimal sumSectionScores(@Param("examId") UUID examId);
}
