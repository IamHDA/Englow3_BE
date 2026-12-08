package com.englow3.tutor.dto.result;

import java.util.List;

public record TutorConversationResult(TutorConversationSummaryResult conversation, List<TutorMessageResult> messages) {
}
