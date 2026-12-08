package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.exam.dto.command.CreateExamCommand;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.shared.error.ConflictException;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

/**
 * Two editors save the same version of the same paper at the same moment. The paper row is locked before the version is
 * checked, so whichever gets there second reads the first one's commit and is told the paper changed - rather than both
 * passing the check and one overwriting the other's content tree, or the loser dying on a stale-row error.
 */
class ExamAuthoringConcurrencyIntegrationTest extends PostgresIntegrationTest {

    private static final int ROUNDS = 5;

    @Autowired
    private AdminExamService adminExams;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void ofTwoSavesOfTheSameVersionOneWinsWholeAndTheOtherIsToldThePaperChanged() throws Exception {
        UUID author = new LearnerFixture(jdbc).staff("Author");
        ExecutorService editors = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                UUID examId = draftExam(author);
                CyclicBarrier together = new CyclicBarrier(2);

                Future<Object> listening = editors.submit(save(examId, author, together, SectionType.LISTENING));
                Future<Object> reading = editors.submit(save(examId, author, together, SectionType.READING));
                List<Object> outcomes = List.of(listening.get(), reading.get());

                List<Object> failures = outcomes.stream().filter(Throwable.class::isInstance).toList();
                assertThat(failures).hasSize(1);
                assertThat(failures.get(0)).isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("CONTENT_CHANGED"));
                String winner = listening.get() instanceof Throwable ? "READING" : "LISTENING";
                assertThat(jdbc.sql("select section_type from exam_sections where exam_id = :id").param("id", examId)
                        .query(String.class).list()).containsExactly(winner);
                assertThat(jdbc.sql("select title from exams where id = :id").param("id", examId).query(String.class)
                        .single()).isEqualTo("Saved with " + winner);
            }
        } finally {
            editors.shutdownNow();
        }
    }

    private Callable<Object> save(UUID examId, UUID author, CyclicBarrier together, SectionType sectionType) {
        return () -> {
            SignedIn.as(jdbc, author, "STAFF");
            try {
                var metadata = new CreateExamCommand("Saved with " + sectionType, "", ExamType.MOCK, null, null,
                        TargetLevel.B1, 3600, new BigDecimal("100"), new BigDecimal("50"), null, null);
                var section = new UpdateExamContentCommand.SectionCommand(sectionType, 1, new BigDecimal("100"), false,
                        null, new ArrayList<>());
                together.await();
                return adminExams.saveAuthoring(new SaveAuthoringCommand(examId, 0L, metadata,
                        new UpdateExamContentCommand(examId, List.of(section))));
            } catch (Throwable failure) {
                return failure;
            } finally {
                SignedIn.out();
            }
        };
    }

    private UUID draftExam(UUID authorId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into exams (id, title, description, exam_type, target_level, duration_seconds,
                                   max_raw_score, pass_score, status, created_by_user_id)
                values (:id, 'Draft', '', 'MOCK', 'B1', 3600, 100, 50, 'DRAFT', :authorId)
                """).param("id", id).param("authorId", authorId).update();
        return id;
    }
}
