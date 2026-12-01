package com.englow3.dictation.service.impl;

import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.Pageable;
import com.englow3.dictation.service.DictationCatalogueService;
import com.englow3.dictation.dto.result.DictationCatalogueResult;
import com.englow3.dictation.query.DictationCatalogueQuery;
import com.englow3.shared.error.BadRequestException;
import com.englow3.user.api.UserDirectory;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DictationCatalogueServiceImpl implements DictationCatalogueService {
    private final DictationCatalogueQuery catalogueQuery;
    private final UserDirectory userDirectory;

    @Transactional(readOnly = true)
    public DictationCatalogueResult catalogue(String topic, String title, String level, String progress, String order,
            Pageable page) {
        if (level != null && !Set.of("A1", "A2", "B1", "B2", "C1", "C2").contains(level)
                || progress != null && !Set.of("NOT_STARTED", "IN_PROGRESS", "COMPLETED").contains(progress)
                || order == null || !Set.of("recent", "newest", "difficulty", "progress").contains(order)
                || topic != null && topic.length() > 100 || title != null && title.length() > 200)
            throw new BadRequestException("DICTATION_FILTER_INVALID", "Invalid catalogue filter");
        return catalogueQuery.read(userDirectory.requireCurrentUserId(), topic, title, level, progress, order, page);
    }
}
