package com.englow3.exam.helper;

import java.util.List;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** The answers an attempt's draft stores, as JSON. */
public final class DraftAnswers {

    private DraftAnswers() {
    }

    public static List<SubmittedAnswer> read(ObjectMapper mapper, String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<SubmittedAnswer>>() {
            });
        } catch (JacksonException failure) {
            throw new IllegalStateException("Stored exam draft is invalid", failure);
        }
    }

    public static String write(ObjectMapper mapper, List<SubmittedAnswer> answers) {
        return mapper.writeValueAsString(answers);
    }
}
