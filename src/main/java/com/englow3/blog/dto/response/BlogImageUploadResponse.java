package com.englow3.blog.dto.response;

import java.util.UUID;

import com.englow3.blog.dto.result.BlogImageUploadTicket;

public record BlogImageUploadResponse(UUID imageId, String uploadUrl, String contentType, long expiresInSeconds,
        String reference) {

    public static BlogImageUploadResponse from(BlogImageUploadTicket ticket) {
        return new BlogImageUploadResponse(ticket.imageId(), ticket.uploadUrl(), ticket.contentType(),
                ticket.expiresInSeconds(), ticket.reference());
    }
}
