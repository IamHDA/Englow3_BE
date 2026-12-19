package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.roadmap.entity.AdjustmentReason;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.query.ContentCatalogueQuery;
import com.englow3.roadmap.repository.RoadmapMilestoneRepository;
import com.englow3.roadmap.repository.RoadmapStageRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.LearnerGoalReader;
import tools.jackson.databind.ObjectMapper;

/**
 * A plan that no worker would make, or that could never end by a target date already gone, is refused before it is
 * queued: a learner's request says why, a background adjustment only notes it, so the day is not spent retrying.
 */
class RoadmapPlannerTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-12-09");

    private final AiJobQueue queue = mock(AiJobQueue.class);
    private final StudyCalendar calendar = mock(StudyCalendar.class);
    private final RoadmapPlanner planner = new RoadmapPlanner(mock(RoadmapStageRepository.class),
            mock(RoadmapMilestoneRepository.class), mock(ContentCatalogueQuery.class), mock(LearnerGoalReader.class),
            queue, calendar, mock(ObjectMapper.class));

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(planner, "aiEnabled", true);
        when(calendar.today()).thenReturn(TODAY);
    }

    @Test
    void aFirstPlanIsRefusedWhenTheAiIsOff() {
        ReflectionTestUtils.setField(planner, "aiEnabled", false);

        assertThatThrownBy(() -> planner.requestFirstPlan(roadmap(null))).isInstanceOf(ConflictException.class)
                .extracting("code").isEqualTo("ROADMAP_AI_DISABLED");
        verifyNoInteractions(queue);
    }

    @Test
    void aChangedGoalIsRefusedWhenItsDateHasPassed() {
        LearningRoadmap roadmap = active(TODAY.minusDays(1));

        assertThatThrownBy(() -> planner.requestAdjustment(roadmap, AdjustmentReason.GOAL_CHANGED))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("ROADMAP_TARGET_DATE_PASSED");
        assertThat(roadmap.isAdjusting()).isFalse();
        verifyNoInteractions(queue);
    }

    @Test
    void aBackgroundAdjustmentPastTheDateIsOnlyNoted() {
        LearningRoadmap roadmap = active(TODAY.minusDays(1));

        assertThat(planner.tryRequestAdjustment(roadmap, AdjustmentReason.BEHIND_SCHEDULE)).isFalse();

        assertThat(roadmap.getFailureCode()).isEqualTo("ROADMAP_TARGET_DATE_PASSED");
        assertThat(roadmap.isAdjusting()).isFalse();
        verifyNoInteractions(queue);
    }

    @Test
    void aBackgroundAdjustmentWithTheAiOffIsOnlyNoted() {
        ReflectionTestUtils.setField(planner, "aiEnabled", false);
        LearningRoadmap roadmap = active(TODAY.plusMonths(3));

        assertThat(planner.tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED)).isFalse();

        assertThat(roadmap.getFailureCode()).isEqualTo("ROADMAP_AI_DISABLED");
        verifyNoInteractions(queue);
    }

    @Test
    void aDateOfTodayIsStillPlannable() {
        LearningRoadmap roadmap = active(TODAY);
        when(queue.hasRoadmapAllowance(any())).thenReturn(false);

        assertThat(planner.tryRequestAdjustment(roadmap, AdjustmentReason.BEHIND_SCHEDULE)).isFalse();

        assertThat(roadmap.getFailureCode()).isNull();
    }

    private static LearningRoadmap roadmap(LocalDate targetDate) {
        return LearningRoadmap.forLevel(UUID.randomUUID(), UUID.randomUUID(), CefrLevel.B2, targetDate, CefrLevel.A2,
                30, UUID.randomUUID());
    }

    private static LearningRoadmap active(LocalDate targetDate) {
        LearningRoadmap roadmap = roadmap(targetDate);
        roadmap.activate(roadmap.getPendingJobToken(), "stub", "v");
        return roadmap;
    }
}
