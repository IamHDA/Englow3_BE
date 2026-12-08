package com.englow3.roadmap.entity;

import java.util.Optional;
import java.util.Locale;

public enum CefrLevel {
    A1, A2, B1, B2, C1, C2;

    public int rank() {
        return ordinal() + 1;
    }

    public static CefrLevel ofRank(int rank) {
        CefrLevel[] all = values();
        return all[Math.max(1, Math.min(all.length, rank)) - 1];
    }

    public static Optional<CefrLevel> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    public boolean isAbove(CefrLevel other) {
        return compareTo(other) > 0;
    }
}
