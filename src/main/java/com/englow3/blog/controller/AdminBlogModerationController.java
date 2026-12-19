package com.englow3.blog.controller;

import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.blog.dto.command.ModerationQueueFilter;
import com.englow3.blog.dto.request.ModerationActionRequest;
import com.englow3.blog.dto.response.ModerationQueueItemResponse;
import com.englow3.blog.dto.response.ModerationTargetResponse;
import com.englow3.blog.entity.BlogQueueSort;
import com.englow3.blog.entity.BlogTargetType;
import com.englow3.blog.service.BlogModerationService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.page.PageResponse;
import com.englow3.shared.security.Roles;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/admin/blog")
@PreAuthorize(Roles.BACK_OFFICE)
public class AdminBlogModerationController {

    private final BlogModerationService moderationService;

    public AdminBlogModerationController(BlogModerationService moderationService) {
        this.moderationService = moderationService;
    }

    @GetMapping("/queue")
    public ResponseEntity<PageResponse<ModerationQueueItemResponse>> queue(
            @RequestParam(required = false) BlogTargetType type,
            @RequestParam(defaultValue = "OLDEST") BlogQueueSort sort, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageRequest paging = PageRequest.of(Math.max(0, page), Math.max(1, size));
        return ResponseEntity.ok(PageResponse.from(moderationService
                .queue(new ModerationQueueFilter(type, sort), paging).map(ModerationQueueItemResponse::from)));
    }

    @GetMapping("/targets/{type}/{id}")
    public ResponseEntity<ModerationTargetResponse> target(@PathVariable String type, @PathVariable UUID id) {
        return ResponseEntity.ok(ModerationTargetResponse.from(moderationService.target(targetType(type), id)));
    }

    @PostMapping("/targets/{type}/{id}/actions")
    public ResponseEntity<ModerationTargetResponse> act(@PathVariable String type, @PathVariable UUID id,
            @Valid @RequestBody ModerationActionRequest request) {
        return ResponseEntity
                .ok(ModerationTargetResponse.from(moderationService.act(targetType(type), id, request.toCommand())));
    }

    private static BlogTargetType targetType(String segment) {
        return switch (segment) {
            case "post" -> BlogTargetType.POST;
            case "comment" -> BlogTargetType.COMMENT;
            default -> throw new BadRequestException("BLOG_TARGET_TYPE_INVALID",
                    "The type of content is 'post' or 'comment'");
        };
    }
}
