package com.englow3.dictation;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.dictation.entity.DictationAttempt;
import com.englow3.dictation.repository.DictationAttemptRepository;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

class DictationAttemptIdempotencyIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private DictationAttemptRepository attempts;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void concurrentRetriesOfOneSubmissionInsertOnlyOneAttempt() throws Exception {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID userId = fixture.learner();
        UUID lessonId = fixture.publishedDictationLesson("Retry safe", userId);
        UUID sentenceId = fixture.dictationSentence(lessonId, 1, "The cat sat.");
        UUID submissionId = UUID.randomUUID();
        CyclicBarrier startTogether = new CyclicBarrier(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                futures.add(executor.submit(() -> {
                    DictationAttempt attempt = DictationAttempt.of(userId, lessonId, sentenceId, "The cat sat",
                            new BigDecimal("100.00"), 3, 3, Instant.now(), submissionId);
                    Integer inserted = transactions.execute(status -> {
                        try {
                            startTogether.await(10, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                        return attempts.insertIfAbsent(attempt);
                    });
                    return inserted;
                }));
            }
            List<Integer> insertedRows = futures.stream().map(future -> {
                try {
                    return future.get(20, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }).toList();

            assertThat(insertedRows).containsExactlyInAnyOrder(0, 1);
        }

        Long storedRows = jdbc.sql(
                "select count(*) from dictation_attempts where user_id = :userId and client_submission_id = :submissionId")
                .param("userId", userId).param("submissionId", submissionId).query(Long.class).single();
        assertThat(storedRows).isEqualTo(1L);
    }

    @Test
    void submissionIdsAreScopedPerLearnerAndLegacyNullKeysRemainAllowed() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID firstUserId = fixture.learner();
        UUID secondUserId = fixture.learner();
        UUID lessonId = fixture.publishedDictationLesson("Learner scoped retries", firstUserId);
        UUID sentenceId = fixture.dictationSentence(lessonId, 1, "The cat sat.");
        UUID submissionId = UUID.randomUUID();

        for (UUID userId : List.of(firstUserId, secondUserId)) {
            DictationAttempt attempt = DictationAttempt.of(userId, lessonId, sentenceId, "The cat sat",
                    new BigDecimal("100.00"), 3, 3, Instant.now(), submissionId);
            Integer inserted = transactions.execute(status -> attempts.insertIfAbsent(attempt));
            assertThat(inserted).isEqualTo(1);
        }

        attempts.save(DictationAttempt.of(firstUserId, lessonId, sentenceId, "The cat sat", new BigDecimal("100.00"), 3,
                3, Instant.now()));
        attempts.save(DictationAttempt.of(firstUserId, lessonId, sentenceId, "The cat sat", new BigDecimal("100.00"), 3,
                3, Instant.now()));

        Long keyedRows = jdbc.sql("select count(*) from dictation_attempts where client_submission_id = :submissionId")
                .param("submissionId", submissionId).query(Long.class).single();
        Long legacyRows = jdbc
                .sql("select count(*) from dictation_attempts where user_id = :userId and client_submission_id is null")
                .param("userId", firstUserId).query(Long.class).single();

        assertThat(keyedRows).isEqualTo(2L);
        assertThat(legacyRows).isEqualTo(2L);
    }

}
