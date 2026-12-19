package com.englow3.roadmap.worker;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.ai.client.LlmClient;
import com.englow3.roadmap.service.RoadmapPlanWriter;
import tools.jackson.databind.json.JsonMapper;

/** A job that gave up cancels only its own request, never a newer one the roadmap is now waiting for. */
class RoadmapGenerationHandlerTest {

    private final RoadmapPlanWriter writer = mock(RoadmapPlanWriter.class);
    private final RoadmapGenerationHandler handler = new RoadmapGenerationHandler(mock(LlmClient.class), writer,
            JsonMapper.builder().build());
    private final UUID roadmapId = UUID.randomUUID();

    @Test
    void givesUpTheRequestItWasAskedFor() {
        UUID token = UUID.randomUUID();

        handler.onGaveUp(roadmapId, "{\"roadmapId\": \"%s\", \"token\": \"%s\"}".formatted(roadmapId, token),
                "ROADMAP_PLAN_INVALID");

        verify(writer).giveUp(roadmapId, token, "ROADMAP_PLAN_INVALID");
    }

    @Test
    void leavesTheRoadmapAloneWhenTheRequestIsUnreadable() {
        handler.onGaveUp(roadmapId, "not json", "ROADMAP_PLAN_INVALID");
        handler.onGaveUp(roadmapId, "{\"roadmapId\": \"%s\"}".formatted(roadmapId), "ROADMAP_PLAN_INVALID");

        verifyNoInteractions(writer);
    }
}
