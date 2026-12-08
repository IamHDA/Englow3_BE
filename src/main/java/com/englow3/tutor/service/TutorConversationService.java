package com.englow3.tutor.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.shared.error.DomainException;
import com.englow3.tutor.dto.command.ReportTutorMessageCommand;
import com.englow3.tutor.dto.result.TutorConversationResult;
import com.englow3.tutor.dto.result.TutorConversationSummaryResult;
import com.englow3.tutor.dto.result.TutorMessagePageResult;
import com.englow3.tutor.dto.result.TutorMessageResult;
import com.englow3.tutor.entity.TutorConversation;
import com.englow3.tutor.entity.TutorMessage;
import com.englow3.tutor.entity.TutorMessageStatus;
import com.englow3.tutor.entity.TutorReport;
import com.englow3.tutor.repository.TutorConversationRepository;
import com.englow3.tutor.repository.TutorMessageRepository;
import com.englow3.tutor.repository.TutorReportRepository;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/** Reading and managing the learner's conversations: nothing here asks the AI for anything. */
@Service
@RequiredArgsConstructor
public class TutorConversationService {

    private final TutorAccessService access;
    private final TutorReplyJobService replyJobs;
    private final TutorConversationRepository conversationRepo;
    private final TutorMessageRepository messageRepo;
    private final TutorReportRepository reportRepo;
    private final UserDirectory userDirectory;
    private final Clock clock;

    @Transactional(readOnly = true)
    public TutorConversationResult conversation(UUID id) {
        TutorConversation conversation = access.requireOwned(id, userDirectory.requireCurrentUserId());
        return new TutorConversationResult(TutorConversationSummaryResult.of(conversation),
                messageRepo.findByTutorConversationIdOrderByOrderNo(id).stream().map(TutorMessageResult::of).toList());
    }

    @Transactional(readOnly = true)
    public TutorMessagePageResult messages(UUID id, Pageable page) {
        TutorConversation conversation = access.requireOwned(id, userDirectory.requireCurrentUserId());
        Page<TutorMessage> slice = messageRepo.findByTutorConversationIdOrderByOrderNoDesc(id, page);
        List<TutorMessageResult> messages = new ArrayList<>(
                slice.getContent().stream().map(TutorMessageResult::of).toList());
        Collections.reverse(messages);
        return new TutorMessagePageResult(TutorConversationSummaryResult.of(conversation), messages, slice.getNumber(),
                slice.getTotalPages(), slice.getTotalElements());
    }

    @Transactional(readOnly = true)
    public Page<TutorConversationSummaryResult> search(String search, boolean archived, Pageable page) {
        return conversationRepo.searchOwned(userDirectory.requireCurrentUserId(), search, archived, page)
                .map(TutorConversationSummaryResult::of);
    }

    @Transactional(readOnly = true)
    public TutorMessageResult reply(UUID conversationId, UUID messageId) {
        access.requireOwned(conversationId, userDirectory.requireCurrentUserId());
        return TutorMessageResult.of(access.ownedMessage(conversationId, messageId, false));
    }

    @Transactional
    public TutorMessageResult cancel(UUID conversationId, UUID messageId) {
        UUID user = userDirectory.requireCurrentUserId();
        access.lockOwned(conversationId, user);
        TutorMessage answer = access.ownedMessage(conversationId, messageId, true);
        if (answer.getStatus() != TutorMessageStatus.CANCELLED)
            answer.cancel(clock.instant());
        return TutorMessageResult.of(answer);
    }

    @Transactional
    public TutorConversationSummaryResult archive(UUID id) {
        TutorConversation conversation = access.lockOwned(id, userDirectory.requireCurrentUserId());
        if (!conversation.isArchived())
            conversation.archive(clock.instant());
        return TutorConversationSummaryResult.of(conversation);
    }

    @Transactional
    public TutorConversationSummaryResult restore(UUID id) {
        TutorConversation conversation = access.lockOwned(id, userDirectory.requireCurrentUserId());
        conversation.restore();
        return TutorConversationSummaryResult.of(conversation);
    }

    @Transactional
    public TutorConversationSummaryResult rename(UUID id, String title) {
        TutorConversation conversation = access.lockOwned(id, userDirectory.requireCurrentUserId());
        conversation.rename(title);
        return TutorConversationSummaryResult.of(conversation);
    }

    @Transactional
    public TutorMessageResult report(UUID conversationId, UUID messageId, ReportTutorMessageCommand command) {
        // ------------- [1]. The caller's answer; reporting the same revision twice is a no-op -------------
        var conversation = access.requireOwned(conversationId, userDirectory.requireCurrentUserId());
        TutorMessage message = access.ownedMessage(conversationId, messageId, true);
        if (reportRepo.findByMessageIdAndRevisionAndReporterId(messageId, message.getRevision(),
                userDirectory.requireCurrentUserId()).isPresent())
            return TutorMessageResult.of(message);
        // ------------- [2]. Mark it reported -------------
        message.report(clock.instant());
        // ------------- [3]. Open a report with the question and any linked exam context -------------
        String question = messageRepo.findByTutorConversationIdAndOrderNo(conversationId, message.getOrderNo() - 1)
                .map(TutorMessage::getContent).orElse("");
        try {
            question += replyJobs.submittedStudyContext(conversation);
        } catch (DomainException unavailable) {
            question += "\nLinked submitted review is unavailable.";
        }
        reportRepo.save(TutorReport.opened(message, question, userDirectory.requireCurrentUserId(),
                command == null ? null : command.note()));
        return TutorMessageResult.of(message);
    }
}
