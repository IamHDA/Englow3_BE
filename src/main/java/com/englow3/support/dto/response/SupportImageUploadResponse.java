package com.englow3.support.dto.response;

import java.util.UUID;
import com.englow3.support.dto.result.SupportImageUploadResult;

public record SupportImageUploadResponse(UUID imageId, String uploadUrl, String contentType) {
    public static SupportImageUploadResponse from(SupportImageUploadResult r) {
        return new SupportImageUploadResponse(r.imageId(), r.uploadUrl(), r.contentType());
    }
}
