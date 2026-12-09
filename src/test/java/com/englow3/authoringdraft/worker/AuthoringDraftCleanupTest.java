package com.englow3.authoringdraft.worker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

import com.englow3.authoringdraft.service.AuthoringDraftService;

class AuthoringDraftCleanupTest {

    private final AuthoringDraftService draftService = mock(AuthoringDraftService.class);
    private final AuthoringDraftCleanup cleanup = new AuthoringDraftCleanup(draftService);

    @Test
    void sweepsTheStaleDrafts() {
        when(draftService.removeStale()).thenReturn(3);

        cleanup.sweep();

        verify(draftService).removeStale();
    }

    @Test
    void aSweepThatFailsIsLoggedNotThrownSoTheNextCycleStillRuns() {
        when(draftService.removeStale()).thenThrow(new IllegalStateException("database down"));

        assertThatCode(cleanup::sweep).doesNotThrowAnyException();
    }
}
