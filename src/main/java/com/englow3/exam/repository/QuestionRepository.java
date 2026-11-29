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

    /**
     * The question bank: every question ever authored, searchable. Entities rather than a projection, the same
     * reasoning as {@code ExamRepository.search} - a page is a handful of rows and none of them lazy-loads a
     * collection. The {@code cast(:keyword as String)} is load-bearing for the same reason it is there: an unfiltered
     * call sends a null parameter, Postgres infers it as {@code bytea} with no cast, and {@code lower(bytea)} does not
     * exist.
     */
    @Query("""
            select q from Question q
            where (:skillType is null or q.skillType = :skillType)
              and (:difficultyLevel is null or q.difficultyLevel = :difficultyLevel)
              and (:keyword is null or lower(q.content) like lower(concat('%', cast(:keyword as String), '%')))
            """)
    Page<Question> search(@Param("skillType") SkillType skillType,
            @Param("difficultyLevel") DifficultyLevel difficultyLevel, @Param("keyword") String keyword,
            Pageable pageable);

    /** See {@link ExamSectionRepository} - deleted fourth, after the options hanging off these rows. */
    @Modifying
    @Query("""
            delete from Question q where q.questionSetId in (
                select qs.id from QuestionSet qs, SectionPart p, ExamSection s
                where qs.sectionPartId = p.id and p.examSectionId = s.id and s.examId = :examId
            )
            """)
    void deleteAllForExam(@Param("examId") UUID examId);

    /**
     * The {@code order_no} of every question under a paper that {@code Exam.publish(...)} would refuse: fewer than two
     * options (one option, and it correct, is a question that answers itself), no correct option, or - only for
     * SINGLE_CHOICE, where MULTIPLE_CHOICE is allowed more than one - more than one correct option. A MULTIPLE_CHOICE
     * question whose every option is correct is refused too: with "choose N" grading, ticking N boxes could not miss. A
     * MATCHING question needs exactly one entry of its set's list as its answer. A TEXT_ENTRY question needs at least
     * one accepted answer instead (options on one are refused when saving). A WRITTEN_RESPONSE or SPOKEN_RESPONSE
     * question has no options or answers to look at; it is incomplete only without its task type, which the column
     * still allows for drafts saved before the type was required. Correlated subqueries per row rather than one join,
     * because joining brings the option rows in as a multiplier, which is exactly the fan-out bug
     * {@code ExamRepository.sumSectionScores} already exists to avoid one level up. Publishing is a rare admin action,
     * so the extra subqueries are the cheap side of that trade.
     */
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
