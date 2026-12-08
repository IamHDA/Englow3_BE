package com.englow3.tutor.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import com.englow3.tutor.entity.TutorReplyVersion;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TutorReplyVersionRepository extends JpaRepository<TutorReplyVersion, UUID> {
    @Modifying(flushAutomatically = true)
    @Query("update TutorReplyVersion v set v.correction=:correction where v.messageId=:message and v.content=:content")
    int attachApprovedCorrection(@Param("message") UUID message, @Param("content") String content,
            @Param("correction") String correction);

    List<TutorReplyVersion> findByMessageIdOrderByRevision(UUID messageId);
}
