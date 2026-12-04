package com.englow3.roadmap.query;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.helper.RoadmapPlan.Candidate;
import com.englow3.roadmap.helper.RoadmapPlan.MockPaper;

import lombok.RequiredArgsConstructor;

/**
 * Published content a roadmap may schedule. A declared, read-only cross-module read of {@code flashcard_sets},
 * {@code dictation_lessons}, {@code quizzes}, {@code speaking_prompts}, {@code translation_sets},
 * {@code translation_items}, {@code exams}, {@code exam_sections}, {@code section_parts}, {@code question_sets} and
 * {@code questions} (recorded in {@code docs/module-map.md}), in the manner of the progress module's daily path: one
 * catalogue across six modules is one query here rather than six contracts that would each answer a single caller.
 * Nothing here writes.
 * <p>
 * Levels compare as text because the bands sort that way ('A1' &lt; 'A2' &lt; 'B1' ...).
 */
@Component
@RequiredArgsConstructor
public class ContentCatalogQuery {

    private final JdbcClient jdbc;

    /**
     * Up to {@code perKind} pieces of each kind between {@code from} and {@code to}, best-fitting level first. Content
     * with no level is offered after levelled content as general practice.
     * <p>
     * A translation set trains WRITING (putting Vietnamese into English) and takes about two minutes a sentence -
     * writing it and reading the grade - clamped as dictation is. Sets have no certificate, so every learner is offered
     * them.
     * <p>
     * Writing and Speaking come from the parts of published IELTS {@code MOCK} papers holding a written or spoken
     * response question, and only when {@code certificate} is IELTS: a roadmap has a certificate only for a learner
     * with the certificate purpose, so this is the rule the daily path uses for them (D-EXAM-1 step 5c/5d). Nobody else
     * is offered Writing or Speaking. Parts are offered whatever the stage's levels: a paper has one band and its
     * Writing/Speaking practice suits every IELTS learner, newest paper first.
     */
    public List<Candidate> candidates(CefrLevel from, CefrLevel to, String certificate, int perKind) {
        return jdbc.sql("""
                (select 'FLASHCARD_SET' as kind, s.id, s.name as title, s.target_level as level, 'VOCABULARY' as skill,
                        least(30, greatest(5, (select count(*) from flashcards f where f.flashcard_set_id = s.id) / 2))
                          as minutes
                   from flashcard_sets s
                  where s.status = 'PUBLISHED' and s.kind = 'CATALOGUE'
                    and (s.target_level is null or s.target_level between :from and :to)
                  order by s.target_level is null, s.target_level, s.published_at desc nulls last
                  limit :perKind)
                union all
                (select 'DICTATION_LESSON', d.id, d.title, d.target_level, 'LISTENING',
                        least(30, greatest(5, (select count(*) from dictation_sentences x
                                                where x.dictation_lesson_id = d.id)))
                   from dictation_lessons d
                  where d.status = 'PUBLISHED' and (d.target_level is null or d.target_level between :from and :to)
                    and (d.certificate_type is null or d.certificate_type = :certificate)
                  order by d.target_level is null, d.target_level, d.published_at desc nulls last
                  limit :perKind)
                union all
                (select 'QUIZ', q.id, q.title, q.target_level, q.category,
                        least(60, greatest(5, coalesce(q.time_limit_seconds / 60, 15)))
                   from quizzes q
                  where q.status = 'PUBLISHED' and (q.target_level is null or q.target_level between :from and :to)
                    and (q.certificate_type is null or q.certificate_type = :certificate)
                  order by q.target_level is null, q.target_level, q.published_at desc nulls last
                  limit :perKind)
                union all
                (select 'SPEAKING_PROMPT', p.id, p.title, p.target_level, 'PRONUNCIATION', 5
                   from speaking_prompts p
                  where p.status = 'PUBLISHED' and (p.target_level is null or p.target_level between :from and :to)
                  order by p.target_level is null, p.target_level, p.published_at desc nulls last
                  limit :perKind)
                union all
                (select 'TRANSLATION_SET', t.id, t.title, t.target_level, 'WRITING',
                        least(30, greatest(5, 2 * (select count(*) from translation_items x
                                                    where x.translation_set_id = t.id)))
                   from translation_sets t
                  where t.status = 'PUBLISHED' and (t.target_level is null or t.target_level between :from and :to)
                  order by t.target_level is null, t.target_level, t.published_at desc nulls last
                  limit :perKind)
                union all
                (select 'EXAM_PART', p.id, e.title || ' - ' || p.title, e.target_level, s.section_type,
                        least(60, greatest(10, coalesce(s.time_limit_seconds / 60
                          / (select count(*) from section_parts x where x.exam_section_id = s.id), 20)))
                   from section_parts p
                   join exam_sections s on s.id = p.exam_section_id and s.section_type in ('WRITING', 'SPEAKING')
                   join exams e on e.id = s.exam_id and e.status = 'PUBLISHED' and e.exam_type = 'MOCK'
                        and e.certificate_type = 'IELTS'
                  where :certificate = 'IELTS'
                    and exists (select 1 from question_sets qs join questions q on q.question_set_id = qs.id
                                 where qs.section_part_id = p.id
                                   and q.question_type in ('WRITTEN_RESPONSE', 'SPOKEN_RESPONSE'))
                  order by e.published_at desc nulls last, e.id, s.order_no,
                           p.order_no
                  limit :perKind)
                """).param("from", from.name()).param("to", to.name()).param("certificate", certificate)
                .param("perKind", perKind)
                .query((rs, row) -> new Candidate(RoadmapContentKind.valueOf(rs.getString("kind")),
                        rs.getObject("id", UUID.class), rs.getString("title"),
                        CefrLevel.parse(rs.getString("level")).orElse(null), rs.getString("skill"),
                        rs.getInt("minutes")))
                .list();
    }

    /**
     * Published mock papers of a certificate, newest first. For IELTS only papers with all four sections - a milestone
     * is passed on the overall band, which a Listening + Reading paper alone cannot give (docs/decisions.md, D-IELTS-6
     * and D-EXAM-1).
     */
    public List<MockPaper> mockPapers(String certificate) {
        if ("TOEIC".equals(certificate)) {
            long skills = jdbc.sql("""
                    select count(distinct section_type) from score_conversions
                    where certificate_type='TOEIC' and section_type in ('LISTENING','READING')
                      and certificate_variant is null and source_reference is not null
                      and effective_from <= cast(current_timestamp at time zone 'UTC' as date)
                    """).query(Long.class).single();
            if (skills != 2)
                throw new com.englow3.shared.error.ConflictException("ROADMAP_SCORE_CONFIGURATION_REQUIRED",
                        "A reviewed TOEIC score conversion must be configured before creating score-based milestones");
        }
        return jdbc.sql("""
                select e.id, e.title, e.certificate_variant from exams e
                 where e.status = 'PUBLISHED' and e.exam_type = 'MOCK' and e.certificate_type = :certificate
                   and (:certificate <> 'IELTS' or (select count(distinct s.section_type) from exam_sections s
                                                     where s.exam_id = e.id) = 4)
                 order by e.published_at desc nulls last
                 limit 20
                """).param("certificate", certificate).query((rs, row) -> new MockPaper(rs.getObject("id", UUID.class),
                rs.getString("title"), rs.getString("certificate_variant"))).list();
    }

    /** The paper each part belongs to, for the parts that still exist. */
    public Map<UUID, UUID> examIdsOfParts(Collection<UUID> partIds) {
        if (partIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, UUID> examIds = new HashMap<>();
        jdbc.sql("""
                select p.id as part_id, s.exam_id from section_parts p
                  join exam_sections s on s.id = p.exam_section_id
                 where p.id in (:ids)
                """).param("ids", partIds).query((rs, row) -> {
            examIds.put(rs.getObject("part_id", UUID.class), rs.getObject("exam_id", UUID.class));
            return null;
        }).list();
        return examIds;
    }

    /** A published level-check paper, one the learner has not sat before where there is one. */
    public Optional<UUID> levelCheckPaper(Collection<UUID> alreadyUsed) {
        List<UUID> papers = jdbc.sql("""
                select id from exams where status = 'PUBLISHED' and exam_type = 'LEVEL_CHECK'
                 order by published_at desc nulls last limit 50
                """).query(UUID.class).list();
        return freshest(papers, alreadyUsed);
    }

    private static Optional<UUID> freshest(List<UUID> newestFirst, Collection<UUID> alreadyUsed) {
        return newestFirst.stream().filter(id -> !alreadyUsed.contains(id)).findFirst()
                .or(() -> newestFirst.stream().findFirst());
    }
}
