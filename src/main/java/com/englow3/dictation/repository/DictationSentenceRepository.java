package com.englow3.dictation.repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.dictation.entity.DictationSentence;

public interface DictationSentenceRepository extends JpaRepository<DictationSentence, UUID> {

    List<DictationSentence> findByDictationLessonIdOrderByOrderNo(UUID dictationLessonId);

    List<DictationSentence> findByDictationLessonIdInOrderByOrderNo(Collection<UUID> dictationLessonIds);

    long countByDictationLessonId(UUID dictationLessonId);

    @Query("""
            select c.dictationLessonId, count(c) from DictationSentence c
            where c.dictationLessonId in :lessonIds
            group by c.dictationLessonId
            """)
    List<Object[]> countByLessonIdsRaw(@Param("lessonIds") Collection<UUID> lessonIds);

    default Map<UUID, Long> countByLessonIds(Collection<UUID> lessonIds) {
        if (lessonIds.isEmpty()) {
            return Map.of();
        }
        return countByLessonIdsRaw(lessonIds).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (Long) row[1]));
    }
}
