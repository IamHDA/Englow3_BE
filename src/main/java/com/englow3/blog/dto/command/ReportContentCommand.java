package com.englow3.blog.dto.command;

import com.englow3.blog.entity.BlogReportReason;

public record ReportContentCommand(BlogReportReason reason, String detail) {
}
