package com.englow3.user.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.englow3.user.entity.User;
import com.englow3.user.entity.Role;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {
    @Query("select u.role from User u where u.authProviderId=:id")
    Optional<Role> roleByAuthProviderId(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id=:id")
    Optional<User> lockById(@Param("id") UUID id);

    // One app-wide lock (the number is arbitrary, used nowhere else) so role changes run one at a time: two admins
    // demoting each other at once would otherwise both pass the "actor is ADMIN" check. Cast because a void result
    // cannot be mapped.
    @Query(value = "select cast(pg_advisory_xact_lock(8723149202) as text)", nativeQuery = true)
    String lockRoleChanges();

    @Query("select u from User u where (:role is null or u.role=:role) and (lower(u.email) like :term or lower(u.displayName) like :term) order by u.displayName,u.id")
    Page<User> searchForAdmin(@Param("term") String term, @Param("role") Role role, Pageable page);

    @EntityGraph(attributePaths = { "purposeChoices", "targetSkills" })
    @Query("select distinct u from User u where u.authProviderId=:authProviderId")
    Optional<User> findBootstrapByAuthProviderId(@Param("authProviderId") UUID authProviderId);

    @Query(value = "select * from users where role in ('ADMIN', 'STAFF') order by display_name, id limit 100", nativeQuery = true)
    List<User> backOfficeUsers();

    Optional<User> findByAuthProviderId(UUID authProviderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.authProviderId=:authProviderId")
    Optional<User> lockByAuthProviderId(@Param("authProviderId") UUID authProviderId);

    @Query("""
            select u from User u
            where u.role = com.englow3.user.entity.Role.LEARNER
              and lower(u.displayName) like :pattern escape '!'
              and u.id not in :excluded
            """)
    Page<User> searchLearners(@Param("pattern") String pattern, @Param("excluded") Collection<UUID> excluded,
            Pageable page);

    boolean existsByIdAndRole(UUID id, Role role);

    @Query(value = "select id from users where id in (:ids) and role = 'LEARNER' order by id for share", nativeQuery = true)
    List<UUID> lockLearners(@Param("ids") Collection<UUID> ids);
}
