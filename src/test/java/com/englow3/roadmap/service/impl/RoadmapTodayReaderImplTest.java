package com.englow3.roadmap.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.englow3.roadmap.api.RoadmapTodayReader.TodayItem;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.entity.RoadmapItem;
import com.englow3.roadmap.entity.RoadmapStage;
import com.englow3.roadmap.query.ContentCatalogQuery;
import com.englow3.roadmap.query.ItemProgressQuery;
import com.englow3.roadmap.repository.LearningRoadmapRepository;
import com.englow3.roadmap.repository.RoadmapItemRepository;
import com.englow3.roadmap.repository.RoadmapMilestoneRepository;
import com.englow3.roadmap.repository.RoadmapStageRepository;
import com.englow3.shared.time.StudyCalendar;

/**
 * What the daily path is told about the current stage: exam parts carry their paper, and legacy {@code ASSESSMENT_TASK}
 * items (D-EXAM-1 step 5d) are skipped without being asked about.
 */
class RoadmapTodayReaderImplTest {

    private final LearningRoadmapRepository roadmapRepo = mock(LearningRoadmapRepository.class);
    private final RoadmapStageRepository stageRepo = mock(RoadmapStageRepository.class);
    private final RoadmapItemRepository itemRepo = mock(RoadmapItemRepository.class);
    private final RoadmapMilestoneRepository milestoneRepo = mock(RoadmapMilestoneRepository.class);
    private final ItemProgressQuery itemProgress = mock(ItemProgressQuery.class);
    private final ContentCatalogQuery catalog = mock(ContentCatalogQuery.class);
    private final StudyCalendar calendar = mock(StudyCalendar.class);
    private final RoadmapTodayReaderImpl reader = new RoadmapTodayReaderImpl(roadmapRepo, stageRepo, itemRepo,
            milestoneRepo, itemProgress, catalog, calendar);

    private final UUID learner = UUID.randomUUID();
    private final UUID quiz = UUID.randomUUID();
    private final UUID part = UUID.randomUUID();
    private final UUID exam = UUID.randomUUID();
    private RoadmapStage stage;

    @BeforeEach
    void setUp() {
        UUID token = UUID.randomUUID();
        LearningRoadmap roadmap = LearningRoadmap.forCertificate(UUID.randomUUID(), learner, "IELTS",
                new BigDecimal("6.5"), null, CefrLevel.B1, null, 60, token);
        roadmap.activate(token, "stub", "v");
        stage = RoadmapStage.plan(UUID.randomUUID(), roadmap.getId(), 1, "Stage 1", "", CefrLevel.B1, CefrLevel.B2,
                "WRITING", LocalDate.parse("2026-12-02"), LocalDate.parse("2027-01-15"), true);
        when(roadmapRepo.findOpen(learner)).thenReturn(Optional.of(roadmap));
        when(stageRepo.findFirstByRoadmapIdAndStatus(any(), any())).thenReturn(Optional.of(stage));
        when(calendar.today()).thenReturn(LocalDate.parse("2026-12-03"));
        when(milestoneRepo.findByStageId(stage.getId())).thenReturn(Optional.empty());
    }

    private RoadmapItem item(RoadmapContentKind kind, UUID contentId, int orderNo, String skill) {
        return RoadmapItem.of(UUID.randomUUID(), stage.getId(), orderNo, kind, contentId, "Item " + orderNo, skill,
                true, 100, 1, 20);
    }

    @Test
    void anExamPartCarriesItsPaperAndALegacyTaskIsSkipped() {
        UUID legacyTask = UUID.randomUUID();
        when(itemRepo.findByStageIdOrderByOrderNoAsc(stage.getId()))
                .thenReturn(List.of(item(RoadmapContentKind.ASSESSMENT_TASK, legacyTask, 1, "WRITING"),
                        item(RoadmapContentKind.QUIZ, quiz, 2, "GRAMMAR"),
                        item(RoadmapContentKind.EXAM_PART, part, 3, "WRITING")));
        when(catalog.examIdsOfParts(any())).thenReturn(Map.of(part, exam));
        when(itemProgress.percentDone(any(), any())).thenReturn(Map.of());

        var plan = reader.today(learner).orElseThrow();

        assertThat(plan.items()).extracting(TodayItem::kind).containsExactly("QUIZ", "EXAM_PART");
        TodayItem examPart = plan.items().get(1);
        assertThat(examPart.contentId()).isEqualTo(part);
        assertThat(examPart.examId()).isEqualTo(exam);
        assertThat(examPart.skill()).isEqualTo("WRITING");
        assertThat(plan.items().getFirst().examId()).isNull();
    }

    @Test
    void progressIsNeverAskedForALegacyKind() {
        when(itemRepo.findByStageIdOrderByOrderNoAsc(stage.getId()))
                .thenReturn(List.of(item(RoadmapContentKind.ASSESSMENT_TASK, UUID.randomUUID(), 1, "SPEAKING")));
        when(itemProgress.percentDone(any(), any())).thenReturn(Map.of());
        when(catalog.examIdsOfParts(any())).thenReturn(Map.of());

        var plan = reader.today(learner).orElseThrow();

        assertThat(plan.items()).isEmpty();
        org.mockito.Mockito.verify(itemProgress).percentDone(learner, Map.of());
    }

    @Test
    void anExamPartWhosePaperIsGoneIsNotOffered() {
        when(itemRepo.findByStageIdOrderByOrderNoAsc(stage.getId()))
                .thenReturn(List.of(item(RoadmapContentKind.EXAM_PART, part, 1, "SPEAKING")));
        when(catalog.examIdsOfParts(any())).thenReturn(Map.of());
        when(itemProgress.percentDone(any(), any())).thenReturn(Map.of());

        assertThat(reader.today(learner).orElseThrow().items()).isEmpty();
    }
}
