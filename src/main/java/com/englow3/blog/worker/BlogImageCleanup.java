package com.englow3.blog.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.englow3.blog.service.BlogImageService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@ConditionalOnProperty(name = "app.blog.cleanup-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class BlogImageCleanup {

    private final BlogImageService imageService;

    @Scheduled(fixedDelayString = "${app.blog.cleanup-delay:1h}", initialDelayString = "${app.blog.cleanup-delay:1h}")
    public void sweep() {
        try {
            int removed = imageService.removeUnattached();
            if (removed > 0) {
                log.info("Removed {} blog images no post took", removed);
            }
        } catch (RuntimeException failure) {
            log.warn("Sweep of unattached blog images failed; the next cycle will try again", failure);
        }
    }
}
