package com.englow3.exam.helper;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;

class IeltsBandTest {

    private static BigDecimal b(String value) {
        return new BigDecimal(value);
    }

    @Test
    void aQuarterRoundsUpToTheHalf() {
        assertThat(IeltsBand.round(b("6.25"))).isEqualByComparingTo("6.5");
    }

    @Test
    void threeQuartersRoundUpToTheNextWholeBand() {
        assertThat(IeltsBand.round(b("6.75"))).isEqualByComparingTo("7.0");
    }

    @Test
    void anythingElseGoesToTheNearestHalf() {
        assertThat(IeltsBand.round(b("6.375"))).isEqualByComparingTo("6.5");
        assertThat(IeltsBand.round(b("6.125"))).isEqualByComparingTo("6.0");
    }

    @Test
    void theOverallBandIsTheRoundedMeanOfTheFourSkills() {
        assertThat(IeltsBand.mean(List.of(b("7.0"), b("6.5"), b("6.0"), b("6.0")))).isEqualByComparingTo("6.5");
    }

    @Test
    void writingCountsTaskTwoTwice() {
        assertThat(IeltsBand.writing(b("5.0"), b("7.0"))).isEqualByComparingTo("6.5");
    }

    @Test
    void aBandEarnsTheSameShareOfAQuestionsPointsAsItIsOfTheNineBandScale() {
        assertThat(IeltsBand.pointsFor(b("4.5"), b("10"))).isEqualByComparingTo("5");
        assertThat(IeltsBand.pointsFor(b("9"), b("2.5"))).isEqualByComparingTo("2.5");
        assertThat(IeltsBand.pointsFor(b("7.5"), b("1"))).isEqualByComparingTo("0.83");
    }

    @Test
    void pointsStandForTheBandTheyCameFromEvenAfterRoundingToHundredths() {
        for (String band : List.of("0", "0.5", "5.5", "7.5", "8.5", "9")) {
            for (String max : List.of("1", "3", "7", "10", "40")) {
                BigDecimal points = IeltsBand.pointsFor(b(band), b(max));

                assertThat(IeltsBand.bandFor(points, b(max))).isEqualByComparingTo(band);
            }
        }
    }

    @Test
    void aQuestionWorthNothingCannotCarryABand() {
        assertThat(IeltsBand.bandFor(BigDecimal.ZERO, BigDecimal.ZERO)).isEqualByComparingTo("0");
    }

    @Test
    void bandsAlignWithCefrLevels() {
        assertThat(IeltsBand.cefr(b("3.5"))).isEqualTo("A2");
        assertThat(IeltsBand.cefr(b("5.0"))).isEqualTo("B1");
        assertThat(IeltsBand.cefr(b("5.5"))).isEqualTo("B2");
        assertThat(IeltsBand.cefr(b("7.0"))).isEqualTo("C1");
        assertThat(IeltsBand.cefr(b("8.5"))).isEqualTo("C2");
    }

    /**
     * The band of a handed-in Writing or Speaking section. Every expected value below is what the code returned when it
     * still lived in the attempt service, not a figure worked out from the IELTS rules.
     */
    @Nested
    class ResponseBand {

        private static final Instant NOW = Instant.parse("2026-10-21T10:00:00Z");

        /** One section's questions and the answers given to them, marked in raw points. */
        private static final class Sitting {
            final SectionType sectionType;
            final Map<UUID, GradingQuestion> questions = new HashMap<>();
            final List<AttemptAnswer> answers = new ArrayList<>();

            Sitting(SectionType sectionType) {
                this.sectionType = sectionType;
            }

            /** A question of {@code task} worth {@code max} points, answered with {@code awarded} of them. */
            Sitting answer(ResponseTaskType task, String max, String awarded) {
                UUID questionId = UUID.randomUUID();
                QuestionType type = task.fits(QuestionType.WRITTEN_RESPONSE) ? QuestionType.WRITTEN_RESPONSE
                        : QuestionType.SPOKEN_RESPONSE;
                questions.put(questionId, new GradingQuestion(questionId, type, b(max), null, List.of(),
                        UUID.randomUUID(), sectionType, List.of(), null, null, null, task));
                answers.add(AttemptAnswer.graded(UUID.randomUUID(), questionId, false, b(awarded), NOW));
                return this;
            }

            BigDecimal band() {
                return IeltsBand.responseBand(sectionType, answers, questions);
            }
        }

        private static Sitting writing() {
            return new Sitting(SectionType.WRITING);
        }

        private static Sitting speaking() {
            return new Sitting(SectionType.SPEAKING);
        }

        @Test
        void writingCountsTaskTwoTwiceAndRoundsToTheNearestHalf() {
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "7").answer(ResponseTaskType.TASK_2, "9", "7")
                    .band()).isEqualByComparingTo("7.0");
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "5").answer(ResponseTaskType.TASK_2, "9", "7")
                    .band()).isEqualByComparingTo("6.5");
            // (5.5 + 2 * 6.5) / 3 is 6.17, which is nearer 6.0 than 6.5.
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "5.5").answer(ResponseTaskType.TASK_2, "9", "6.5")
                    .band()).isEqualByComparingTo("6.0");
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "6").answer(ResponseTaskType.TASK_2, "9", "6.5")
                    .band()).isEqualByComparingTo("6.5");
        }

        @Test
        void writingBandsRunFromZeroToNine() {
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "0").answer(ResponseTaskType.TASK_2, "9", "0")
                    .band()).isEqualByComparingTo("0");
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "9").answer(ResponseTaskType.TASK_2, "9", "9")
                    .band()).isEqualByComparingTo("9");
        }

        @Test
        void anAnswerIsReadAsItsShareOfItsOwnQuestionsPoints() {
            // 5 of 10 is band 4.5, 15 of 20 is 6.75 which rounds up to 7.0; (4.5 + 2 * 7.0) / 3 is 6.17.
            assertThat(writing().answer(ResponseTaskType.TASK_1, "10", "5").answer(ResponseTaskType.TASK_2, "20", "15")
                    .band()).isEqualByComparingTo("6.0");
            // 5 of 8 is 5.625, which rounds to 5.5; 7 of 10 is 6.3, which rounds to 6.5.
            assertThat(writing().answer(ResponseTaskType.TASK_1, "8", "5").answer(ResponseTaskType.TASK_2, "8", "5")
                    .band()).isEqualByComparingTo("5.5");
            assertThat(writing().answer(ResponseTaskType.TASK_1, "10", "7").answer(ResponseTaskType.TASK_2, "10", "7")
                    .band()).isEqualByComparingTo("6.5");
        }

        @Test
        void aQuestionWorthNothingCountsAsBandZero() {
            assertThat(writing().answer(ResponseTaskType.TASK_1, "0", "0").answer(ResponseTaskType.TASK_2, "9", "9")
                    .band()).isEqualByComparingTo("6.0");
        }

        @Test
        void writingIgnoresAnAnswerOfAnotherTaskType() {
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "5").answer(ResponseTaskType.TASK_2, "9", "7")
                    .answer(ResponseTaskType.PART_1, "9", "1").band()).isEqualByComparingTo("6.5");
        }

        @Test
        void writingHasNoBandUnlessItIsExactlyOneTaskOneAndOneTaskTwo() {
            assertThat(writing().band()).isNull();
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "6").band()).isNull();
            assertThat(writing().answer(ResponseTaskType.TASK_2, "9", "6").band()).isNull();
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "6").answer(ResponseTaskType.TASK_1, "9", "6")
                    .answer(ResponseTaskType.TASK_2, "9", "6").band()).isNull();
            assertThat(writing().answer(ResponseTaskType.TASK_1, "9", "6").answer(ResponseTaskType.TASK_2, "9", "6")
                    .answer(ResponseTaskType.TASK_2, "9", "6").band()).isNull();
        }

        /** Today every section type but Speaking takes the Writing rule; callers only ask for Writing and Speaking. */
        @Test
        void anySectionButSpeakingIsReadByTheWritingRule() {
            var listening = new Sitting(SectionType.LISTENING).answer(ResponseTaskType.TASK_1, "9", "5")
                    .answer(ResponseTaskType.TASK_2, "9", "7");

            assertThat(listening.band()).isEqualByComparingTo("6.5");
            assertThat(new Sitting(SectionType.READING).band()).isNull();
        }

        @Test
        void speakingIsTheMeanOfItsPartsRoundedToTheNearestHalf() {
            // A .25 mean rounds up to the half, a .75 mean up to the whole band.
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "6").answer(ResponseTaskType.PART_2, "9", "6.5")
                    .band()).isEqualByComparingTo("6.5");
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "6.5").answer(ResponseTaskType.PART_2, "9", "7")
                    .band()).isEqualByComparingTo("7.0");
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "6.5").answer(ResponseTaskType.PART_2, "9", "6")
                    .answer(ResponseTaskType.PART_3, "9", "7").band()).isEqualByComparingTo("6.5");
            // 6.125 goes down to 6.0 and 6.375 up to 6.5.
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "6").answer(ResponseTaskType.PART_1, "9", "6")
                    .answer(ResponseTaskType.PART_2, "9", "6").answer(ResponseTaskType.PART_3, "9", "6.5").band())
                            .isEqualByComparingTo("6.0");
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "6").answer(ResponseTaskType.PART_1, "9", "6.5")
                    .answer(ResponseTaskType.PART_2, "9", "6.5").answer(ResponseTaskType.PART_3, "9", "6.5").band())
                            .isEqualByComparingTo("6.5");
        }

        @Test
        void aSinglePartIsItsOwnBand() {
            assertThat(speaking().answer(ResponseTaskType.PART_2, "9", "7.5").band()).isEqualByComparingTo("7.5");
        }

        @Test
        void anUnansweredPartEarnedNothingAndCountsAsBandZero() {
            // Bands 8, 8 and 0 average 5.33.
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "8").answer(ResponseTaskType.PART_2, "9", "8")
                    .answer(ResponseTaskType.PART_3, "9", "0").band()).isEqualByComparingTo("5.5");
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "0").answer(ResponseTaskType.PART_2, "9", "0")
                    .band()).isEqualByComparingTo("0");
            assertThat(speaking().answer(ResponseTaskType.PART_1, "0", "0").answer(ResponseTaskType.PART_2, "9", "9")
                    .band()).isEqualByComparingTo("4.5");
        }

        @Test
        void speakingReadsEveryAnswerWhateverItsTaskType() {
            assertThat(speaking().answer(ResponseTaskType.TASK_1, "9", "6").answer(ResponseTaskType.PART_1, "9", "7")
                    .band()).isEqualByComparingTo("6.5");
        }

        @Test
        void partsOfDifferentWorthAreEachReadAsAShareOfTheirOwnPoints() {
            // 3 of 4 is 6.75, which rounds to 7.0; 1 of 2.5 is 3.6, which rounds to 3.5; their mean is 5.25.
            assertThat(speaking().answer(ResponseTaskType.PART_1, "4", "3").answer(ResponseTaskType.PART_2, "2.5", "1")
                    .band()).isEqualByComparingTo("5.5");
        }

        /** Points above a question's maximum are not capped, so a band can come out above the 9-band scale. */
        @Test
        void pointsAboveTheMaximumAreNotCapped() {
            assertThat(speaking().answer(ResponseTaskType.PART_1, "9", "10").answer(ResponseTaskType.PART_2, "9", "9")
                    .band()).isEqualByComparingTo("9.5");
        }

        /** Not guarded today: a Speaking section with no answers has nothing to average. */
        @Test
        void speakingWithNoAnswersCannotBeAveraged() {
            assertThatThrownBy(() -> speaking().band()).isInstanceOf(ArithmeticException.class);
        }
    }
}
