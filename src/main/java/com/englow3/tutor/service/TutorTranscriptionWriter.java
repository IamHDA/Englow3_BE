package com.englow3.tutor.service;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.englow3.ai.api.AiJobQueue;
import com.englow3.tutor.repository.TutorRecordingRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class TutorTranscriptionWriter {
    private final TutorRecordingRepository recordingRepo;
    private final AiJobQueue jobs;

    @Transactional
    public void complete(UUID id, String transcript) {
        recordingRepo.lockById(id).ifPresent(row -> row.ready(transcript));
    }

    @Transactional
    public void failed(UUID id, String code) {
        if (jobs.hasFailedTutorTranscription(id))
            recordingRepo.lockById(id).ifPresent(row -> row.failed(code));
    }
}
