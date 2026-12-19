package com.englow3.blog.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.blog.dto.projection.PostListFilter;
import com.englow3.blog.dto.projection.PostSummaryRow;
import com.englow3.blog.dto.projection.PostTagRow;
import com.englow3.blog.dto.projection.SavedPostsFilter;
import com.englow3.blog.entity.BlogCommentStatus;
import com.englow3.blog.entity.BlogPostStatus;
import com.englow3.blog.entity.BlogTagKind;
import com.englow3.shared.persistence.SqlTime;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class BlogPostListQuery {

    static final int BODY_HEAD_LENGTH = 1200;

    private static final char LIKE_ESCAPE = '!';

    private static final String SELECT_SUMMARY = """
            select p.id, p.author_id, p.title, p.status, left(p.body, :bodyHeadLength) as body_head,
                   p.created_at, p.edited_at,
                   (select count(*) from blog_post_likes l where l.post_id = p.id) as like_count,
                   (select count(*) from blog_comments c
                     where c.post_id = p.id and c.status = :commentVisible) as comment_count,
                   exists (select 1 from blog_post_likes l
                            where l.post_id = p.id and l.user_id = :viewer) as liked_by_me,
                   exists (select 1 from blog_post_saves sv
                            where sv.post_id = p.id and sv.user_id = :viewer) as saved_by_me
              from blog_posts p
            """;

    private final JdbcClient jdbcClient;

    public List<PostSummaryRow> list(PostListFilter filter) {
        // ------------- [1]. Filters and an order chosen from fixed values -------------
        Where where = where(filter);
        String order = switch (filter.sort()) {
            case NEWEST -> "p.created_at desc, p.id";
            case MOST_LIKED -> "like_count desc, p.created_at desc, p.id";
        };
        // ------------- [2]. Parameters, then the page -------------
        Map<String, Object> params = new HashMap<>(where.params());
        params.put("viewer", filter.viewerId());
        params.put("bodyHeadLength", BODY_HEAD_LENGTH);
        params.put("commentVisible", BlogCommentStatus.VISIBLE.name());
        params.put("limit", filter.limit());
        params.put("offset", filter.offset());
        return jdbcClient.sql(SELECT_SUMMARY + where.sql() + " order by " + order + " limit :limit offset :offset")
                .params(params).query(BlogPostListQuery::summaryRow).list();
    }

    public List<PostSummaryRow> listSaved(SavedPostsFilter filter) {
        Where where = savedWhere(filter);
        Map<String, Object> params = new HashMap<>(where.params());
        params.put("viewer", filter.viewerId());
        params.put("bodyHeadLength", BODY_HEAD_LENGTH);
        params.put("commentVisible", BlogCommentStatus.VISIBLE.name());
        params.put("limit", filter.limit());
        params.put("offset", filter.offset());
        return jdbcClient.sql(SELECT_SUMMARY + where.sql() + """
                 order by (select sv.created_at from blog_post_saves sv
                            where sv.post_id = p.id and sv.user_id = :viewer) desc, p.id
                 limit :limit offset :offset
                """).params(params).query(BlogPostListQuery::summaryRow).list();
    }

    public long countSaved(SavedPostsFilter filter) {
        Where where = savedWhere(filter);
        return jdbcClient.sql("select count(*) from blog_posts p" + where.sql()).params(where.params())
                .query(Long.class).single();
    }

    public List<PostSummaryRow> rowsOf(Collection<UUID> postIds, UUID viewerId) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql(SELECT_SUMMARY + " where p.id in (:ids)").param("ids", postIds).param("viewer", viewerId)
                .param("bodyHeadLength", BODY_HEAD_LENGTH).param("commentVisible", BlogCommentStatus.VISIBLE.name())
                .query(BlogPostListQuery::summaryRow).list();
    }

    public long count(PostListFilter filter) {
        Where where = where(filter);
        return jdbcClient.sql("select count(*) from blog_posts p" + where.sql()).params(where.params())
                .query(Long.class).single();
    }

    public List<PostTagRow> tagsOf(Collection<UUID> postIds) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql("""
                select post_id, kind, tag_value
                  from blog_post_tags
                 where post_id in (:ids)
                 order by post_id, kind, tag_value
                """).param("ids", postIds).query((rs, rowNum) -> new PostTagRow(rs.getObject("post_id", UUID.class),
                BlogTagKind.valueOf(rs.getString("kind")), rs.getString("tag_value"))).list();
    }

    private static PostSummaryRow summaryRow(ResultSet rs, int rowNum) throws SQLException {
        return new PostSummaryRow(rs.getObject("id", UUID.class), rs.getObject("author_id", UUID.class),
                rs.getString("title"), BlogPostStatus.valueOf(rs.getString("status")), rs.getString("body_head"),
                SqlTime.read(rs, "created_at"), SqlTime.read(rs, "edited_at"), rs.getLong("like_count"),
                rs.getLong("comment_count"), rs.getBoolean("liked_by_me"), rs.getBoolean("saved_by_me"));
    }

    private record Where(String sql, Map<String, Object> params) {
    }

    private static Where savedWhere(SavedPostsFilter filter) {
        List<String> conditions = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        conditions.add("p.status = :published");
        params.put("published", BlogPostStatus.PUBLISHED.name());
        conditions.add("exists (select 1 from blog_post_saves sv where sv.post_id = p.id and sv.user_id = :savedBy)");
        params.put("savedBy", filter.viewerId());
        return new Where(" where " + String.join(" and ", conditions), params);
    }

    private static Where where(PostListFilter filter) {
        // ------------- [1]. Published posts only, unless the caller may see every status -------------
        List<String> conditions = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();

        if (!filter.includesEveryStatus()) {
            conditions.add("p.status = :published");
            params.put("published", BlogPostStatus.PUBLISHED.name());
        }
        // ------------- [2]. Title, author and tag filters, each only when asked -------------
        if (filter.titleTerm() != null) {
            conditions.add("lower(p.title) like :titlePattern escape '" + LIKE_ESCAPE + "'");
            params.put("titlePattern", likePattern(filter.titleTerm()));
        }
        if (filter.authorId() != null) {
            conditions.add("p.author_id = :author");
            params.put("author", filter.authorId());
        }
        if (filter.skill() != null) {
            conditions.add(tagCondition("skillKind", "skill"));
            params.put("skillKind", BlogTagKind.SKILL.name());
            params.put("skill", filter.skill().name());
        }
        if (filter.level() != null) {
            conditions.add(tagCondition("levelKind", "level"));
            params.put("levelKind", BlogTagKind.LEVEL.name());
            params.put("level", filter.level().name());
        }
        if (filter.certificate() != null) {
            conditions.add(tagCondition("certificateKind", "certificate"));
            params.put("certificateKind", BlogTagKind.CERTIFICATE.name());
            params.put("certificate", filter.certificate().name());
        }
        // ------------- [3]. Join them into one where clause -------------
        String sql = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
        return new Where(sql, params);
    }

    private static String tagCondition(String kindParam, String valueParam) {
        return "exists (select 1 from blog_post_tags t where t.post_id = p.id and t.kind = :" + kindParam
                + " and t.tag_value = :" + valueParam + ")";
    }

    private static String likePattern(String term) {
        String escaped = term.toLowerCase(Locale.ROOT).replace(LIKE_ESCAPE + "", LIKE_ESCAPE + "" + LIKE_ESCAPE)
                .replace("%", LIKE_ESCAPE + "%").replace("_", LIKE_ESCAPE + "_");
        return "%" + escaped + "%";
    }
}
