package com.englow3.tutor.entity;

import com.englow3.shared.error.ConflictException;

/** What a back-office user can do to a tutor knowledge resource. */
public enum TutorResourceAction {
    REVISION, SUBMIT, PUBLISH, REJECT, ARCHIVE;

    public static TutorResourceAction of(String action) {
        try {
            return valueOf(action);
        } catch (IllegalArgumentException unknown) {
            throw new ConflictException("TUTOR_RESOURCE_ACTION", "Unknown resource action");
        }
    }
}
