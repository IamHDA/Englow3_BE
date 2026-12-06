package com.englow3.user.dto.command;

import java.util.Set;

/**
 * @param primaryPurposeId
 *            the purpose that comes first; may be null when only one is chosen
 */
public record SelectLearningPurposesCommand(Set<Integer> purposeIds, Integer primaryPurposeId) {
}
