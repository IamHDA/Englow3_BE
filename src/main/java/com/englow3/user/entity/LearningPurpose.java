package com.englow3.user.entity;

import java.util.Arrays;
import java.util.Optional;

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
