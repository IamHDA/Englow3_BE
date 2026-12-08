package com.englow3.roadmap.entity;

public enum RoadmapStatus {
    GENERATING,
    ACTIVE,
    FAILED, COMPLETED,
    SUPERSEDED,
    ABANDONED;

    public boolean isOpen() {
        return this == GENERATING || this == ACTIVE;
    }
}
