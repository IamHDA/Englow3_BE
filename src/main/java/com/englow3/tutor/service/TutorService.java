package com.englow3.tutor.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.tutor.dto.command.SendTutorMessageCommand;
import com.englow3.tutor.dto.result.TutorConversationResult;
import com.englow3.tutor.dto.result.TutorConversationSummaryResult;
import com.englow3.tutor.dto.result.TutorMessageResult;
import com.englow3.tutor.dto.result.TutorReplyHistoryResult;
import com.englow3.tutor.dto.result.TutorUsageResult;
import com.englow3.tutor.entity.TutorConversation;
import com.englow3.tutor.entity.TutorMessage;
import com.englow3.tutor.entity.TutorMessageRole;
import com.englow3.tutor.entity.TutorMessageStatus;
import com.englow3.tutor.entity.TutorReplyVersion;
import com.englow3.tutor.entity.TutorRequest;
import com.englow3.tutor.helper.TutorDelivery;
import com.englow3.tutor.helper.TutorModes;
import com.englow3.tutor.repository.TutorConversationRepository;
import com.englow3.tutor.repository.TutorMessageRepository;
import com.englow3.tutor.repository.TutorReplyVersionRepository;
import com.englow3.tutor.repository.TutorRequestRepository;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/** Asking the tutor: a question, another try at an answer, a branch, or choosing an earlier answer. */
@Service
@RequiredArgsConstructor
public class TutorService {
    // Must stay equal to @Size(max) on SendTutorMessageCommand.message: the client caps its input box with it.
    private static final int MAX_MESSAGE_LENGTH = 4_000;
    // Each "choose a reply" adds a revision; the cap keeps one answer's history bounded.
    private static final int MAX_ANSWER_REVISIONS = 50;

    private final TutorAccessService access;
    private final TutorReplyJobService replyJobs;
    private final TutorConversationRepository conversationRepo;
    private final TutorMessageRepository messageRepo;
    private final TutorRequestRepository requestRepo;
    private final TutorReplyVersionRepository versionRepo;
    private final AiJobQueue aiJobQueue;
    private final UserDirectory userDirectory;
    private final TutorPolicyService policy;
    private final Clock clock;

    @Value("${app.tutor.streaming-enabled:false}")
    private boolean streamingEnabled;
    @Value("${app.tutor.voice-enabled:false}")
    private boolean voiceEnabled;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TutorReplyHistoryResult replyHistory(UUID conversationId, UUID messageId) {
        // ------------- [1]. The caller's own tutor answer -------------
        var conversation = access.requireOwned(conversationId, userDirectory.requireCurrentUserId());
        var answer = access.ownedMessage(conversationId, messageId, false);
        if (answer.getRole() != TutorMessageRole.ASSISTANT)
            throw new BadRequestException("TUTOR_HISTORY_UNAVAILABLE", "Choose a tutor answer");
        // ------------- [2]. Every earlier revision, then the current one -------------
        var versions = new ArrayList<TutorReplyHistoryResult.Version>();
        for (var version : versionRepo.findByMessageIdOrderByRevision(messageId))
            versions.add(new TutorReplyHistoryResult.Version(version.getRevision(), version.getStatus(),
                    version.getContent(), version.getModel(), version.getCorrection()));
        versions.add(new TutorReplyHistoryResult.Version(answer.getRevision(), answer.getStatus().name(),
                answer.getContent(), answer.getModel(), answer.getCorrection()));
        // ------------- [3]. Only the last finished answer of an open conversation can change -------------
        return new TutorReplyHistoryResult(answer.getRevision(),
                !answer.isSummary() && !conversation.isArchived()
                        && answer.getOrderNo() == conversation.getMessageCount()
                        && answer.getStatus() != TutorMessageStatus.PENDING,
                versions);
    }

    @Transactional
    public TutorConversationResult selectReply(UUID conversationId, UUID messageId, int revision, UUID clientId) {
        // ------------- [1]. A retried request returns what the first attempt accepted -------------
        UUID user = userDirectory.requireCurrentUserId();
        String fingerprint = TutorDelivery.fingerprint("select", conversationId, messageId, revision);
        var replayed = access.replay(user, clientId, fingerprint);
        if (replayed.isPresent())
            return replayed.get();
        // ------------- [2]. The last, regular answer of an open conversation, under the revision cap -------------
        var conversation = access.lockOwned(conversationId, user);
        TutorAccessService.requireOpen(conversation);
        var answer = access.ownedMessage(conversationId, messageId, true);
        if (answer.isSummary())
            throw new ConflictException("TUTOR_MEMORY_ACTION", "Use the memory controls to create a new summary");
        if (answer.getOrderNo() != conversation.getMessageCount())
            throw new ConflictException("TUTOR_REPLY_HAS_FOLLOWUPS",
                    "Create a new conversation to change earlier context");
        if (answer.getRevision() >= MAX_ANSWER_REVISIONS)
            throw new ConflictException("TUTOR_HISTORY_LIMIT",
                    "Start a new conversation after fifty answer selections");
        var question = messageRepo.findByTutorConversationIdAndOrderNo(conversationId, answer.getOrderNo() - 1)
                .orElseThrow();
        // ------------- [3]. Switch to the chosen earlier revision, keeping the current one in history -------------
        if (revision != answer.getRevision()) {
            var version = versionRepo.findByMessageIdOrderByRevision(messageId).stream()
                    .filter(v -> v.getRevision() == revision && "READY".equals(v.getStatus())).findFirst()
                    .orElseThrow(() -> new NotFoundException("TUTOR_VERSION_NOT_FOUND", "Answer version not found"));
            versionRepo.save(TutorReplyVersion.snapshot(answer));
            answer.selectAnswer(version.getContent(), version.getModel(), version.getInputTokens(),
                    version.getOutputTokens(), version.getSourcesJson(), version.getCorrection(), clock.instant());
        }
        // ------------- [4]. Record the request -------------
        requestRepo.save(TutorRequest.accepted(user, clientId, fingerprint, conversation, question, answer));
        return TutorConversationResult.pair(conversation, question, answer);
    }

    @Transactional
    public TutorConversationResult branch(UUID conversationId, UUID questionId, String text, UUID clientId,
            Boolean personalized) {
        // ------------- [1]. A retried request returns what the first attempt accepted -------------
        UUID user = userDirectory.requireCurrentUserId();
        String fingerprint = TutorDelivery.fingerprint("branch", conversationId, questionId, text, personalized);
        var replayed = access.replay(user, clientId, fingerprint);
        if (replayed.isPresent())
            return replayed.get();
        // ------------- [2]. Tutor on, quota left, and the branch starts at a learner question -------------
        access.requireEnabled();
        access.requireQuota(user);
        var source = access.lockOwned(conversationId, user);
        var original = access.ownedMessage(conversationId, questionId, false);
        if (original.isSummary())
            throw new ConflictException("TUTOR_MEMORY_ACTION", "Start a regular question to continue learning");
        if (original.getRole() != TutorMessageRole.USER)
            throw new BadRequestException("TUTOR_BRANCH_QUESTION", "Choose a learner question");
        // ------------- [3]. A new conversation with the same mode and context -------------
        var now = clock.instant();
        String mode = TutorModes.saved(source.getTopic());
        var conversation = conversationRepo.save(TutorConversation.start(user, text, mode, now));
        conversation.configureLearningContext(personalized == null ? source.isUseLearningContext() : personalized);
        conversation.linkSubmittedExam(source.getExamAttemptId(), source.getExamQuestionId());
        // ------------- [4]. Copy the finished messages before that question -------------
        var copies = new ArrayList<TutorMessage>();
        for (var old : historyBefore(conversationId, original.getOrderNo())) {
            if (old.getStatus() != TutorMessageStatus.READY)
                continue;
            TutorMessage copy;
            if (old.getRole() == TutorMessageRole.USER)
                copy = TutorMessage.fromLearner(conversation.getId(), copies.size() + 1, old.getContent());
            else {
                copy = TutorMessage.awaitingReply(conversation.getId(), copies.size() + 1);
                copy.attachSources(old.getSourcesJson());
                copy.answer(old.getContent(), old.getModel(), TutorPrompt.VERSION, old.getInputTokens(),
                        old.getOutputTokens(), now);
                copy.reviewed(old.getReportStatus(), old.getCorrection());
            }
            if (old.isSummary())
                copy.markSummary();
            copies.add(messageRepo.save(copy));
            conversation.recordTurn(now);
        }
        // ------------- [5]. The new question and an empty answer, then queue the reply -------------
        var question = messageRepo.save(TutorMessage.fromLearner(conversation.getId(), copies.size() + 1, text));
        conversation.recordTurn(now);
        var answer = messageRepo.save(TutorMessage.awaitingReply(conversation.getId(), copies.size() + 2));
        conversation.recordTurn(now);
        replyJobs.enqueue(conversation, answer, copies, text, mode, user, conversation.isUseLearningContext());
        // ------------- [6]. Record the request and return the whole new conversation -------------
        requestRepo.save(TutorRequest.accepted(user, clientId, fingerprint, conversation, question, answer));
        var all = new ArrayList<TutorMessage>(copies);
        all.add(question);
        all.add(answer);
        return new TutorConversationResult(TutorConversationSummaryResult.of(conversation),
                all.stream().map(TutorMessageResult::of).toList());
    }

    @Transactional
    public TutorConversationResult send(SendTutorMessageCommand command) {
        // ------------- [1]. A retried request returns what the first attempt accepted -------------
        UUID user = userDirectory.requireCurrentUserId();
        String fingerprint = TutorDelivery.fingerprint("send", command.conversationId(), command.message(),
                command.topic(), command.mode(), command.personalized());
        if (command.examAttemptId() != null || command.examQuestionId() != null)
            fingerprint = TutorDelivery.fingerprint(fingerprint, command.examAttemptId(), command.examQuestionId());
        var replayed = access.replay(user, command.clientMessageId(), fingerprint);
        if (replayed.isPresent())
            return replayed.get();
        // ------------- [2]. The tutor is on; an existing conversation is open and idle -------------
        access.requireEnabled();
        String mode = TutorModes.requested(command.mode());
        TutorConversation conversation = command.conversationId() == null ? null
                : access.lockOwned(command.conversationId(), user);
        if (conversation != null)
            TutorAccessService.requireOpen(conversation);
        if (conversation != null)
            mode = TutorModes.saved(conversation.getTopic());
        List<TutorMessage> history = conversation == null ? List.of()
                : historyBefore(conversation.getId(), Integer.MAX_VALUE);
        if (conversation != null
                && messageRepo.existsByTutorConversationIdAndStatus(conversation.getId(), TutorMessageStatus.PENDING))
            throw new ConflictException("TUTOR_REPLY_PENDING", "Wait for the current answer");
        // ------------- [3]. The user has quota; start a conversation if there is none -------------
        access.requireQuota(user);
        Instant now = clock.instant();
        if (conversation == null)
            conversation = conversationRepo.save(TutorConversation.start(user, command.message(), mode, now));
        conversation.linkSubmittedExam(command.examAttemptId(), command.examQuestionId());
        if (command.personalized() != null)
            conversation.configureLearningContext(command.personalized());
        // ------------- [4]. The question and an empty answer, then queue the reply -------------
        int order = conversation.getMessageCount() + 1;
        TutorMessage question = messageRepo
                .save(TutorMessage.fromLearner(conversation.getId(), order, command.message()));
        TutorMessage answer = messageRepo.save(TutorMessage.awaitingReply(conversation.getId(), order + 1));
        conversation.recordTurn(now);
        conversation.recordTurn(now);
        replyJobs.enqueue(conversation, answer, history, command.message(), mode, user,
                conversation.isUseLearningContext());
        // ------------- [5]. Record the request -------------
        if (command.clientMessageId() != null)
            requestRepo.save(TutorRequest.accepted(user, command.clientMessageId(), fingerprint, conversation, question,
                    answer));
        return TutorConversationResult.pair(conversation, question, answer);
    }

    @Transactional(readOnly = true)
    public TutorConversationResult receipt(UUID clientMessageId) {
        UUID user = userDirectory.requireCurrentUserId();
        TutorRequest request = requestRepo.findByUserIdAndClientMessageId(user, clientMessageId).orElseThrow(
                () -> new NotFoundException("TUTOR_REQUEST_NOT_FOUND", "This request has not been accepted"));
        return TutorConversationResult.pair(access.requireOwned(request.getConversationId(), user),
                messageRepo.findById(request.getQuestionId()).orElseThrow(),
                messageRepo.findById(request.getAnswerId()).orElseThrow());
    }

    @Transactional
    public TutorConversationResult restart(UUID conversationId, UUID messageId, UUID clientMessageId,
            boolean regenerate) {
        // ------------- [1]. A retried request returns what the first attempt accepted -------------
        UUID user = userDirectory.requireCurrentUserId();
        String fingerprint = TutorDelivery.fingerprint(regenerate ? "regenerate" : "retry", conversationId, messageId);
        var replayed = access.replay(user, clientMessageId, fingerprint);
        if (replayed.isPresent())
            return replayed.get();
        // ------------- [2]. The last regular answer of an open conversation, and quota for another try -------------
        access.requireEnabled();
        TutorConversation conversation = access.lockOwned(conversationId, user);
        TutorAccessService.requireOpen(conversation);
        TutorMessage answer = access.ownedMessage(conversationId, messageId, true);
        if (answer.isSummary())
            throw new ConflictException("TUTOR_MEMORY_ACTION", "Use the memory controls to create a new summary");
        if (answer.getOrderNo() != conversation.getMessageCount())
            throw new ConflictException("TUTOR_REPLY_HAS_FOLLOWUPS",
                    "Only the last reply can be restarted; start a new conversation otherwise");
        access.requireQuota(user);
        // ------------- [3]. Keep the old answer in history, reset it and queue it again -------------
        TutorMessage question = messageRepo.findByTutorConversationIdAndOrderNo(conversationId, answer.getOrderNo() - 1)
                .orElseThrow(() -> new NotFoundException("TUTOR_QUESTION_NOT_FOUND", "The question is unavailable"));
        TutorReplyVersion snapshot = TutorReplyVersion.snapshot(answer);
        answer.restart(regenerate);
        versionRepo.save(snapshot);
        replyJobs.enqueue(conversation, answer, historyBefore(conversationId, question.getOrderNo()),
                question.getContent(), TutorModes.saved(conversation.getTopic()), user,
                conversation.isUseLearningContext());
        // ------------- [4]. Record the request -------------
        requestRepo.save(TutorRequest.accepted(user, clientMessageId, fingerprint, conversation, question, answer));
        return TutorConversationResult.pair(conversation, question, answer);
    }

    @Transactional(readOnly = true)
    public TutorUsageResult usage() {
        var usage = aiJobQueue.usage(userDirectory.requireCurrentUserId());
        boolean active = access.accepting();
        return new TutorUsageResult(active, usage.limit(), usage.used(), Math.max(0, usage.limit() - usage.used()),
                usage.resetsAt(), MAX_MESSAGE_LENGTH, active && streamingEnabled, active && voiceEnabled,
                policy.allowedModes(), List.of("EXAM"), true);
    }

    private List<TutorMessage> historyBefore(UUID id, int order) {
        List<TutorMessage> history = new ArrayList<>(messageRepo.recentContext(id, order, PageRequest.of(0, 10)));
        Collections.reverse(history);
        return history;
    }
}
