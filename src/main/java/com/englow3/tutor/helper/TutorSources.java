package com.englow3.tutor.helper;

import java.util.List;
import com.englow3.tutor.dto.result.TutorSourceResult;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.JacksonException;

public final class TutorSources {
    private static final ObjectMapper MAPPER = JsonMapper.builderWithJackson2Defaults().build();

    private TutorSources() {
    }

    public static String cited(String json, String content) {
        try {
            return MAPPER.writeValueAsString(
                    parse(json).stream().filter(source -> content.contains("[" + source.label() + "]")).toList());
        } catch (JacksonException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static List<TutorSourceResult> parse(String json) {
        if (json == null || json.isBlank())
            return List.of();
        try {
            return MAPPER.readValue(json, new TypeReference<List<TutorSourceResult>>() {
            });
        } catch (JacksonException malformed) {
            throw new IllegalStateException("Invalid tutor source snapshot", malformed);
        }
    }
}
