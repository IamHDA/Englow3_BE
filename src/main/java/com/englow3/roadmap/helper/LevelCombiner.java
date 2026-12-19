package com.englow3.roadmap.helper;

import com.englow3.roadmap.entity.CefrLevel;

public final class LevelCombiner {

    static final int VOCABULARY_WEIGHT = 40;
    static final int LISTENING_WEIGHT = 30;
    static final int SPEAKING_WEIGHT = 30;

    private LevelCombiner() {
    }

    public static CefrLevel combine(CefrLevel vocabulary, CefrLevel listening, CefrLevel speaking) {
        boolean withSpeaking = speaking != null;
        long total = VOCABULARY_WEIGHT + LISTENING_WEIGHT + (withSpeaking ? SPEAKING_WEIGHT : 0);
        long weighted = (long) vocabulary.rank() * VOCABULARY_WEIGHT + (long) listening.rank() * LISTENING_WEIGHT
                + (withSpeaking ? (long) speaking.rank() * SPEAKING_WEIGHT : 0);
        return CefrLevel.ofRank((int) (weighted / total));
    }
}
