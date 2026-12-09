package com.englow3.tutor.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.tutor.dto.command.ReportTutorMessageCommand;
import com.englow3.tutor.dto.command.SendTutorMessageCommand;
import com.englow3.tutor.dto.result.TutorConversationResult;
import com.englow3.tutor.dto.result.TutorConversationSummaryResult;
import com.englow3.tutor.dto.result.TutorMessageResult;
import com.englow3.tutor.service.TutorConversationService;
import com.englow3.tutor.service.TutorMemoryService;
import com.englow3.tutor.service.TutorService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import com.englow3.shared.page.PageResponse;
import com.englow3.shared.page.StablePage;
import com.englow3.tutor.dto.command.RenameTutorCommand;
import com.englow3.tutor.dto.command.TutorActionCommand;
import com.englow3.tutor.dto.request.TutorBranchRequest;
import com.englow3.tutor.dto.request.TutorSelectReplyRequest;
import com.englow3.tutor.dto.result.TutorMemoryResult;
import com.englow3.tutor.dto.result.TutorMessagePageResult;
import com.englow3.tutor.dto.result.TutorReplyHistoryResult;
import com.englow3.tutor.dto.result.TutorUsageResult;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;

@RestController
@RequestMapping("/api/tutor")
@RequiredArgsConstructor
public class TutorController {

    private final TutorService tutorService;
    private final TutorConversationService conversationService;
    private final TutorMemoryService memoryService;

    @GetMapping("/conversations/{id}/memory")
    public ResponseEntity<TutorMemoryResult> memory(@PathVariable UUID id) {
        return ResponseEntity.ok(memoryService.memory(id));
    }

    @PostMapping("/conversations/{id}/memory/summarize")
    public ResponseEntity<TutorConversationResult> summarize(@PathVariable UUID id,
            @Valid @RequestBody TutorActionCommand request) {
        return ResponseEntity.ok(memoryService.summarize(id, request.clientMessageId()));
    }

    @DeleteMapping("/conversations/{id}/memory")
    public ResponseEntity<Void> clearMemory(@PathVariable UUID id) {
        memoryService.clearMemory(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/conversations/{id}/messages/{messageId}/versions")
    public ResponseEntity<TutorReplyHistoryResult> versions(@PathVariable UUID id, @PathVariable UUID messageId) {
        return ResponseEntity.ok(tutorService.replyHistory(id, messageId));
    }

    @PostMapping("/conversations/{id}/messages/{messageId}/select")
    public ResponseEntity<TutorConversationResult> select(@PathVariable UUID id, @PathVariable UUID messageId,
            @Valid @RequestBody TutorSelectReplyRequest request) {
        return ResponseEntity
                .ok(tutorService.selectReply(id, messageId, request.revision(), request.clientMessageId()));
    }

    @PostMapping("/conversations/{id}/messages/{messageId}/branch")
    public ResponseEntity<TutorConversationResult> branch(@PathVariable UUID id, @PathVariable UUID messageId,
            @Valid @RequestBody TutorBranchRequest request) {
        return ResponseEntity.ok(tutorService.branch(id, messageId, request.message(), request.clientMessageId(),
                request.personalized()));
    }

    @GetMapping("/usage")
    public ResponseEntity<TutorUsageResult> usage() {
        return ResponseEntity.ok(tutorService.usage());
    }

    @GetMapping("/requests/{clientId}")
    public ResponseEntity<TutorConversationResult> receipt(@PathVariable UUID clientId) {
        return ResponseEntity.ok(tutorService.receipt(clientId));
    }

    @GetMapping("/history")
    public ResponseEntity<PageResponse<TutorConversationSummaryResult>> history(
            @RequestParam(defaultValue = "") @Size(max = 200) String search,
            @RequestParam(defaultValue = "false") boolean archived, @PageableDefault(size = 20) Pageable page) {
        return ResponseEntity.ok(PageResponse.from(conversationService.search(search, archived, StablePage.of(page))));
    }

    @GetMapping("/conversations/{id}/messages")
    public ResponseEntity<TutorMessagePageResult> messages(@PathVariable UUID id,
            @PageableDefault(size = 30) Pageable page) {
        return ResponseEntity.ok(conversationService.messages(id, StablePage.of(page)));
    }

    @GetMapping("/conversations/{id}/messages/{messageId}")
    public ResponseEntity<TutorMessageResult> reply(@PathVariable UUID id, @PathVariable UUID messageId) {
        return ResponseEntity.ok(conversationService.reply(id, messageId));
    }

    @PostMapping("/conversations/{id}/messages/{messageId}/retry")
    public ResponseEntity<TutorConversationResult> retry(@PathVariable UUID id, @PathVariable UUID messageId,
            @Valid @RequestBody TutorActionCommand command) {
        return ResponseEntity.ok(tutorService.restart(id, messageId, command.clientMessageId(), false));
    }

    @PostMapping("/conversations/{id}/messages/{messageId}/regenerate")
    public ResponseEntity<TutorConversationResult> regenerate(@PathVariable UUID id, @PathVariable UUID messageId,
            @Valid @RequestBody TutorActionCommand command) {
        return ResponseEntity.ok(tutorService.restart(id, messageId, command.clientMessageId(), true));
    }

    @PostMapping("/conversations/{id}/messages/{messageId}/cancel")
    public ResponseEntity<TutorMessageResult> cancel(@PathVariable UUID id, @PathVariable UUID messageId) {
        return ResponseEntity.ok(conversationService.cancel(id, messageId));
    }

    @PostMapping("/conversations/{id}/restore")
    public ResponseEntity<TutorConversationSummaryResult> restore(@PathVariable UUID id) {
        return ResponseEntity.ok(conversationService.restore(id));
    }

    @PutMapping("/conversations/{id}/title")
    public ResponseEntity<TutorConversationSummaryResult> rename(@PathVariable UUID id,
            @Valid @RequestBody RenameTutorCommand command) {
        return ResponseEntity.ok(conversationService.rename(id, command.title()));
    }

    @PostMapping("/messages")
    public ResponseEntity<TutorConversationResult> send(@Valid @RequestBody SendTutorMessageCommand command) {
        return ResponseEntity.ok(tutorService.send(command));
    }

    @GetMapping("/conversations/{id}")
    public ResponseEntity<TutorConversationResult> conversation(@PathVariable UUID id) {
        return ResponseEntity.ok(conversationService.conversation(id));
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<TutorConversationSummaryResult> archive(@PathVariable UUID id) {
        return ResponseEntity.ok(conversationService.archive(id));
    }

    @PostMapping("/conversations/{conversationId}/messages/{messageId}/report")
    public ResponseEntity<TutorMessageResult> report(@PathVariable UUID conversationId, @PathVariable UUID messageId,
            @Valid @RequestBody(required = false) ReportTutorMessageCommand command) {
        return ResponseEntity.ok(conversationService.report(conversationId, messageId, command));
    }
}
