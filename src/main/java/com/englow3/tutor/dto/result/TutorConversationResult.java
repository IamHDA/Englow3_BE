package com.englow3.tutor.dto.result;

import java.util.List;

import com.englow3.tutor.entity.TutorConversation;
import com.englow3.tutor.entity.TutorMessage;

public record TutorConversationResult(TutorConversationSummaryResult conversation, List<TutorMessageResult> messages) {

    /** A conversation with one question and its answer. */
    public static TutorConversationResult pair(TutorConversation conversation, TutorMessage question,
            TutorMessage answer) {
        return new TutorConversationResult(TutorConversationSummaryResult.of(conversation),
                List.of(TutorMessageResult.of(question), TutorMessageResult.of(answer)));
    }
}
