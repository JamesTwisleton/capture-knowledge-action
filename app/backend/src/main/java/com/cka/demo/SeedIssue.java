package com.cka.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/**
 * One of the demo's issues, as {@code demo/issues.json} says it should be.
 *
 * @param number the number GitHub must give it, because the recorded meeting says it aloud
 */
record SeedIssue(int number, String title, String body, List<String> labels, String state) {

    /** In number order, which is the order they have to be created in. */
    static List<SeedIssue> all() {
        try (var json = SeedIssue.class.getResourceAsStream("/demo/issues.json")) {
            return List.of(JsonMapper.shared().readValue(json, SeedIssue[].class));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The description as GitHub holds it, ending in the marker that says CKA made this issue. */
    String markedBody() {
        return body + "\n\n" + marker(number);
    }

    /** Hidden by GitHub. It names the issue's number, so a copy under another number does not count. */
    static String marker(int number) {
        return "<!-- cka-demo-seed:" + number + " -->";
    }
}
