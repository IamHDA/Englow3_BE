package com.englow3.authoringdraft.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.request.SaveAuthoringDraftRequest;
import com.englow3.authoringdraft.dto.response.AuthoringDraftResponse;
import com.englow3.authoringdraft.dto.response.AuthoringDraftSummaryResponse;
import com.englow3.authoringdraft.dto.response.SavedAuthoringDraftResponse;
import com.englow3.authoringdraft.service.AuthoringDraftService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.security.Roles;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** The caller's own drafts. {@code {contentId}} is the content's id, or {@code new} for content not created yet. */
@RestController
@RequestMapping("/api/admin/authoring-drafts")
@PreAuthorize(Roles.BACK_OFFICE)
@RequiredArgsConstructor
class AdminAuthoringDraftController {

    private static final String NEW_CONTENT = "new";

    private final AuthoringDraftService draftService;

    @GetMapping
    @Operation(operationId = "listAuthoringDrafts")
    ResponseEntity<List<AuthoringDraftSummaryResponse>> mine() {
        return ResponseEntity.ok(draftService.listMine().stream().map(AuthoringDraftSummaryResponse::from).toList());
    }

    @GetMapping("/{type}/{contentId}")
    @Operation(operationId = "getAuthoringDraft")
    @ApiResponse(responseCode = "200", description = "The caller's draft of this content")
    @ApiResponse(responseCode = "204", description = "The caller has no draft of this content")
    ResponseEntity<AuthoringDraftResponse> get(@PathVariable DraftContentType type, @PathVariable String contentId) {
        return draftService.find(type, contentId(contentId)).map(AuthoringDraftResponse::from).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PutMapping("/{type}/{contentId}")
    @Operation(operationId = "saveAuthoringDraft")
    ResponseEntity<SavedAuthoringDraftResponse> save(@PathVariable DraftContentType type,
            @PathVariable String contentId, @Valid @RequestBody SaveAuthoringDraftRequest request) {
        return ResponseEntity.ok(SavedAuthoringDraftResponse
                .from(draftService.save(type, contentId(contentId), request.version(), request.document())));
    }

    @DeleteMapping("/{type}/{contentId}")
    @Operation(operationId = "discardAuthoringDraft")
    @ApiResponse(responseCode = "204", description = "Discarded, or there was nothing to discard")
    ResponseEntity<Void> delete(@PathVariable DraftContentType type, @PathVariable String contentId) {
        draftService.delete(type, contentId(contentId));
        return ResponseEntity.noContent().build();
    }

    private static UUID contentId(String segment) {
        if (NEW_CONTENT.equals(segment)) {
            return null;
        }
        try {
            return UUID.fromString(segment);
        } catch (IllegalArgumentException notAnId) {
            throw new BadRequestException("AUTHORING_DRAFT_CONTENT_INVALID",
                    "The content is its id, or 'new' while it is not created yet");
        }
    }
}
