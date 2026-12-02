package com.englow3.roadmap.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.function.BiFunction;

import com.englow3.exam.api.ScoredExamAttemptReader.SectionScore;
import com.englow3.roadmap.entity.CefrLevel;

/**
 * What a sitting of the LEVEL_CHECK paper shows so far: each section's band, the band of the written parts alone while
 * the spoken part has no marks, and the combined band once the sitting is scored. READING holds vocabulary and grammar.
 *
 * @param speakingSkipped
 *            the learner left the Speaking section out
 * @param provisionalLevel
 *            the written parts alone, until there is a final level; null when a written part has no marks
 * @param resultLevel
 *            null until the sitting is scored
 */
public record LevelCheckReading(CefrLevel vocabularyLevel, CefrLevel listeningLevel, CefrLevel speakingLevel,
        boolean speakingSkipped, CefrLevel provisionalLevel, CefrLevel resultLevel) {

    static final String VOCABULARY = "READING";
    static final String LISTENING = "LISTENING";
    static final String SPEAKING = "SPEAKING";
    static final String SKIPPED = "SKIPPED";

    /**
     * @param bandOf
     *            a section type and its percentage of points as a band
     */
    public static LevelCheckReading of(List<SectionScore> sections, boolean scored,
            BiFunction<String, BigDecimal, CefrLevel> bandOf) {
        CefrLevel vocabulary = levelOf(sections, VOCABULARY, bandOf);
        CefrLevel listening = levelOf(sections, LISTENING, bandOf);
        CefrLevel speaking = levelOf(sections, SPEAKING, bandOf);
        boolean skipped = sections.stream()
                .anyMatch(section -> SPEAKING.equals(section.sectionType()) && SKIPPED.equals(section.status()));
        // A paper without a Speaking section is judged on the written parts, like a skipped one.
        boolean speakingCounts = sections.stream()
                .anyMatch(section -> SPEAKING.equals(section.sectionType()) && !SKIPPED.equals(section.status()));
        CefrLevel written = vocabulary != null && listening != null ? LevelCombiner.combine(vocabulary, listening, null)
                : null;
        CefrLevel result = null;
        if (scored && written != null) {
            if (!speakingCounts) {
                result = written;
            } else if (speaking != null) {
                result = LevelCombiner.combine(vocabulary, listening, speaking);
            }
        }
        return new LevelCheckReading(vocabulary, listening, speaking, skipped, result == null ? written : null, result);
    }

    /** A section's share of its points as a band; null while the section has no marks. */
    private static CefrLevel levelOf(List<SectionScore> sections, String sectionType,
            BiFunction<String, BigDecimal, CefrLevel> bandOf) {
        return sections.stream().filter(section -> sectionType.equals(section.sectionType()))
                .filter(section -> section.awarded() != null && section.max() != null && section.max().signum() > 0)
                .findFirst().map(section -> bandOf.apply(sectionType, section.awarded()
                        .multiply(BigDecimal.valueOf(100)).divide(section.max(), 2, RoundingMode.DOWN)))
                .orElse(null);
    }
}
