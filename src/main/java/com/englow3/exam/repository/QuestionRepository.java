package com.englow3.exam.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.Question;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.SkillType;

public interface QuestionRepository extends JpaRepository<Question, UUID> {

    // cast(:keyword as String): a null keyword otherwise reaches Postgres untyped, is inferred as bytea, and lower()
    // fails.
    @Query("""
            select q from Question q
            where (:skillType is null or q.skillType = :skillType)
              and (:difficultyLevel is null or q.difficultyLevel = :difficultyLevel)
              and (:keyword is null or lower(q.content) like lower(concat('%', cast(:keyword as String), '%')))
            """)
    Page<Question> search(@Param("skillType") SkillType skillType,
            @Param("difficultyLevel") DifficultyLevel difficultyLevel, @Param("keyword") String keyword,
            Pageable pageable);

    @Modifying
    @Query("""
            delete from Question q where q.questionSetId in (
                select qs.id from QuestionSet qs, SectionPart p, ExamSection s
                where qs.sectionPartId = p.id and p.examSectionId = s.id and s.examId = :examId
            )
            """)
    void deleteAllForExam(@Param("examId") UUID examId);

    @Query("""
            select q.orderNo from Question q
            where q.id in (
                select q2.id from Question q2, QuestionSet qs, SectionPart sp, ExamSection s
                where q2.questionSetId = qs.id and qs.sectionPartId = sp.id
                  and sp.examSectionId = s.id and s.examId = :examId
            )
            and (
                (q.questionType in (QuestionType.SINGLE_CHOICE, QuestionType.MULTIPLE_CHOICE) and (
                    (select count(o) from QuestionOption o where o.questionId = q.id) < 2
                    or (select count(o) from QuestionOption o where o.questionId = q.id and o.correct = true) = 0
                    or (q.questionType = QuestionType.SINGLE_CHOICE
                        and (select count(o) from QuestionOption o where o.questionId = q.id and o.correct = true) > 1)
                    or (q.questionType = QuestionType.MULTIPLE_CHOICE
                        and (select count(o) from QuestionOption o where o.questionId = q.id and o.correct = true)
                            >= (select count(o) from QuestionOption o where o.questionId = q.id))))
                or (q.questionType = QuestionType.TEXT_ENTRY
                    and (select count(a) from QuestionAcceptedAnswer a where a.questionId = q.id) = 0)
                or (q.questionType = QuestionType.MATCHING
                    and (select count(m) from QuestionMatchingAnswer m where m.key.questionId = q.id) <> 1)
                or (q.questionType in (QuestionType.WRITTEN_RESPONSE, QuestionType.SPOKEN_RESPONSE)
                    and q.taskType is null)
            )
            order by q.orderNo
            """)
    List<Integer> findIncompleteQuestionOrderNos(@Param("examId") UUID examId);
}
