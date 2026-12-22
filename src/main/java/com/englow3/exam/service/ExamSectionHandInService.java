package com.englow3.exam.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.englow3.shared.time.StudyCalendar;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ScoreConversion;
import com.englow3.exam.helper.BandConversion;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.NotFoundException;

import tools.jackson.databind.ObjectMapper;

/** Handing in one section of a sectioned attempt; runs in the caller's transaction. */
@Service
public class ExamSectionHandInService {

    private final AttemptAnswerRepository answerRepo;
    private final AttemptAnswerOptionRepository answerOptionRepo;
    private final ScoreConversionRepository conversionRepo;
    private final ExamRepository examRepo;
    private final AnswerGrader answerGrader;
    private final ExamAttemptSettlementService settlement;
    private final ObjectMapper mapper;
    private final StudyCalendar calendar;

    public ExamSectionHandInService(AttemptAnswerRepository answerRepo, AttemptAnswerOptionRepository answerOptionRepo,
            ScoreConversionRepository conversionRepo, ExamRepository examRepo, AnswerGrader answerGrader,
            ExamAttemptSettlementService settlement, ObjectMapper mapper, StudyCalendar calendar) {
        this.answerRepo = answerRepo;
        this.answerOptionRepo = answerOptionRepo;
        this.conversionRepo = conversionRepo;
        this.examRepo = examRepo;
        this.answerGrader = answerGrader;
        this.settlement = settlement;
        this.mapper = mapper;
        this.calendar = calendar;
    }

    /** Hands in one section: Listening or Reading is graded now, Writing or Speaking goes to the graders. */
    public void handInSection(ExamAttempt attempt, AttemptSectionResult section, List<GradingQuestion> sectionQuestions,
            List<SubmittedAnswer> submitted, Map<UUID, String> sealedKeys, Instant handedInAt) {
        // ------------- [1]. Validate the answers against this section's questions -------------
        Map<UUID, GradingQuestion> questions = sectionQuestions.stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(submitted, questions);
        Exam exam = requireExam(attempt);
        // ------------- [2]. Writing or Speaking goes to graders; Listening or Reading is graded now -------------
        if (sectionQuestions.stream().anyMatch(question -> question.questionType().isProductive())) {
            handInResponses(attempt, exam, section, sectionQuestions, submitted, sealedKeys, handedInAt);
        } else {
            SubmissionGrader.Graded graded = SubmissionGrader.grade(attempt.getId(), submitted, questions, handedInAt);
            attempt.submitSection(section, graded.rawScore(), graded.correctCount(),
                    listeningOrReadingBand(attempt, exam, section, graded.rawScore(), handedInAt), handedInAt);
            answerRepo.saveAll(graded.answers());
            answerOptionRepo.saveAll(graded.options());
        }
    }

    private BigDecimal listeningOrReadingBand(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            BigDecimal rawScore, Instant now) {
        if (attempt.isPractice() || exam.getCertificateType() != CertificateType.IELTS) {
            return null;
        }
        List<ScoreConversion> conversions = conversionRepo.findByCertificateType(CertificateType.IELTS);
        return BandConversion.convert(conversions, exam.getCertificateVariant(), section.getSectionType(), rawScore,
                section.getMaxRawScore(), calendar.dayOf(now)).orElse(null);
    }

    private void handInResponses(ExamAttempt attempt, Exam exam, AttemptSectionResult section,
            List<GradingQuestion> questions, List<SubmittedAnswer> submitted, Map<UUID, String> sealedKeys,
            Instant now) {
        // ------------- [1]. The typed answers, by question -------------
        Map<UUID, String> texts = submitted.stream()
                .filter(answer -> answer.textAnswer() != null && !answer.textAnswer().isBlank())
                .collect(Collectors.toMap(SubmittedAnswer::questionId, SubmittedAnswer::textAnswer));
        List<AttemptAnswer> answers = new ArrayList<>();
        List<AnswerGrader.Request> requests = new ArrayList<>();
        // ------------- [2]. Unanswered questions score zero; the rest wait for a grader -------------
        for (GradingQuestion question : questions) {
            String text = texts.get(question.id());
            String recording = sealedKeys.get(question.id());
            if (text == null && recording == null) {
                answers.add(AttemptAnswer.graded(attempt.getId(), question.id(), false, BigDecimal.ZERO, now));
                continue;
            }
            boolean written = question.questionType() == QuestionType.WRITTEN_RESPONSE;
            AttemptAnswer answer = written ? AttemptAnswer.written(attempt.getId(), question.id(), text, now)
                    : AttemptAnswer.spoken(attempt.getId(), question.id(), recording, now);
            answers.add(answer);
            requests.add(new AnswerGrader.Request(answer.getId(), attempt.getUserId(), exam.getCreatedByUserId(),
                    written ? "WRITING" : "SPEAKING", promptSnapshot(question), text, recording, attempt.isPractice()));
        }
        // ------------- [3]. Close the section; with nothing to grade, score it at once -------------
        attempt.submitSection(section, now);
        if (requests.isEmpty()) {
            settlement.markResponses(attempt, exam, section, answers,
                    questions.stream().collect(Collectors.toMap(GradingQuestion::id, Function.identity())));
        }
        // ------------- [4]. Save the answers, then ask for grading -------------
        answerRepo.saveAll(answers);
        requests.forEach(answerGrader::request);
    }

    private String promptSnapshot(GradingQuestion question) {
        var snapshot = mapper.createObjectNode();
        snapshot.put("prompt", question.content());
        snapshot.put("taskType", question.taskType().name());
        snapshot.put("rubricNotes", question.rubricNotes());
        if (question.minimumWords() != null) {
            snapshot.put("minimumWords", question.minimumWords());
        }
        return snapshot.toString();
    }

    /** The spoken questions an answer list names, whose recordings must be sealed before the hand-in. */
    public static List<GradingQuestion> listedSpoken(List<GradingQuestion> questions, List<SubmittedAnswer> answers) {
        Set<UUID> listed = answers.stream().map(SubmittedAnswer::questionId).collect(Collectors.toSet());
        return questions.stream().filter(
                question -> question.questionType() == QuestionType.SPOKEN_RESPONSE && listed.contains(question.id()))
                .toList();
    }

    private Exam requireExam(ExamAttempt attempt) {
        return examRepo.findById(attempt.getExamId())
                .orElseThrow(() -> new NotFoundException("No exam with id %s".formatted(attempt.getExamId())));
    }
}
