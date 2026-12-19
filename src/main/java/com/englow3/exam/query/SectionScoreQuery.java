package com.englow3.exam.query;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.exam.api.ScoredExamAttemptReader.SectionScore;

import lombok.RequiredArgsConstructor;

/** Per-section awarded and maximum raw scores of one sitting, limited to the parts it took. */
@Component
@RequiredArgsConstructor
public class SectionScoreQuery {

    private final JdbcClient jdbc;

    public List<SectionScore> sections(UUID attemptId, UUID examId) {
        return jdbc.sql("""
                select es.section_type, coalesce(max(r.status), 'SUBMITTED') as status,
                       case when max(r.status) is null or max(r.raw_score) is not null
                            then coalesce(sum(aa.awarded_raw_score), 0) end as awarded,
                       coalesce(sum(q.max_raw_score), 0) as max
                  from exam_sections es
                  join section_parts sp on sp.exam_section_id = es.id
                  join question_sets qs on qs.section_part_id = sp.id
                  join questions q on q.question_set_id = qs.id
                  left join attempt_answers aa on aa.question_id = q.id and aa.exam_attempt_id = :attemptId
                  left join attempt_section_results r
                         on r.exam_attempt_id = :attemptId and r.section_type = es.section_type
                 where es.exam_id = :examId
                   and (not exists (select 1 from exam_attempt_parts p where p.exam_attempt_id = :attemptId)
                        or sp.id in (select p.section_part_id from exam_attempt_parts p
                                      where p.exam_attempt_id = :attemptId))
                 group by es.section_type, es.order_no
                 order by es.order_no
                """).param("attemptId", attemptId).param("examId", examId)
                .query((rs, row) -> new SectionScore(rs.getString("section_type"), rs.getBigDecimal("awarded"),
                        rs.getBigDecimal("max"), rs.getString("status")))
                .list();
    }
}
