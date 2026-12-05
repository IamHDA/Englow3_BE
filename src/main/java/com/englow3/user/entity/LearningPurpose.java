package com.englow3.user.entity;

import java.util.Arrays;
import java.util.Optional;

/**
 * Why a learner studies English. Only {@link #CERTIFICATE} changes behaviour - it sends the learner down the
 * certificate branch of onboarding; the rest are labels the goal reader hands to the roadmap and blog.
 * <p>
 * Until V121 this was a {@code learning_purposes} table filled by a repeatable seed migration. Nothing but that
 * migration ever wrote it, so changing the list needed a deploy either way, and every read paid a lookup to learn which
 * row was the certificate one. {@code user_learning_purposes.purpose} now stores the name, with a check constraint in
 * place of the foreign key.
 * <p>
 * {@code id} is the number the HTTP API has always used for a purpose - the seed gave the six rows 1 to 6 in this order
 * - kept so web and mobile clients that send {@code purposeIds} keep working unchanged. It never reaches the database.
 */
public enum LearningPurpose {
    CERTIFICATE(1, "Luyện thi chứng chỉ"), COMMUNICATION(2, "Giao tiếp hằng ngày"), WORK(3, "Tiếng Anh cho công việc"),
    STUDY_ABROAD(4, "Du học"), SCHOOL(5, "Học tốt trên trường"), TRAVEL(6, "Du lịch");

    private final int id;
    private final String displayName;

    LearningPurpose(int id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public int getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static Optional<LearningPurpose> fromId(int id) {
        return Arrays.stream(values()).filter(purpose -> purpose.id == id).findFirst();
    }
}
