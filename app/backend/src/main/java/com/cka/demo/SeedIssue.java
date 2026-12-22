package com.cka.demo;

import java.io.IOException;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/**
 * One synthetic issue of the demo, from {@code demo/issues.json}.
 *
 * @param key   what the meeting script calls it, because GitHub chooses the number
 * @param title unique, because it is how an issue on GitHub is matched to its key
 * @param state {@code open} or {@code closed}, as GitHub spells it
 */
public record SeedIssue(String key, String title, String body, List<String> labels, String state) {

    /** In the order to create them: {@link MeetingScript} needs the last ones to have the highest numbers. */
    public static List<SeedIssue> all() throws IOException {
        try (var json = SeedIssue.class.getResourceAsStream("/demo/issues.json")) {
            return List.of(JsonMapper.shared().readValue(json, SeedIssue[].class));
        }
    }
}
