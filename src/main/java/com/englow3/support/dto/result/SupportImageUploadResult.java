package com.englow3.support.dto.result;

import java.util.UUID;

public record SupportImageUploadResult(UUID imageId, String uploadUrl, String contentType) {
}
