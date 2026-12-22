package com.englow3.grading.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.shared.persistence.SqlTime;

import lombok.RequiredArgsConstructor;
import java.sql.ResultSet;
import java.sql.SQLException;

@Component
@RequiredArgsConstructor
public class GradingReviewQuery {
    private static final String COLUMNS = """
            g.id, g.answer_id, g.submitted_by, g.skill, g.revision, g.status, g.prompt_snapshot, g.answer_text,
            g.audio_object_key, g.report, g.transcript, g.overall, a.reviewer_id as assigned_to, g.reviewer_id,
            g.note, g.created_at, g.graded_at, g.ai_report, g.ai_transcript, g.ai_overall, g.ai_drafted_at,
            """;
    private static final String FROM = """
            from answer_gradings g
            left join answer_review_assignments a on a.grading_id = g.id and a.ended_at is null
            """;
    /** Back office reads the whole queue, except the answers it wrote itself. */
    private static final String VISIBLE = """
            (:seeAll or g.submitted_by <> :actor)
            """;
    private static final String LATEST = """
            not exists (select 1 from answer_gradings newer where newer.answer_id = g.answer_id
                and newer.revision > g.revision)
            """;

    private final JdbcClient jdbc;

    public record Row(UUID id, UUID answerId, UUID submittedBy, String skill, int revision, String status,
            String promptSnapshot, String answerText, String audioObjectKey, String report, String transcript,
            BigDecimal overall, UUID assignedTo, UUID reviewerId, String note, Instant createdAt, Instant gradedAt,
            String aiReport, String aiTranscript, BigDecimal aiOverall, Instant aiDraftedAt, boolean visible) {
    }

    /**
     * Gradings that wait for a person with no AI draft, that nobody holds and that this queue never offered to the AI
     * (the AI or the automatic grading was off when they were handed in), oldest first. Reads {@code ai_jobs}, which
     * {@code ai} owns: a grading whose job failed is left to a teacher rather than tried again for ever.
     */
    public List<UUID> awaitingFirstDraft(String queueScope, Instant handedInBefore, int limit) {
        String where = " where g.status = 'NEEDS_REVIEW' and g.ai_drafted_at is null and a.grading_id is null"
                + " and g.created_at < :before and " + LATEST + """
                        and not exists (select 1 from ai_jobs j where j.job_type = 'ANSWER_GRADING'
                            and j.target_id = g.id and j.queue_scope = :scope)
                        """;
        return jdbc.sql("select g.id " + FROM + where + " order by g.created_at, g.id limit :limit")
                .param("before", SqlTime.at(handedInBefore)).param("scope", queueScope).param("limit", limit)
                .query(UUID.class).list();
    }

    /** One page of the queue; {@code skill} narrows it to Writing or Speaking, {@code null} keeps both. */
    public Page<Row> page(UUID actor, boolean seeAll, AnswerGradingStatus status, GradingSkill skill, int page,
            int size) {
        String where = " where g.status = :status and " + LATEST + " and " + VISIBLE
                + (skill == null ? "" : " and g.skill = :skill");
        var count = jdbc.sql("select count(*) " + FROM + where).param("status", status.name()).param("actor", actor)
                .param("seeAll", seeAll);
        var select = jdbc
                .sql("select " + COLUMNS + " true as visible " + FROM + where
                        + " order by g.created_at desc, g.id desc limit :size offset :offset")
                .param("status", status.name()).param("actor", actor).param("seeAll", seeAll).param("size", size)
                .param("offset", (long) page * size);
        if (skill != null) {
            count = count.param("skill", skill.name());
            select = select.param("skill", skill.name());
        }
        long total = count.query(Long.class).single();
        List<Row> rows = select.query(GradingReviewQuery::row).list();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    public Optional<Row> find(UUID id, UUID actor, boolean seeAll) {
        return jdbc
                .sql("select " + COLUMNS + " coalesce(" + VISIBLE + ", false) as visible " + FROM + " where g.id = :id")
                .param("id", id).param("actor", actor).param("seeAll", seeAll).query(GradingReviewQuery::row)
                .optional();
    }

    private static Row row(ResultSet rs, int rowNumber) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("answer_id", UUID.class),
                rs.getObject("submitted_by", UUID.class), rs.getString("skill"), rs.getInt("revision"),
                rs.getString("status"), rs.getString("prompt_snapshot"), rs.getString("answer_text"),
                rs.getString("audio_object_key"), rs.getString("report"), rs.getString("transcript"),
                rs.getBigDecimal("overall"), rs.getObject("assigned_to", UUID.class),
                rs.getObject("reviewer_id", UUID.class), rs.getString("note"), SqlTime.read(rs, "created_at"),
                SqlTime.read(rs, "graded_at"), rs.getString("ai_report"), rs.getString("ai_transcript"),
                rs.getBigDecimal("ai_overall"), SqlTime.read(rs, "ai_drafted_at"), rs.getBoolean("visible"));
    }
}
