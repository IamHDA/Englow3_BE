package com.englow3.roadmap.query;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.roadmap.entity.RoadmapContentKind;

import lombok.RequiredArgsConstructor;

/**
 * How far a learner has got with scheduled content, 0-100, worked out from their activity on every read. A declared,
 * read-only cross-module read of the activity tables (recorded in {@code docs/module-map.md}); the roadmap stores no
 * progress of its own, so it can never disagree with what the learner did.
 * <ul>
 * <li>Flashcard set: share of its cards reviewed at least once.</li>
 * <li>Dictation lesson: share of its sentences attempted.</li>
 * <li>Quiz: best scored percentage.</li>
 * <li>Speaking prompt: best pronunciation score.</li>
 * <li>Translation set: share of its sentences with a graded attempt - completion of the set, as for the dictation
 * lesson and flashcard set it resembles, and the same "graded / total" the translation library shows beside each set. A
 * queued or failed attempt has no grade yet, so it does not count.</li>
 * <li>Exam part (Writing/Speaking): 100 once a {@code PRACTICE} attempt of the learner covers the part and that
 * attempt's section for the part's skill is {@code SUBMITTED} (the daily path's rule for a practised part), else
 * 0.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class ItemProgressQuery {

    private final JdbcClient jdbc;

    public Map<UUID, Integer> percentDone(UUID userId, Map<RoadmapContentKind, ? extends Collection<UUID>> ids) {
        Map<UUID, Integer> done = new HashMap<>();
        ids.forEach((kind, contentIds) -> {
            if (!contentIds.isEmpty()) {
                read(sql(kind), userId, contentIds).forEach(row -> done.put(row.id(), row.percent()));
            }
        });
        return done;
    }

    private record Row(UUID id, int percent) {
    }

    private List<Row> read(String sql, UUID userId, Collection<UUID> ids) {
        return jdbc.sql(sql).param("userId", userId).param("ids", ids)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class),
                        Math.max(0, Math.min(100, (int) Math.floor(rs.getDouble("percent"))))))
                .list();
    }

    private static String sql(RoadmapContentKind kind) {
        return switch (kind) {
            case FLASHCARD_SET -> """
                    select f.flashcard_set_id as id,
                           100.0 * count(r.id) / nullif(count(*), 0) as percent
                      from flashcards f
                      left join flashcard_reviews r
                        on r.flashcard_id = f.id and r.user_id = :userId and r.last_reviewed_at is not null
                     where f.flashcard_set_id in (:ids)
                     group by f.flashcard_set_id
                    """;
            case DICTATION_LESSON -> """
                    select s.dictation_lesson_id as id,
                           100.0 * count(distinct a.dictation_sentence_id) / nullif(count(distinct s.id), 0) as percent
                      from dictation_sentences s
                      left join dictation_attempts a on a.dictation_sentence_id = s.id and a.user_id = :userId
                     where s.dictation_lesson_id in (:ids)
                     group by s.dictation_lesson_id
                    """;
            case QUIZ -> """
                    select quiz_id as id, max(score_percentage) as percent from quiz_attempts
                     where user_id = :userId and status = 'SCORED' and quiz_id in (:ids)
                     group by quiz_id
                    """;
            case SPEAKING_PROMPT -> """
                    select speaking_prompt_id as id, max(pronunciation_percent) as percent from speaking_attempts
                     where user_id = :userId and status = 'ASSESSED' and speaking_prompt_id in (:ids)
                     group by speaking_prompt_id
                    """;
            case TRANSLATION_SET -> """
                    select i.translation_set_id as id,
                           100.0 * count(distinct a.translation_item_id) / nullif(count(distinct i.id), 0) as percent
                      from translation_items i
                      left join translation_attempts a
                        on a.translation_item_id = i.id and a.user_id = :userId and a.status = 'GRADED'
                     where i.translation_set_id in (:ids)
                     group by i.translation_set_id
                    """;
            case EXAM_PART -> """
                    select p.id as id, 100 as percent
                      from section_parts p
                      join exam_sections s on s.id = p.exam_section_id
                     where p.id in (:ids)
                       and exists (select 1
                                     from exam_attempt_parts ap
                                     join exam_attempts a on a.id = ap.exam_attempt_id and a.user_id = :userId
                                          and a.mode = 'PRACTICE'
                                     join attempt_section_results r on r.exam_attempt_id = a.id
                                          and r.section_type = s.section_type and r.status = 'SUBMITTED'
                                    where ap.section_part_id = p.id)
                    """;
        };
    }
}
