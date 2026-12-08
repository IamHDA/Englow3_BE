package com.englow3.dictation.query;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import com.englow3.dictation.dto.result.*;
import com.englow3.dictation.helper.DictationScorer;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class DictationCatalogueQuery {
    private final JdbcClient jdbc;

    public DictationCatalogueResult read(UUID user, String topic, String title, String level, String progress,
            String order, Pageable pageable) {
        // ------------- [1]. The chosen order, then titles with their numbers compared as numbers -------------
        String levelOrder = "case target_level when 'A1' then 1 when 'A2' then 2 when 'B1' then 3 when 'B2' then 4 when 'C1' then 5 when 'C2' then 6 else 7 end";
        String sort = switch (order) {
            case "newest" -> "published_at desc nulls last," + levelOrder;
            case "difficulty" -> levelOrder + ", sentence_count";
            case "progress" -> "coalesce(completed_count::numeric/nullif(sentence_count,0),0) desc," + levelOrder;
            default -> "last_practised_at desc nulls last," + levelOrder;
        };
        sort += ",lower(regexp_replace(title,'[0-9]+','','g')),((regexp_match(title,'[0-9]+'))[1])::numeric nulls first,lower(title),id";
        // ------------- [2]. One query: the learner's progress per lesson, the filtered page, its total and the lesson
        // to resume -------------
        String sql = """
                with best as (
                  select dictation_sentence_id, max(accuracy_percent) as accuracy
                  from dictation_attempts where user_id=:user group by dictation_sentence_id
                ), sentence_totals as (
                  select s.dictation_lesson_id, count(*) as sentence_count,
                    count(*) filter(where b.accuracy>=:threshold) as completed_count,
                    sum(s.audio_duration_seconds) as duration
                  from dictation_sentences s left join best b on b.dictation_sentence_id=s.id
                  group by s.dictation_lesson_id
                ), recent as (
                  select dictation_lesson_id,max(attempted_at) as last_practised_at
                  from dictation_attempts where user_id=:user group by dictation_lesson_id
                ), catalogue as (
                  select l.id,l.slug,l.title,l.topic,l.target_level,l.published_at,
                    coalesce(s.sentence_count,0) as sentence_count, coalesce(s.completed_count,0) as completed_count,
                    coalesce(s.duration,0) as duration,r.last_practised_at
                  from dictation_lessons l left join sentence_totals s on s.dictation_lesson_id=l.id
                  left join recent r on r.dictation_lesson_id=l.id where l.status='PUBLISHED'
                ), filtered as (
                  select * from catalogue where (:topic is null or topic=:topic)
                    and (:title is null or lower(title) like '%'||lower(cast(:title as text))||'%')
                    and (:level is null or target_level=:level)
                    and (:progress is null or case when completed_count=0 then 'NOT_STARTED'
                      when completed_count>=sentence_count then 'COMPLETED' else 'IN_PROGRESS' end=:progress)
                )
                select p.*,t.total,
                  h.id as resume_id,h.slug as resume_slug,h.title as resume_title,h.topic as resume_topic,
                  h.target_level as resume_target_level,h.published_at as resume_published_at,
                  h.sentence_count as resume_sentence_count,h.completed_count as resume_completed_count,
                  h.duration as resume_duration,h.last_practised_at as resume_last_practised_at
                from (select count(*) as total from filtered) t
                left join lateral (select * from filtered order by __ORDER__ limit :limit offset :offset) p on true
                left join lateral (select * from catalogue where last_practised_at is not null
                  order by last_practised_at desc,id limit 1) h on true
                """.replace("__ORDER__", sort);
        // ------------- [3]. Run it and split the rows into the page and the resume card -------------
        var rows = jdbc.sql(sql).param("user", user).param("threshold", DictationScorer.COMPLETION_THRESHOLD)
                .param("topic", topic, Types.VARCHAR).param("title", title, Types.VARCHAR)
                .param("level", level, Types.VARCHAR).param("progress", progress, Types.VARCHAR)
                .param("limit", Math.min(100, pageable.getPageSize())).param("offset", pageable.getOffset())
                .query((rs, n) -> new Row(summary(rs, ""), summary(rs, "resume_"), rs.getLong("total"))).list();
        var first = rows.getFirst();
        return new DictationCatalogueResult(
                new PageImpl<>(rows.stream().map(Row::lesson).filter(Objects::nonNull).toList(), pageable,
                        first.total()),
                first.resume());
    }

    private static DictationLessonSummaryResult summary(ResultSet rs, String prefix) throws SQLException {
        UUID id = rs.getObject(prefix + "id", UUID.class);
        if (id == null)
            return null;
        return new DictationLessonSummaryResult(id, rs.getString(prefix + "slug"), rs.getString(prefix + "title"),
                rs.getString(prefix + "topic"), rs.getString(prefix + "target_level"),
                rs.getLong(prefix + "sentence_count"), rs.getLong(prefix + "completed_count"),
                rs.getInt(prefix + "duration"), instant(rs, prefix + "last_practised_at"),
                instant(rs, prefix + "published_at"));
    }

    private static Instant instant(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }

    private record Row(DictationLessonSummaryResult lesson, DictationLessonSummaryResult resume, long total) {
    }
}
