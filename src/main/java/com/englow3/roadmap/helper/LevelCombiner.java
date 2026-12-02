package com.englow3.roadmap.helper;

import com.englow3.roadmap.entity.CefrLevel;

/**
 * Combines the parts of a level check into one band: a weighted mean on A1 = 1 ... C2 = 6, rounded down so a learner is
 * never placed above what they showed. The weights are fixed: vocabulary 40, listening 30, speaking 30. Without a
 * spoken part the two written weights are scaled up to the whole.
 */
public final class LevelCombiner {

    static final int VOCABULARY_WEIGHT = 40;
    static final int LISTENING_WEIGHT = 30;
    static final int SPEAKING_WEIGHT = 30;

    private LevelCombiner() {
    }

    /**
     * @param speaking
     *            null when the spoken part was skipped
     */
    public static CefrLevel combine(CefrLevel vocabulary, CefrLevel listening, CefrLevel speaking) {
        boolean withSpeaking = speaking != null;
        long total = VOCABULARY_WEIGHT + LISTENING_WEIGHT + (withSpeaking ? SPEAKING_WEIGHT : 0);
        long weighted = (long) vocabulary.rank() * VOCABULARY_WEIGHT + (long) listening.rank() * LISTENING_WEIGHT
                + (withSpeaking ? (long) speaking.rank() * SPEAKING_WEIGHT : 0);
        // Integer division is the rounding down: 3.99 is still B1.
        return CefrLevel.ofRank((int) (weighted / total));
    }
}
