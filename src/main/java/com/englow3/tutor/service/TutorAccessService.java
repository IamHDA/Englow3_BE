package com.englow3.tutor.service;

import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.tutor.dto.result.TutorConversationResult;
import com.englow3.tutor.entity.TutorConversation;
import com.englow3.tutor.entity.TutorMessage;
import com.englow3.tutor.repository.TutorConversationRepository;
import com.englow3.tutor.repository.TutorDataRepository;
import com.englow3.tutor.repository.TutorMessageRepository;
import com.englow3.tutor.repository.TutorRequestRepository;

import lombok.RequiredArgsConstructor;

/**
 * The checks every tutor use case shares: whose conversation it is, whether the tutor is on and the user has quota, and
 * the answer a retried request already got. Runs inside the caller's transaction.
 */
@Service
@RequiredArgsConstructor
public class TutorAccessService {

    private final TutorConversationRepository conversationRepo;
    private final TutorMessageRepository messageRepo;
    private final TutorRequestRepository requestRepo;
    private final TutorDataRepository dataRepo;
    private final AiJobQueue aiJobQueue;
    private final TutorPolicyService policy;

    @Value("${app.ai.enabled:false}")
    private boolean enabled;

    /** The tutor is switched on and the policy lets it take requests. */
    public boolean accepting() {
        return enabled && policy.accepting();
    }

    public void requireEnabled() {
        if (!accepting())
            throw new ConflictException("TUTOR_DISABLED", "The tutor is currently unavailable");
    }

    public void requireQuota(UUID user) {
        if (!aiJobQueue.hasDailyAllowance(user))
            throw new ConflictException("TUTOR_DAILY_LIMIT_REACHED", "Today's AI allowance has been reached");
    }

    /**
     * Locks the user's AI budget, refuses a request whose Tutor data was deleted, and returns what a retried request's
     * first attempt accepted.
     */
    public Optional<TutorConversationResult> replay(UUID user, UUID clientId, String fingerprint) {
        aiJobQueue.lockBudget(user);
        if (dataRepo.deleted(user, clientId))
            throw new ConflictException("TUTOR_REQUEST_REMOVED", "This request belongs to deleted Tutor data");
        if (clientId == null)
            return Optional.empty();
        return requestRepo.findByUserIdAndClientMessageId(user, clientId).map(prior -> {
            if (!prior.getFingerprint().equals(fingerprint))
                throw new ConflictException("TUTOR_REQUEST_CONFLICT", "This request ID belongs to a different action");
            return TutorConversationResult.pair(requireOwned(prior.getConversationId(), user),
                    messageRepo.findById(prior.getQuestionId()).orElseThrow(),
                    messageRepo.findById(prior.getAnswerId()).orElseThrow());
        });
    }

    public TutorConversation requireOwned(UUID id, UUID user) {
        return conversationRepo.findByIdAndUserId(id, user)
                .orElseThrow(() -> new NotFoundException("TUTOR_CONVERSATION_NOT_FOUND", "Conversation not found"));
    }

    public TutorConversation lockOwned(UUID id, UUID user) {
        return conversationRepo.lockOwned(id, user)
                .orElseThrow(() -> new NotFoundException("TUTOR_CONVERSATION_NOT_FOUND", "Conversation not found"));
    }

    public TutorMessage ownedMessage(UUID conversationId, UUID id, boolean lock) {
        return (lock ? messageRepo.lockById(id) : messageRepo.findByIdAndTutorConversationId(id, conversationId))
                .filter(m -> m.getTutorConversationId().equals(conversationId))
                .orElseThrow(() -> new NotFoundException("TUTOR_MESSAGE_NOT_FOUND", "No message in this conversation"));
    }

    public static void requireOpen(TutorConversation conversation) {
        if (conversation.isArchived())
            throw new ConflictException("TUTOR_CONVERSATION_ARCHIVED", "Restore this conversation first");
    }
}
