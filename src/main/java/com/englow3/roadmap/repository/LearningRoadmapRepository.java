package com.englow3.roadmap.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.entity.RoadmapStatus;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;

public interface LearningRoadmapRepository extends JpaRepository<LearningRoadmap, UUID> {

    @Query("""
            select r from LearningRoadmap r
             where r.userId = :userId
               and r.status in (com.englow3.roadmap.entity.RoadmapStatus.GENERATING,
                                com.englow3.roadmap.entity.RoadmapStatus.ACTIVE)
            """)
    Optional<LearningRoadmap> findOpen(@Param("userId") UUID userId);

    Optional<LearningRoadmap> findFirstByUserIdOrderByCreatedAtDesc(UUID userId);

    Optional<LearningRoadmap> findFirstByUserIdAndStatusInOrderByCreatedAtDesc(UUID userId,
            List<RoadmapStatus> statuses);

    @Query("""
            select r.id from LearningRoadmap r
             where r.status = com.englow3.roadmap.entity.RoadmapStatus.ACTIVE
             order by r.createdAt
            """)
    List<UUID> findActiveIds(Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from LearningRoadmap r where r.id = :id")
    Optional<LearningRoadmap> findByIdForUpdate(@Param("id") UUID id);
}
