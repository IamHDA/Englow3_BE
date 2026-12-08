package com.englow3.tutor.entity;

import com.englow3.shared.error.BadRequestException;

/** What a back-office user can do to a learner's report on a tutor answer. */
public enum TutorReportAction {
    ASSIGN, PROPOSE, RESOLVE, DISMISS;

    public static TutorReportAction of(String action) {
        try {
            return valueOf(action);
        } catch (IllegalArgumentException unknown) {
            throw new BadRequestException("TUTOR_REPORT_ACTION", "Unknown report action");
        }
    }
}
