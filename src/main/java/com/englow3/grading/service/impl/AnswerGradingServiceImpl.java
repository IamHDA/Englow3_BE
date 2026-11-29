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
import org.springframework.transaction.annotation.Transactional;

import com.englow3.grading.api.AnswerGraded;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.service.AnswerGradingRequested;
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

    @Override
    @Transactional
    public void request(Request request) {
        if (answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(request.answerId()).isPresent()) {
            return;
        }
        AnswerGrading grading = AnswerGrading.request(request.answerId(), request.submittedBy(),
                GradingSkill.valueOf(request.skill()), request.promptSnapshot(), request.answerText(),
                request.audioObjectKey(), clock.instant());
        answerGradingRepo.save(grading);
        events.publishEvent(new AnswerGradingRequested(grading.getId()));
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
