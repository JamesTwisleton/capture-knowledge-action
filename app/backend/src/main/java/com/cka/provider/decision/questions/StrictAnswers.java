package com.cka.provider.decision.questions;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What makes an answer usable, whoever gave it: a number from 0 to 1 for every question, and no more. */
final class StrictAnswers {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private StrictAnswers() {}

    /** A missing node if the text is not one JSON value. */
    static JsonNode parse(String text) {
        try {
            return JSON.readTree(text == null ? "" : text);
        } catch (JacksonException e) {
            return JSON.missingNode();
        }
    }

    static List<String> problemsWith(JsonNode answer, Set<String> asked) {
        if (!answer.isObject()) {
            return List.of("not a single JSON object");
        }
        var problems = new ArrayList<String>();
        for (var key : asked) {
            var value = answer.get(key);
            if (value == null) {
                problems.add("no answer to " + key);
            } else if (!isProbability(value)) {
                problems.add(key + " is not a number from 0 to 1");
            }
        }
        // Not named, because the name is the model's own words and this message is logged.
        if (!asked.containsAll(answer.propertyNames())) {
            problems.add("answers to questions that were not asked");
        }
        return problems;
    }

    /** The default is for a number too big for a double, which {@code asDouble()} would throw on. */
    private static boolean isProbability(JsonNode value) {
        return value.isNumber() && value.asDouble(-1) >= 0 && value.asDouble(-1) <= 1;
    }
}
