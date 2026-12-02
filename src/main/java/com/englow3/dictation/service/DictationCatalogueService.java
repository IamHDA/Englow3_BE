package com.englow3.dictation.service;

import org.springframework.data.domain.Pageable;
import com.englow3.dictation.dto.result.DictationCatalogueResult;

public interface DictationCatalogueService {
    DictationCatalogueResult catalogue(String topic, String title, String level, String progress, String order,
            Pageable page);
}
