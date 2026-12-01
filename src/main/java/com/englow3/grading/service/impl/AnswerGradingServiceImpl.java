package com.englow3.grading.service.impl;

import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.grading.api.AnswerGraded;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AnswerGradingServiceImpl implements AnswerGrader, AnswerGradingService {
    private final AnswerGradingRepository answerGradingRepo;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final com.englow3.ai.api.AiJobQueue aiQueue;
    @Value("${app.grading.automatic-enabled:false}")
    private boolean automaticEnabled;

    @Override
    @Transactional
    public void request(Request request) {
        answerGradingRepo.lockAnswer(request.answerId().toString());
        if (answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(request.answerId()).isPresent()) {
            return;
        }
        AnswerGrading grading = AnswerGrading.request(request.answerId(), request.submittedBy(),
                GradingSkill.valueOf(request.skill()), request.promptSnapshot(), request.answerText(),
                request.audioObjectKey(), clock.instant());
        answerGradingRepo.save(grading);
        if (!automaticEnabled) {
            grading.sendToReview();
        } else {
            var payload = mapper.createObjectNode();
            payload.put("gradingId", grading.getId().toString());
            payload.put("skill", request.skill());
            payload.put("taskSnapshot", request.promptSnapshot());
            payload.put("answerText", request.answerText());
            payload.put("objectKey", request.audioObjectKey());
            payload.put("contentType", "audio/wav");
            try {
                aiQueue.enqueueAnswerGrading(grading.getId(), payload.toString(), request.submittedBy());
            } catch (ConflictException failure) {
                if (!"ASSESSMENT_DAILY_LIMIT".equals(failure.getCode()))
                    throw failure;
                grading.sendToReview();
            }
        }
    }

    @Override
    @Transactional
    public void fail(UUID gradingId, String errorCode) {
        answerGradingRepo.lockById(gradingId).ifPresent(grading -> {
            if (grading.getStatus() == com.englow3.grading.entity.AnswerGradingStatus.QUEUED) {
                grading.fail(errorCode);
                grading.sendToReview();
                events.publishEvent(new AnswerGraded(grading.getAnswerId()));
            }
        });
    }

    @Override
    @Transactional(readOnly = true)
    public List<Grading> current(Collection<UUID> answerIds) {
        if (answerIds.isEmpty()) {
            return List.of();
        }
        return answerGradingRepo.findByAnswerIdIn(answerIds).stream()
                .collect(Collectors.toMap(AnswerGrading::getAnswerId, Function.identity(),
                        BinaryOperator.maxBy(Comparator.comparingInt(AnswerGrading::getRevision))))
                .values().stream().map(this::grading).toList();
    }

    @Override
    @Transactional
    public void recordResult(UUID gradingId, String report, String transcript) {
        answerGradingRepo.lockById(gradingId).ifPresent(grading -> {
            GradingRubric.Scored scored = GradingRubric.validate(mapper, grading.getSkill(), report);
            if (grading.completeByAi(scored.report(), scored.overall(), transcript, clock.instant())) {
                events.publishEvent(new AnswerGraded(grading.getAnswerId()));
            }
        });
    }

    @Override
    @Transactional
    public void correct(CorrectGradingCommand command) {
        answerGradingRepo.lockAnswer(command.answerId().toString());
        AnswerGrading latest = answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(command.answerId())
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "The answer has no grading"));
        if (latest.getRevision() != command.expectedRevision()) {
            throw new ConflictException("GRADE_CHANGED", "The grading changed. Reload before correcting");
        }
        GradingRubric.Scored scored = GradingRubric.validate(mapper, latest.getSkill(), command.report());
        AnswerGrading correction = latest.correct(command.correctedBy(), scored.report(), scored.overall(),
                command.note(), clock.instant());
        answerGradingRepo.save(correction);
        events.publishEvent(new AnswerGraded(correction.getAnswerId()));
    }

    private Grading grading(AnswerGrading grading) {
        return new Grading(grading.getAnswerId(), grading.getRevision(), grading.getStatus().name(),
                grading.getOverall(), grading.getReport(), grading.getTranscript(), grading.getGradedAt());
    }
}
