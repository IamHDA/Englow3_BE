package com.englow3.tutor.service;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.shared.error.ConflictException;
import com.englow3.tutor.dto.result.TutorConversationResult;
import com.englow3.tutor.dto.result.TutorMemoryResult;
import com.englow3.tutor.entity.TutorMessage;
import com.englow3.tutor.entity.TutorMessageStatus;
import com.englow3.tutor.entity.TutorRequest;
import com.englow3.tutor.helper.TutorDelivery;
import com.englow3.tutor.helper.TutorMemoryText;
import com.englow3.tutor.helper.TutorModes;
import com.englow3.tutor.repository.TutorMemoryRepository;
import com.englow3.tutor.repository.TutorMessageRepository;
import com.englow3.tutor.repository.TutorRequestRepository;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** A conversation's memory: AI-written notes that stand in for the older messages it has summarized. */
@Service
@RequiredArgsConstructor
public class TutorMemoryService {
    // A memory summary reads at most this many new messages, each clipped, plus the clipped earlier notes.
    private static final int MEMORY_BATCH_SIZE = 20;
    private static final int MEMORY_EXCERPT_CHARS = 300;
    private static final int MEMORY_NOTES_CHARS = 4_000;

    private final TutorAccessService access;
    private final TutorMessageRepository messageRepo;
    private final TutorMemoryRepository memoryRepo;
    private final TutorRequestRepository requestRepo;
    private final AiJobQueue aiJobQueue;
    private final UserDirectory userDirectory;
    private final TutorPolicyService policy;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Value("${app.tutor.memory-enabled:false}")
    private boolean memoryEnabled;

    @Transactional(readOnly = true)
    public TutorMemoryResult memory(UUID id) {
        var conversation = access.requireOwned(id, userDirectory.requireCurrentUserId());
        var memory = memoryRepo.read(id);
        UUID pending = memory.pendingMessageId() == null ? null
                : messageRepo.findById(memory.pendingMessageId())
                        .filter(m -> m.getStatus() == TutorMessageStatus.PENDING).map(TutorMessage::getId).orElse(null);
        return new TutorMemoryResult(
                memoryEnabled && access.accepting()
                        && policy.allowedModes().contains(TutorModes.saved(conversation.getTopic())),
                memory.content(), memory.throughOrder(), messageRepo.memoryRemaining(id, memory.throughOrder()),
                pending, MEMORY_BATCH_SIZE);
    }

    /** The notes a reply may use in place of the messages they cover; none while memory is switched off. */
    public TutorMemoryRepository.Row notes(UUID conversationId) {
        return memoryEnabled ? memoryRepo.read(conversationId) : new TutorMemoryRepository.Row(null, 0, 0, null);
    }

    @Transactional
    public void clearMemory(UUID id) {
        UUID user = userDirectory.requireCurrentUserId();
        aiJobQueue.lockBudget(user);
        access.lockOwned(id, user);
        memoryRepo.clear(id);
    }

    @Transactional
    public TutorConversationResult summarize(UUID id, UUID clientId) {
        // ------------- [1]. A retried request returns what the first attempt accepted -------------
        UUID user = userDirectory.requireCurrentUserId();
        String fingerprint = TutorDelivery.fingerprint("memory", id);
        var replayed = access.replay(user, clientId, fingerprint);
        if (replayed.isPresent()) {
            return replayed.get();
        }

        // ------------- [2]. Memory is on, the conversation is open and idle, and the user has quota -------------
        access.requireEnabled();
        if (!memoryEnabled) {
            throw new ConflictException("TUTOR_MEMORY_DISABLED", "Conversation memory is unavailable");
        }
        var conversation = access.lockOwned(id, user);
        TutorAccessService.requireOpen(conversation);
        if (!policy.allowedModes().contains(TutorModes.saved(conversation.getTopic()))) {
            throw new ConflictException("TUTOR_MODE_DISABLED", "This learning mode is unavailable");
        }
        if (messageRepo.existsByTutorConversationIdAndStatus(id, TutorMessageStatus.PENDING)) {
            throw new ConflictException("TUTOR_REPLY_PENDING", "Wait for the current answer");
        }
        access.requireQuota(user);

        // ------------- [3]. Take the next batch of messages the memory has not covered yet -------------
        memoryRepo.lock(id);
        var previous = memoryRepo.read(id);
        var batch = messageRepo.memoryBatch(id, previous.throughOrder(), PageRequest.of(0, MEMORY_BATCH_SIZE));
        if (batch.isEmpty()) {
            throw new ConflictException("TUTOR_MEMORY_CURRENT", "No new completed messages to summarize");
        }
        int through = batch.getLast().getOrderNo();

        // ------------- [4]. Record the request and an empty answer for the job to fill -------------
        var now = clock.instant();
        var question = TutorMessage.fromLearner(id, conversation.getMessageCount() + 1,
                "Tổng kết nội dung học và cập nhật ghi nhớ cuộc trò chuyện.");
        question.markSummary();
        question = messageRepo.save(question);
        conversation.recordTurn(now);
        var answer = TutorMessage.awaitingReply(id, conversation.getMessageCount() + 1);
        answer.markSummary();
        answer = messageRepo.save(answer);
        conversation.recordTurn(now);
        long epoch = memoryRepo.queue(id, answer.getId(), through);

        // ------------- [5]. Queue the summary job -------------
        try {
            aiJobQueue.enqueueTutorReply(answer.getId(),
                    memoryPayload(answer, epoch, through, previous.content(), batch),
                    TutorDelivery.jobKey(answer.getId(), answer.getRevision()), TutorMemoryPrompt.VERSION, user);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("Cannot serialize conversation memory");
        }
        requestRepo.save(TutorRequest.accepted(user, clientId, fingerprint, conversation, question, answer));
        messageRepo.flush();
        return TutorConversationResult.pair(conversation, question, answer);
    }

    /** The job input: the earlier notes plus short excerpts of the new messages, never whole replies. */
    private String memoryPayload(TutorMessage answer, long epoch, int through, String previousNotes,
            List<TutorMessage> batch) {
        // ------------- [1]. Excerpts of new messages; an approved correction replaces the AI's claim -------------
        var excerpts = batch.stream()
                .map(m -> Map.of("role", m.getRole().name(), "order", m.getOrderNo(), "approvedCorrection",
                        m.getCorrection() != null, "excerpt",
                        TutorMemoryText.clip(
                                m.getCorrection() == null ? m.getContent()
                                        : "Approved correction replacing the earlier AI claim: " + m.getCorrection(),
                                MEMORY_EXCERPT_CHARS)))
                .toList();
        // ------------- [2]. The prompt: earlier notes plus those excerpts -------------
        String system = TutorMemoryPrompt.SYSTEM_PROMPT;
        String prompt = "Previous unverified notes:\n" + TutorMemoryText.clip(previousNotes, MEMORY_NOTES_CHARS)
                + "\nBounded new excerpts:\n" + objectMapper.writeValueAsString(excerpts);
        // ------------- [3]. The job payload, tagged as a memory summary -------------
        var payload = objectMapper.createObjectNode();
        payload.put("messageId", answer.getId().toString());
        payload.put("revision", answer.getRevision());
        payload.put("purpose", "MEMORY");
        payload.put("memoryEpoch", epoch);
        payload.put("memoryThroughOrder", through);
        payload.put("systemPrompt", system);
        payload.put("userPrompt", prompt);
        payload.set("messages", objectMapper.valueToTree(TutorPrompt.structuredTurns(List.of(), prompt, system)));
        return objectMapper.writeValueAsString(payload);
    }
}
