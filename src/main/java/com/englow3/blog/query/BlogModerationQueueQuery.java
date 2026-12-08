package com.englow3.blog.query;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.blog.dto.projection.QueueRow;
import com.englow3.blog.dto.projection.TargetPreviewRow;
import com.englow3.blog.entity.BlogQueueSort;
import com.englow3.blog.entity.BlogReportReason;
import com.englow3.blog.entity.BlogReportStatus;
import com.englow3.blog.entity.BlogTargetType;
import com.englow3.shared.persistence.SqlTime;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class BlogModerationQueueQuery {

    static final int BODY_HEAD_LENGTH = 400;

    private final JdbcClient jdbcClient;

    public List<QueueRow> queue(BlogTargetType type, BlogQueueSort sort, int limit, int offset) {
        // ------------- [1]. Order chosen from fixed values, never from the caller's text -------------
        String order = switch (sort) {
            case OLDEST -> "min(r.created_at), r.target_id";
            case MOST_REPORTED -> "count(*) desc, min(r.created_at), r.target_id";
        };
        // ------------- [2]. Open reports grouped by target -------------
        Map<String, Object> params = new HashMap<>();
        params.put("open", BlogReportStatus.OPEN.name());
        params.put("limit", limit);
        params.put("offset", offset);
        return jdbcClient
                .sql("""
                        select r.target_type, r.target_id,
                               count(*) as open_reports,
                               array_agg(distinct r.reason) as reasons,
                               min(r.created_at) as first_reported_at,
                               max(r.created_at) as last_reported_at
                          from blog_reports r
                         where r.status = :open""" + typeCondition(type, params)
                        + " group by r.target_type, r.target_id order by " + order + " limit :limit offset :offset")
                .params(params)
                .query((rs, rowNum) -> new QueueRow(BlogTargetType.valueOf(rs.getString("target_type")),
                        rs.getObject("target_id", UUID.class), rs.getLong("open_reports"),
                        reasons(rs.getArray("reasons")), SqlTime.read(rs, "first_reported_at"),
                        SqlTime.read(rs, "last_reported_at")))
                .list();
    }

    public long count(BlogTargetType type) {
        Map<String, Object> params = new HashMap<>();
        params.put("open", BlogReportStatus.OPEN.name());
        return jdbcClient
                .sql("select count(*) from (select 1 from blog_reports r where r.status = :open"
                        + typeCondition(type, params) + " group by r.target_type, r.target_id) open_groups")
                .params(params).query(Long.class).single();
    }

    public List<TargetPreviewRow> previews(Collection<UUID> postIds, Collection<UUID> commentIds) {
        List<TargetPreviewRow> rows = new ArrayList<>();
        // ------------- [1]. Posts: title and the start of the body -------------
        if (!postIds.isEmpty()) {
            rows.addAll(jdbcClient.sql("""
                    select id, author_id, title, left(body, :bodyHeadLength) as body_head, status, created_at
                      from blog_posts
                     where id in (:ids)
                    """).param("bodyHeadLength", BODY_HEAD_LENGTH).param("ids", postIds)
                    .query((rs, rowNum) -> new TargetPreviewRow(BlogTargetType.POST, rs.getObject("id", UUID.class),
                            rs.getObject("author_id", UUID.class), rs.getString("title"), rs.getString("body_head"),
                            rs.getString("status"), SqlTime.read(rs, "created_at"), null))
                    .list());
        }
        // ------------- [2]. Comments: the start of the body and the post they sit under -------------
        if (!commentIds.isEmpty()) {
            rows.addAll(jdbcClient.sql("""
                    select c.id, c.author_id, left(c.body, :bodyHeadLength) as body_head, c.status, c.created_at,
                           c.post_id, p.title as post_title
                      from blog_comments c
                      join blog_posts p on p.id = c.post_id
                     where c.id in (:ids)
                    """).param("bodyHeadLength", BODY_HEAD_LENGTH).param("ids", commentIds)
                    .query((rs, rowNum) -> new TargetPreviewRow(BlogTargetType.COMMENT, rs.getObject("id", UUID.class),
                            rs.getObject("author_id", UUID.class), rs.getString("post_title"),
                            rs.getString("body_head"), rs.getString("status"), SqlTime.read(rs, "created_at"),
                            rs.getObject("post_id", UUID.class)))
                    .list());
        }
        return rows;
    }

    private static String typeCondition(BlogTargetType type, Map<String, Object> params) {
        if (type == null) {
            return "";
        }
        params.put("type", type.name());
        return " and r.target_type = :type";
    }

    private static List<BlogReportReason> reasons(Array array) throws SQLException {
        String[] names = (String[]) array.getArray();
        List<BlogReportReason> reasons = new ArrayList<>(names.length);
        for (String name : names) {
            reasons.add(BlogReportReason.valueOf(name));
        }
        return reasons;
    }
}
