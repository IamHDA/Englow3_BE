package com.englow3.exam.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.TargetLevel;

public interface ExamRepository extends JpaRepository<Exam, UUID> {
    @Query("select e from Exam e where (:status is null or e.status = :status) and (:examType is null or e.examType = :examType) and (:title is null or lower(e.title) like lower(concat('%', cast(:title as String), '%'))) and (e.createdByUserId = :author or e.status = com.englow3.exam.entity.ExamStatus.PUBLISHED)")
    Page<Exam> searchVisibleForAuthoring(@Param("status") ExamStatus status, @Param("examType") ExamType examType,
            @Param("title") String title, @Param("author") UUID author, Pageable pageable);

    /**
     * Entities rather than a projection: the row has no collection to lazy-load and one page is a handful of them, so
     * the projection would only buy a hand-written count query. ponytail: three null-guard filters inline. Move to
     * exam/query/ with composed conditions when the catalogue holds more than one certificate and filtering by type /
     * variant / level starts to mean something. The {@code cast(:title as String)} is load-bearing, not noise. Without
     * it a null title reaches Postgres as an untyped parameter, it infers {@code bytea}, and the statement dies on
     * "function lower(bytea) does not exist" - which is every unfiltered call to this list. The enum parameters need no
     * cast: each is compared to a typed column in the same expression, so Postgres infers them from that.
     * <p>
     * An IELTS paper is listed once it holds all four sections (D-EXAM-1 step 6): a Listening/Reading-only IELTS paper
     * is the component of an old full test, reached through that full test until step 7, and stays out. One correlated
     * count on {@code exam_sections} decides it; the same holds for {@link #searchCatalogueByBestScore}.
     */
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

    /**
     * The catalogue ordered by the learner's own best score on each paper, highest first, papers they have not sat
     * last, then by title the way a person counts. The order is in the query rather than in a {@code Sort}: it depends
     * on who is asking, which a sort on a column cannot say. The page is read unsorted for the same reason.
     */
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

    /**
     * The three figures {@code Exam.publish(...)} weighs, as three plain scalars. They were one projection record and
     * one round trip until the record turned out to be the only reason a persistence type crossed into the service, and
     * the only reason this file carried a constructor expression naming its own nested class. Publishing is a rare
     * admin action; two extra round trips buy back a type nobody needed.
     */
    @Query("select count(s) from ExamSection s where s.examId = :examId")
    long countSections(@Param("examId") UUID examId);

    /**
     * Writing and Speaking sections, which are marked after the sitting: a paper holding one needs a submission window
     * to be sent for review or published ({@code Exam.publish(...)}).
     */
    @Query("""
            select count(s) from ExamSection s
             where s.examId = :examId
               and s.sectionType in (SectionType.WRITING,
                                     SectionType.SPEAKING)
            """)
    long countProductiveSections(@Param("examId") UUID examId);

    /** Writing and Speaking sections the author gave no clock of their own, in paper order. */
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

    /** What the paper's questions are worth in all - the real maximum of a full attempt. */
    @Query("""
            select coalesce(sum(q.maxRawScore), 0) from Question q, QuestionSet qs, SectionPart sp, ExamSection s
             where q.questionSetId = qs.id and qs.sectionPartId = sp.id
               and sp.examSectionId = s.id and s.examId = :examId
            """)
    BigDecimal sumQuestionScores(@Param("examId") UUID examId);

    /**
     * Batched count across all exams in a page to eliminate N+1 roundtrips.
     */
    @Query("""
            select s.examId, count(q)
              from Question q, QuestionSet qs, SectionPart sp, ExamSection s
             where q.questionSetId = qs.id and qs.sectionPartId = sp.id
               and sp.examSectionId = s.id and s.examId in :examIds
             group by s.examId
            """)
    List<Object[]> countQuestionsForExams(@Param("examIds") Collection<UUID> examIds);

    /**
     * The placement paper to hand a learner who does not know their level. Ordered by publication so the newest
     * published one wins, and {@code Optional} because a deployment with no placement paper is a normal state, not a
     * broken one.
     */
    Optional<Exam> findFirstByExamTypeAndStatusOrderByPublishedAtDesc(ExamType examType, ExamStatus status);

    /**
     * Sections whose questions do not add up to the points the section declares, by order number. Scoring awards each
     * question its own points, so a section that declares more than its questions carry can never be earned in full,
     * and one that declares less lets the learner score above the paper's maximum.
     */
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
