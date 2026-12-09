package com.englow3.tutor.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.tutor.entity.TutorMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import com.englow3.tutor.helper.TutorSources;
import java.util.List;

public record TutorMessageResult(UUID id, int orderNo, String role, String status,
        @Schema(nullable = true) String content, @Schema(nullable = true) String errorCode,
        @Schema(nullable = true) String model, boolean reported, Instant createdAt,
        @Schema(nullable = true) Instant answeredAt, int revision, @Schema(nullable = true) String correction,
        @Schema(nullable = true) String reportStatus, List<TutorSourceResult> sources, int restartCount,
        boolean summary) {

    public static TutorMessageResult of(TutorMessage message) {
        return new TutorMessageResult(message.getId(), message.getOrderNo(), message.getRole().name(),
                message.getStatus().name(), message.getContent(), message.getErrorCode(), message.getModel(),
                message.getReportedAt() != null, message.getCreatedAt(), message.getAnsweredAt(), message.getRevision(),
                message.getCorrection(), message.getReportStatus(), TutorSources.parse(message.getSourcesJson()),
                message.getRestartCount(), message.isSummary());
    }
}
