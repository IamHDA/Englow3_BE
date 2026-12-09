package com.englow3.flashcard.repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.flashcard.entity.Flashcard;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface FlashcardRepository extends JpaRepository<Flashcard, UUID> {
    Page<Flashcard> findByFlashcardSetId(UUID flashcardSetId, Pageable pageable);

    List<Flashcard> findByFlashcardSetIdOrderByOrderNo(UUID flashcardSetId);

    long countByFlashcardSetId(UUID flashcardSetId);

    @Query("select max(c.orderNo) from Flashcard c where c.flashcardSetId = :setId")
    Optional<Integer> findMaxOrderNo(@Param("setId") UUID setId);

    @Query("""
            select c.flashcardSetId, count(c) from Flashcard c
            where c.flashcardSetId in :setIds
            group by c.flashcardSetId
            """)
    List<Object[]> countBySetIdsRaw(@Param("setIds") Collection<UUID> setIds);

    default Map<UUID, Long> countBySetIds(Collection<UUID> setIds) {
        if (setIds.isEmpty()) {
            return Map.of();
        }
        return countBySetIdsRaw(setIds).stream().collect(Collectors.toMap(row -> (UUID) row[0], row -> (Long) row[1]));
    }

    @Query("""
            select c from Flashcard c
            where c.flashcardSetId = :setId
              and not exists (select r.id from FlashcardReview r where r.flashcardId = c.id and r.userId = :userId)
            order by c.orderNo
            """)
    List<Flashcard> findUnseenInSet(@Param("userId") UUID userId, @Param("setId") UUID setId, Limit limit);
}
