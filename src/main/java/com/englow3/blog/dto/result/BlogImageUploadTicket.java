package com.englow3.blog.dto.result;

import java.util.UUID;

public record BlogImageUploadTicket(UUID imageId, String uploadUrl, String contentType, long expiresInSeconds,
        String reference) {
}
