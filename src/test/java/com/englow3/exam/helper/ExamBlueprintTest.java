package com.englow3.exam.helper;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.query.ExamBlueprintQuery.Part;
import com.englow3.shared.error.ConflictException;

class ExamBlueprintTest {
    private List<Part> ielts() {
        UUID l = UUID.randomUUID(), r = UUID.randomUUID();
        var parts = new ArrayList<Part>();
        for (int i = 0; i < 7; i++)
            parts.add(new Part(i < 4 ? l : r, i < 4 ? "LISTENING" : "READING", i < 4 ? 1920 : 3600,
                    i < 4 ? i + 1 : i - 3, i < 4 ? 10 : i == 6 ? 14 : 13,
                    BigDecimal.valueOf(i < 4 ? 10 : i == 6 ? 14 : 13), true, true));
        return parts;
    }

    @Test
    void acceptsACompleteAcademicPaper() {
        assertThatCode(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520, ielts())).doesNotThrowAnyException();
    }

    @Test
    void refusesMissingAudioEvenWithFortyMarks() {
        var parts = ielts();
        var p = parts.get(0);
        parts.set(0, new Part(p.sectionId(), p.skill(), p.timeLimitSeconds(), p.orderNo(), p.questionCount(),
                p.maxRawScore(), false, true));
        assertThatThrownBy(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520, parts))
                .hasMessageContaining("audio");
    }

    @Test
    void refusesMissingPartsAndWrongTime() {
        assertThatThrownBy(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520, ielts().subList(0, 6)))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> ExamBlueprint.validate(CertificateType.IELTS, 3600, ielts()))
                .isInstanceOf(RuntimeException.class);
    }

    private static final int FOUR_SKILL_DURATION = 5520 + 3600 + 840;

    /** An IELTS paper with all four skills: Writing's two tasks and Speaking's three parts follow the seven parts. */
    private List<Part> fourSkills(int writingSeconds, int speakingSeconds) {
        var parts = ielts();
        UUID w = UUID.randomUUID(), s = UUID.randomUUID();
        String[] tasks = { "TASK_1", "TASK_2" }, partTypes = { "PART_1", "PART_2", "PART_3" };
        for (int i = 1; i <= 2; i++)
            parts.add(new Part(w, "WRITING", writingSeconds, i, 1, BigDecimal.valueOf(9), false, false, false,
                    List.of(tasks[i - 1])));
        for (int i = 1; i <= 3; i++)
            parts.add(new Part(s, "SPEAKING", speakingSeconds, i, 1, BigDecimal.valueOf(9), false, false, false,
                    List.of(partTypes[i - 1])));
        return parts;
    }

    private static void refused(int duration, List<Part> parts, String message) {
        assertThatThrownBy(() -> ExamBlueprint.validate(CertificateType.IELTS, duration, parts))
                .isInstanceOf(ConflictException.class).hasMessageContaining(message)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("EXAM_BLUEPRINT_INVALID");
    }

    /** The same section's parts with another clock, task types or both. */
    private static List<Part> withSection(List<Part> parts, String skill, int seconds, List<List<String>> taskTypes) {
        var out = new ArrayList<Part>();
        int i = 0;
        for (Part p : parts) {
            if (!skill.equals(p.skill()))
                out.add(p);
            else if (i < taskTypes.size())
                out.add(new Part(p.sectionId(), p.skill(), seconds, p.orderNo(), p.questionCount(), p.maxRawScore(),
                        p.allHaveAudio(), p.allHaveText(), p.choicesOnly(), taskTypes.get(i++)));
        }
        return out;
    }

    @Test
    void acceptsAnIeltsPaperWithWritingAndSpeakingSectionsWhoseClocksAddUpToItsDuration() {
        assertThatCode(() -> ExamBlueprint.validate(CertificateType.IELTS, FOUR_SKILL_DURATION, fourSkills(3600, 840)))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsTheEdgesOfTheSpeakingClock() {
        assertThatCode(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520 + 3600 + 660, fourSkills(3600, 660)))
                .doesNotThrowAnyException();
        assertThatCode(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520 + 3600 + 840, fourSkills(3600, 840)))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsTwoWritingTasksInOnePartAndSeveralQuestionsOfASpeakingPart() {
        var parts = withSection(fourSkills(3600, 840), "WRITING", 3600, List.of(List.of("TASK_2", "TASK_1")));
        parts = withSection(parts, "SPEAKING", 840,
                List.of(List.of("PART_1", "PART_1"), List.of("PART_2"), List.of("PART_3")));
        var accepted = parts;

        assertThatCode(() -> ExamBlueprint.validate(CertificateType.IELTS, FOUR_SKILL_DURATION, accepted))
                .doesNotThrowAnyException();
    }

    @Test
    void refusesAWritingSectionThatIsNotSixtyMinutes() {
        refused(5520 + 3000 + 840, fourSkills(3000, 840), "Writing section must run exactly 60 minutes");
        refused(5520 + 3601 + 840, fourSkills(3601, 840), "Writing section must run exactly 60 minutes");
        refused(5520 + 840, fourSkills(0, 840), "Writing section must run exactly 60 minutes");
    }

    @Test
    void refusesAWritingSectionWithoutExactlyOneOfEachTask() {
        var two = List.of(List.of("TASK_1"), List.of("TASK_1"));
        var none = List.of(List.<String> of(), List.<String> of());
        var three = List.of(List.of("TASK_1", "TASK_2"), List.of("TASK_2"));
        for (var tasks : List.of(two, none, three))
            refused(FOUR_SKILL_DURATION, withSection(fourSkills(3600, 840), "WRITING", 3600, tasks),
                    "exactly one TASK_1 and one TASK_2");
    }

    @Test
    void refusesASpeakingSectionOutsideElevenToFourteenMinutes() {
        refused(5520 + 3600 + 659, fourSkills(3600, 659), "Speaking section must run 11 to 14 minutes");
        refused(5520 + 3600 + 841, fourSkills(3600, 841), "Speaking section must run 11 to 14 minutes");
        refused(5520 + 3600, fourSkills(3600, 0), "Speaking section must run 11 to 14 minutes");
    }

    @Test
    void refusesASpeakingSectionMissingAPart() {
        for (String missing : List.of("PART_1", "PART_2", "PART_3")) {
            var parts = fourSkills(3600, 840).stream()
                    .filter(p -> !(p.taskTypes().contains(missing) && "SPEAKING".equals(p.skill()))).toList();
            refused(FOUR_SKILL_DURATION, parts, "PART_1, one PART_2 and one PART_3");
        }
    }

    @Test
    void refusesMoreThanOneWritingOrSpeakingSection() {
        var parts = fourSkills(3600, 840);
        parts.add(new Part(UUID.randomUUID(), "WRITING", 3600, 1, 1, BigDecimal.valueOf(9), false, false, false,
                List.of("TASK_1")));

        refused(FOUR_SKILL_DURATION + 3600, parts, "at most one Writing and one Speaking section");
    }

    @Test
    void anIeltsPaperWithoutWritingOrSpeakingNeedsNoSuchSection() {
        assertThatCode(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520, ielts())).doesNotThrowAnyException();
    }

    @Test
    void stillChecksListeningAndReadingOfAFourSkillPaper() {
        var parts = fourSkills(3600, 840);
        parts.remove(6);

        assertThatThrownBy(() -> ExamBlueprint.validate(CertificateType.IELTS, FOUR_SKILL_DURATION, parts))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> ExamBlueprint.validate(CertificateType.IELTS, 5520, fourSkills(3600, 840)))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void toeicAllowsWeightedRawPointsButRequiresTheCompleteQuestionCounts() {
        UUID l = UUID.randomUUID(), r = UUID.randomUUID();
        var parts = new ArrayList<Part>();
        int[] counts = { 6, 25, 39, 30, 30, 16, 54 };
        for (int i = 0; i < 7; i++)
            parts.add(new Part(i < 4 ? l : r, i < 4 ? "LISTENING" : "READING", i < 4 ? 2700 : 4500, i + 1, counts[i],
                    BigDecimal.valueOf(counts[i]).multiply(new BigDecimal("4.95")), true, i != 4));
        assertThatCode(() -> ExamBlueprint.validate(CertificateType.TOEIC, 7200, parts)).doesNotThrowAnyException();
    }
}
