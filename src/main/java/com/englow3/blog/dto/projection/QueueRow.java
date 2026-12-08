package com.englow3.blog.dto.projection;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.entity.BlogReportReason;
import com.englow3.blog.entity.BlogTargetType;

public record QueueRow(BlogTargetType targetType, UUID targetId, long openReports, List<BlogReportReason> reasons,
        Instant firstReportedAt, Instant lastReportedAt) {
}
