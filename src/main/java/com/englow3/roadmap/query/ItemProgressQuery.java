package com.englow3.roadmap.query;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.roadmap.entity.RoadmapContentKind;

import lombok.RequiredArgsConstructor;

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

    /** The content ids that still exist: roadmap_items.content_id has no foreign key, so content can vanish. */
    public Set<UUID> existing(Map<RoadmapContentKind, ? extends Collection<UUID>> ids) {
        Set<UUID> found = new HashSet<>();
        ids.forEach((kind, contentIds) -> {
            if (!contentIds.isEmpty()) {
                found.addAll(jdbc.sql("select id from " + table(kind) + " where id in (:ids)").param("ids", contentIds)
                        .query(UUID.class).list());
            }
        });
        return found;
    }

    private static String table(RoadmapContentKind kind) {
        return switch (kind) {
            case FLASHCARD_SET -> "flashcard_sets";
            case DICTATION_LESSON -> "dictation_lessons";
            case EXAM_PART -> "section_parts";
        };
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
