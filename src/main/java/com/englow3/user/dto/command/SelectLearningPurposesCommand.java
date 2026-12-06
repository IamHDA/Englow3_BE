package com.englow3.user.dto.command;

import java.util.Set;

import com.englow3.user.entity.WorkField;

/**
 * @param primaryPurposeId
 *            the purpose that comes first; may be null when only one is chosen
 * @param workField
 *            the field the learner works in, with the work purpose only
 * @param workFieldOther
 *            the learner's own words for an OTHER field
 */
public record SelectLearningPurposesCommand(Set<Integer> purposeIds, Integer primaryPurposeId, WorkField workField,
        String workFieldOther) {
}
