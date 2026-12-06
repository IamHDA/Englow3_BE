package com.englow3.user.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;
import com.englow3.user.api.LearnerGoalReader;
import com.englow3.user.dto.command.SelectLearningPurposesCommand;
import com.englow3.user.entity.WorkField;

/** The purposes, the one that comes first and the work field, as the database keeps them. */
class OnboardingPurposeIntegrationTest extends PostgresIntegrationTest {
    private static final int COMMUNICATION = 2;
    private static final int WORK = 3;
    private static final int TRAVEL = 6;

    @Autowired
    private OnboardingService onboarding;
    @Autowired
    private LearnerGoalReader goals;
    @Autowired
    private JdbcClient jdbc;

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    @Test
    void keepsTheChoiceAndReplacesItWhenTheLearnerAnswersAgain() {
        UUID learner = new LearnerFixture(jdbc).learner();
        SignedIn.as(jdbc, learner);

        var state = onboarding.selectLearningPurposes(
                new SelectLearningPurposesCommand(Set.of(WORK, TRAVEL), TRAVEL, WorkField.OTHER, " Logistics "));

        assertThat(state.learningPurposeIds()).containsExactly(WORK, TRAVEL);
        assertThat(state.primaryPurposeId()).isEqualTo(TRAVEL);
        assertThat(state.workField()).isEqualTo(WorkField.OTHER);
        assertThat(state.workFieldOther()).isEqualTo("Logistics");
        assertThat(rows(learner)).containsExactly("TRAVEL|true||", "WORK|false|OTHER|Logistics");

        // Same purposes, another field and another first purpose: every row changes in place of the old ones.
        onboarding.selectLearningPurposes(
                new SelectLearningPurposesCommand(Set.of(WORK, TRAVEL), WORK, WorkField.FINANCE, null));
        assertThat(rows(learner)).containsExactly("TRAVEL|false||", "WORK|true|FINANCE|");
        assertThat(onboarding.currentState().primaryPurposeId()).isEqualTo(WORK);

        onboarding.selectLearningPurposes(new SelectLearningPurposesCommand(Set.of(COMMUNICATION), null, null, null));
        assertThat(rows(learner)).containsExactly("COMMUNICATION|true||");
    }

    @Test
    void handsTheFirstPurposeToTheModulesThatReadTheGoal() {
        UUID learner = new LearnerFixture(jdbc).learner();
        SignedIn.as(jdbc, learner);
        onboarding.selectLearningPurposes(
                new SelectLearningPurposesCommand(Set.of(COMMUNICATION, WORK), WORK, WorkField.IT, null));

        assertThat(goals.read(learner).orElseThrow().primaryPurpose()).isEqualTo("WORK");
    }

    private List<String> rows(UUID learner) {
        return jdbc.sql("""
                select purpose || '|' || is_primary || '|' || coalesce(work_field, '') || '|'
                       || coalesce(work_field_other, '')
                  from user_learning_purposes where user_id = :user order by purpose
                """).param("user", learner).query(String.class).list();
    }
}
