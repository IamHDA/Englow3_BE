package com.englow3.blog.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.blog.entity.BlogReport;
import com.englow3.blog.entity.BlogReportStatus;
import com.englow3.blog.entity.BlogTargetType;

public interface BlogReportRepository extends JpaRepository<BlogReport, UUID> {

    @Modifying
    @Query(value = """
            insert into blog_reports (id, reporter_id, target_type, target_id, reason, detail, status, created_at)
            values (:id, :reporter, :type, :target, :reason, :detail, 'OPEN', :now)
            on conflict (reporter_id, target_type, target_id) where status = 'OPEN' do nothing
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("reporter") UUID reporterId, @Param("type") String type,
            @Param("target") UUID targetId, @Param("reason") String reason, @Param("detail") String detail,
            @Param("now") Instant now);

    Optional<BlogReport> findByReporterIdAndTargetTypeAndTargetIdAndStatus(UUID reporterId, BlogTargetType type,
            UUID targetId, BlogReportStatus status);

    List<BlogReport> findByTargetTypeAndTargetIdOrderByCreatedAtDescIdDesc(BlogTargetType type, UUID targetId);

    Optional<BlogReport> findFirstByTargetTypeAndTargetIdAndStatusOrderByCreatedAtDescIdDesc(BlogTargetType type,
            UUID targetId, BlogReportStatus status);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update BlogReport r
               set r.status = :status, r.resolvedByUserId = :moderator, r.resolutionNote = :note, r.resolvedAt = :now
             where r.targetType = :type and r.targetId = :target
               and r.status = com.englow3.blog.entity.BlogReportStatus.OPEN
            """)
    int closeOpen(@Param("type") BlogTargetType type, @Param("target") UUID targetId,
            @Param("status") BlogReportStatus status, @Param("moderator") UUID moderatorId, @Param("note") String note,
            @Param("now") Instant now);
}
