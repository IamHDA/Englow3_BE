package com.englow3.authoringdraft.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.englow3.authoringdraft.service.AuthoringDraftService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@ConditionalOnProperty(name = "app.authoring-draft.cleanup-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class AuthoringDraftCleanup {

    private final AuthoringDraftService draftService;

    // First sweep soon after start-up, so a service redeployed every few hours still sweeps.
    @Scheduled(fixedDelayString = "${app.authoring-draft.cleanup-delay:24h}", initialDelayString = "5m")
    public void sweep() {
        try {
            int removed = draftService.removeStale();
            if (removed > 0) {
                log.info("Removed {} stale authoring drafts", removed);
            }
        } catch (RuntimeException failure) {
            log.warn("Sweep of stale authoring drafts failed; the next cycle will try again", failure);
        }
    }
}
