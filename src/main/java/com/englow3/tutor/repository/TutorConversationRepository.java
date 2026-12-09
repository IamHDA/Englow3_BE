package com.englow3.tutor.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.englow3.tutor.entity.TutorConversation;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TutorConversationRepository extends JpaRepository<TutorConversation, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from TutorConversation c where c.id = :id and c.userId = :userId")
    Optional<TutorConversation> lockOwned(@Param("id") UUID id, @Param("userId") UUID userId);

    @Query("""
            select c from TutorConversation c where c.userId = :userId
            and ((:archived = true and c.archivedAt is not null) or (:archived = false and c.archivedAt is null))
            and lower(c.title) like lower(concat('%', :search, '%'))
            order by c.lastMessageAt desc, c.id desc
            """)
    Page<TutorConversation> searchOwned(@Param("userId") UUID userId, @Param("search") String search,
            @Param("archived") boolean archived, Pageable page);

    Optional<TutorConversation> findByIdAndUserId(UUID id, UUID userId);

}
