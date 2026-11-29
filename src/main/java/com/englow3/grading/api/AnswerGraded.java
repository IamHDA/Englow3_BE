package com.englow3.grading.api;

import java.util.UUID;

/**
 * An answer's marking has just got a result - from the AI, a reviewer, or an administrator's correction. Published
 * inside the grading transaction and delivered to listeners after it commits, so a listener only ever hears about a
 * result that is really there; it reads the result through {@link AnswerGrader#current}.
 * <p>
 * Lives in the grading module, which owns the fact; whoever cares listens. The grading module neither knows nor depends
 * on who that is.
 */
public record AnswerGraded(UUID answerId) {
}
