package com.englow3.roadmap.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.function.BiFunction;

import com.englow3.exam.api.ScoredExamAttemptReader.SectionScore;
import com.englow3.roadmap.entity.CefrLevel;

public record LevelCheckReading(CefrLevel vocabularyLevel, CefrLevel listeningLevel, CefrLevel speakingLevel,
        boolean speakingSkipped, CefrLevel provisionalLevel, CefrLevel resultLevel) {

    static final String VOCABULARY = "READING";
    static final String LISTENING = "LISTENING";
    static final String SPEAKING = "SPEAKING";
    static final String SKIPPED = "SKIPPED";

    public static LevelCheckReading of(List<SectionScore> sections, boolean scored,
            BiFunction<String, BigDecimal, CefrLevel> bandOf) {
        // ------------- [1]. A level per section, and whether Speaking was skipped -------------
        CefrLevel vocabulary = levelOf(sections, VOCABULARY, bandOf);
        CefrLevel listening = levelOf(sections, LISTENING, bandOf);
        CefrLevel speaking = levelOf(sections, SPEAKING, bandOf);
        boolean skipped = sections.stream()
                .anyMatch(section -> SPEAKING.equals(section.sectionType()) && SKIPPED.equals(section.status()));
        boolean speakingCounts = sections.stream()
                .anyMatch(section -> SPEAKING.equals(section.sectionType()) && !SKIPPED.equals(section.status()));
        // ------------- [2]. Vocabulary and Listening give the written level -------------
        CefrLevel written = vocabulary != null && listening != null ? LevelCombiner.combine(vocabulary, listening, null)
                : null;
        // ------------- [3]. Once scored, Speaking joins in unless it was skipped -------------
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

    private static CefrLevel levelOf(List<SectionScore> sections, String sectionType,
            BiFunction<String, BigDecimal, CefrLevel> bandOf) {
        return sections.stream().filter(section -> sectionType.equals(section.sectionType()))
                .filter(section -> section.awarded() != null && section.max() != null && section.max().signum() > 0)
                .findFirst().map(section -> bandOf.apply(sectionType, section.awarded()
                        .multiply(BigDecimal.valueOf(100)).divide(section.max(), 2, RoundingMode.DOWN)))
                .orElse(null);
    }
}
