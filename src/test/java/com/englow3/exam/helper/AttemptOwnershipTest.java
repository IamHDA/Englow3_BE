package com.englow3.exam.helper;

import com.englow3.support.TestExams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.shared.error.NotFoundException;

class AttemptOwnershipTest {

    private static final Instant NOW = Instant.parse("2026-10-21T10:00:00Z");

    private final UUID owner = UUID.randomUUID();
    private final ExamAttempt attempt = ExamAttempt.start(
            TestExams.lasting(7200,
                    Exam.draft("IELTS Test", "Band scale", ExamType.MOCK, null, null, TargetLevel.B2,
                            new BigDecimal("9.00"), new BigDecimal("6.5"), UUID.randomUUID(), Instant.now())),
            owner, 80, NOW);
    private final UUID attemptId = UUID.randomUUID();

    private static void assertAttemptNotFound(Throwable thrown, UUID attemptId) {
        assertThat(thrown).isInstanceOfSatisfying(NotFoundException.class, e -> {
            assertThat(e.getCode()).isEqualTo("NOT_FOUND");
            assertThat(e.getMessage()).isEqualTo("No exam attempt with id " + attemptId);
        });
    }

    @Test
    void returnsTheAttemptToItsOwner() {
        assertThat(AttemptOwnership.requireOwned(Optional.of(attempt), owner, attemptId)).isSameAs(attempt);
    }

    @Test
    void refusesAnAttemptThatDoesNotExist() {
        assertThatThrownBy(() -> AttemptOwnership.requireOwned(Optional.empty(), owner, attemptId))
                .satisfies(thrown -> assertAttemptNotFound(thrown, attemptId));
    }

    /** Someone else's attempt must read exactly like a missing one, or the id would tell whose it is. */
    @Test
    void refusesAnotherUsersAttemptAsIfItDidNotExist() {
        assertThatThrownBy(() -> AttemptOwnership.requireOwned(Optional.of(attempt), UUID.randomUUID(), attemptId))
                .satisfies(thrown -> assertAttemptNotFound(thrown, attemptId));
    }
}
