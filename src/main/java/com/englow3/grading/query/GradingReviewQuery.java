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
import com.englow3.shared.persistence.SqlTime;

import lombok.RequiredArgsConstructor;

/**
 * The review queue's reads, over {@code grading}'s own tables only: the gradings that are the latest revision of their
 * answer, each with its active assignee, in one statement per page.
 * <p>
 * Who may see what is decided here, in SQL, so that a page and a single grading agree. An administrator sees all.
 * Anyone else sees never their own answer, and otherwise the gradings they hold, the ones they marked, and the waiting
 * gradings nobody holds whose prompt they wrote. {@code AnswerGradingServiceImpl.inQueueOf} states the same rule for
 * writes; change them together.
 */
@Component
@RequiredArgsConstructor
public class GradingReviewQuery {
    private static final String COLUMNS = """
            g.id, g.answer_id, g.submitted_by, g.skill, g.revision, g.status, g.prompt_snapshot, g.answer_text,
            g.audio_object_key, g.report, g.transcript, g.overall, a.reviewer_id as assigned_to, g.reviewer_id,
            g.note, g.created_at, g.graded_at,
            """;
    private static final String FROM = """
            from answer_gradings g
            left join answer_review_assignments a on a.grading_id = g.id and a.ended_at is null
            """;
    private static final String VISIBLE = """
            (:seeAll or (g.submitted_by <> :actor and (a.reviewer_id = :actor or g.reviewer_id = :actor
                or (g.status = 'NEEDS_REVIEW' and a.id is null and g.prompt_author_id = :actor))))
            """;
    private static final String LATEST = """
            not exists (select 1 from answer_gradings newer where newer.answer_id = g.answer_id
                and newer.revision > g.revision)
            """;

    private final JdbcClient jdbc;

    /**
     * What the queue returns, with the storage key rather than a link.
     *
     * @param visible
     *            whether the actor may see it; always true in a page
     */
    public record Row(UUID id, UUID answerId, UUID submittedBy, String skill, int revision, String status,
            String promptSnapshot, String answerText, String audioObjectKey, String report, String transcript,
            BigDecimal overall, UUID assignedTo, UUID reviewerId, String note, Instant createdAt, Instant gradedAt,
            boolean visible) {
    }

    /** The latest revision of each answer in a status, oldest first, as far as {@code actor} may see. */
    public Page<Row> page(UUID actor, boolean seeAll, AnswerGradingStatus status, int page, int size) {
        String where = " where g.status = :status and " + LATEST + " and " + VISIBLE;
        long total = jdbc.sql("select count(*) " + FROM + where).param("status", status.name()).param("actor", actor)
                .param("seeAll", seeAll).query(Long.class).single();
        List<Row> rows = jdbc
                .sql("select " + COLUMNS + " true as visible " + FROM + where
                        + " order by g.created_at, g.id limit :size offset :offset")
                .param("status", status.name()).param("actor", actor).param("seeAll", seeAll).param("size", size)
                .param("offset", (long) page * size).query(GradingReviewQuery::row).list();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    /** Any grading by id, even an older revision; empty only when there is none. */
    public Optional<Row> find(UUID id, UUID actor, boolean seeAll) {
        return jdbc
                .sql("select " + COLUMNS + " coalesce(" + VISIBLE + ", false) as visible " + FROM + " where g.id = :id")
                .param("id", id).param("actor", actor).param("seeAll", seeAll).query(GradingReviewQuery::row)
                .optional();
    }

    private static Row row(java.sql.ResultSet rs, int rowNumber) throws java.sql.SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("answer_id", UUID.class),
                rs.getObject("submitted_by", UUID.class), rs.getString("skill"), rs.getInt("revision"),
                rs.getString("status"), rs.getString("prompt_snapshot"), rs.getString("answer_text"),
                rs.getString("audio_object_key"), rs.getString("report"), rs.getString("transcript"),
                rs.getBigDecimal("overall"), rs.getObject("assigned_to", UUID.class),
                rs.getObject("reviewer_id", UUID.class), rs.getString("note"), SqlTime.read(rs, "created_at"),
                SqlTime.read(rs, "graded_at"), rs.getBoolean("visible"));
    }
}
