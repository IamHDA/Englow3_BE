package com.englow3.user.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import com.englow3.user.entity.LearnerProfile;

import jakarta.persistence.LockModeType;

public interface LearnerProfileRepository extends JpaRepository<LearnerProfile, UUID> {

    Optional<LearnerProfile> findByUserId(UUID userId);

    /**
     * The profile for a write, its row locked until the transaction ends. Every writer goes through here, so a level
     * measured by a graded test and an onboarding answer saved at the same moment run one after the other and neither
     * overwrites the other's fields.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from LearnerProfile p where p.userId = :userId")
    Optional<LearnerProfile> lockByUserId(UUID userId);
}
