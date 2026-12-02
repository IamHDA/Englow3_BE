package com.englow3.exam.service.impl;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.dto.command.ApproveExamCommand;
import com.englow3.exam.dto.command.ArchiveExamCommand;
import com.englow3.exam.dto.command.PublishExamCommand;
import com.englow3.exam.dto.command.RejectExamCommand;
import com.englow3.exam.dto.command.SubmitExamForReviewCommand;
import com.englow3.exam.dto.result.ExamResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.FullTestRepository;
import com.englow3.exam.repository.QuestionRepository;
import com.englow3.exam.service.ExamReviewService;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/** Exam review and publication lifecycle. */
@Service
@RequiredArgsConstructor
public class ExamReviewServiceImpl implements ExamReviewService {

    private final ExamRepository examRepo;
    private final QuestionRepository questionRepo;
    private final UserDirectory userDirectory;
    private final Clock clock;
    private final FullTestRepository fullTestRepo;
    private final com.englow3.exam.query.ExamBlueprintQuery blueprint;

    @Transactional
    public ExamResult publish(PublishExamCommand command) {
        Exam exam = requireExam(command.examId());
        requireProductiveSectionClocks(exam);
        requireQuestionsToMatchSections(exam);
        exam.publish(examRepo.countSections(exam.getId()), examRepo.countQuestions(exam.getId()),
                examRepo.sumSectionScores(exam.getId()), questionRepo.findIncompleteQuestionOrderNos(exam.getId()),
                examRepo.countProductiveSections(exam.getId()), clock.instant());
        return ExamResult.of(exam);
    }

    @Transactional
    public ExamResult submitForReview(SubmitExamForReviewCommand command) {
        Exam exam = requireExam(command.examId());
        requireProductiveSectionClocks(exam);
        requireQuestionsToMatchSections(exam);
        exam.submitForReview(examRepo.countSections(exam.getId()), examRepo.countQuestions(exam.getId()),
                examRepo.sumSectionScores(exam.getId()), questionRepo.findIncompleteQuestionOrderNos(exam.getId()),
                examRepo.countProductiveSections(exam.getId()), clock.instant());
        return ExamResult.of(exam);
    }

    @Transactional
    public ExamResult approve(ApproveExamCommand command) {
        Exam exam = requireExam(command.examId());
        requireProductiveSectionClocks(exam);
        requireQuestionsToMatchSections(exam);
        exam.approve(userDirectory.requireCurrentUserId(), examRepo.countSections(exam.getId()),
                examRepo.countQuestions(exam.getId()), examRepo.sumSectionScores(exam.getId()),
                questionRepo.findIncompleteQuestionOrderNos(exam.getId()),
                examRepo.countProductiveSections(exam.getId()), clock.instant());
        return ExamResult.of(exam);
    }

    /**
     * A Writing or Speaking section runs on a clock its author set; the system never fills one in. Checked before the
     * blueprint so a section with no clock is told so, not told its clock is the wrong length.
     */
    private void requireProductiveSectionClocks(Exam exam) {
        List<SectionType> untimed = examRepo.findProductiveSectionTypesWithoutClock(exam.getId());
        if (!untimed.isEmpty()) {
            throw new ConflictException("EXAM_SECTION_TIME_REQUIRED",
                    "Section(s) %s need a time limit of their own (time_limit_seconds above 0)".formatted(untimed));
        }
    }

    /**
     * The paper's own totals can agree with each other while the questions underneath do not: a learner's percentage is
     * points earned over the points the paper declares, so questions that carry less (or more) than their section
     * declares make every result wrong. Checked from the questions up, at the same moments as the other publication
     * rules.
     */
    private void requireQuestionsToMatchSections(Exam exam) {
        List<Integer> off = examRepo.findSectionOrderNosOffTheirScale(exam.getId());
        if (!off.isEmpty()) {
            throw new ConflictException("EXAM_SECTION_SCORE_MISMATCH",
                    "The questions of section(s) %s do not add up to the points those sections declare".formatted(off));
        }
        if (exam.getExamType() == com.englow3.exam.entity.ExamType.MOCK && exam.getCertificateType() != null)
            com.englow3.exam.helper.ExamBlueprint.validate(exam.getCertificateType(), exam.getDurationSeconds(),
                    blueprint.load(exam.getId()));
    }

    @Transactional
    public ExamResult reject(RejectExamCommand command) {
        Exam exam = requireExam(command.examId());
        exam.reject(userDirectory.requireCurrentUserId(), command.note(), clock.instant());
        return ExamResult.of(exam);
    }

    @Transactional
    public ExamResult restore(UUID examId) {
        Exam exam = requireExam(examId);
        exam.restore();
        return ExamResult.of(exam);
    }

    @Transactional
    public ExamResult archive(ArchiveExamCommand command) {
        fullTestRepo.lockAvailability();
        if (fullTestRepo.protectsPaper(command.examId())) {
            throw new ConflictException("FULL_TEST_COMPONENT_IN_USE",
                    "Archive the full test and wait for its open sittings to settle before archiving this paper");
        }
        Exam exam = requireExam(command.examId());
        exam.archive();
        return ExamResult.of(exam);
    }

    private Exam requireExam(UUID examId) {
        return examRepo.findById(examId)
                .orElseThrow(() -> new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(examId)));
    }
}
