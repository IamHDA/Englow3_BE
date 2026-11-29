package com.englow3.exam.entity;

/**
 * The answer shapes of a question. The first four are the ones the sitting engine can grade; the last two are authored
 * but not yet sat.
 * <ul>
 * <li>{@code SINGLE_CHOICE}: exactly one correct option, right or wrong.</li>
 * <li>{@code MULTIPLE_CHOICE}: "choose N letters" - N correct options, each worth an equal share of the question, in no
 * order, and never more than N chosen.</li>
 * <li>{@code TEXT_ENTRY}: the learner types the answer, graded against {@code question_accepted_answers} (gap-fill,
 * completion, short answer).</li>
 * <li>{@code MATCHING}: the learner picks one entry from the list the whole question set shares
 * ({@code question_set_options}) - matching headings, information, features, sentence endings, map labels. The key is
 * in {@code question_matching_answers}.</li>
 * <li>{@code WRITTEN_RESPONSE}: an essay or report (IELTS Writing Task 1 or 2), graded by criteria against
 * {@code rubric_notes} and {@code sample_answer}, with an optional {@code minimum_words}. It has no options, accepted
 * answers or matching answers, and lives only in a WRITING section.</li>
 * <li>{@code SPOKEN_RESPONSE}: a recorded answer (IELTS Speaking Part 1, 2 or 3), graded by criteria against
 * {@code rubric_notes} and {@code sample_answer}. Same shape as a written one without the word count, and lives only in
 * a SPEAKING section.</li>
 * </ul>
 */
public enum QuestionType {
    SINGLE_CHOICE, MULTIPLE_CHOICE, TEXT_ENTRY, MATCHING, WRITTEN_RESPONSE, SPOKEN_RESPONSE;

    /** Graded by criteria, not against an answer key. */
    public boolean isProductive() {
        return this == WRITTEN_RESPONSE || this == SPOKEN_RESPONSE;
    }
}
