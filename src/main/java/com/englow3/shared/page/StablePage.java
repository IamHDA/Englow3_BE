package com.englow3.shared.page;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.JpaSort;

public final class StablePage {

    private StablePage() {
    }

    public static Pageable of(Pageable requested, Sort... thenBy) {
        if (requested.isUnpaged() || requested.getSort().isUnsorted()) {
            return requested;
        }
        Sort sort = requested.getSort();
        for (Sort next : thenBy) {
            sort = sort.and(next);
        }
        if (sort.getOrderFor("id") == null) {
            sort = sort.and(Sort.by("id"));
        }
        return PageRequest.of(requested.getPageNumber(), requested.getPageSize(), sort);
    }

    public static Sort byTitleNaturally(String alias, Sort.Direction direction) {
        String title = alias + ".title";
        return JpaSort.unsafe(direction, "function('regexp_replace', " + title + ", '[0-9]+$', '')").and(JpaSort.unsafe(
                direction, "cast(nullif(function('regexp_replace', " + title + ", '^.*[^0-9]', ''), '') as long)"));
    }
}
