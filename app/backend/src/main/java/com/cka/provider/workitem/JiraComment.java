package com.cka.provider.workitem;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * A {@link MeetingComment} as Jira takes one: a document in the Atlassian Document Format, and a property
 * that people do not see, saying which meeting it is about.
 *
 * <p>In a document a mention or a link is a node of its own, never characters in a text. So other people's
 * words are safe as text, and are shown as code only to mark them as theirs.
 */
final class JiraComment {

    /** The property's name. Changing it would make CKA comment again on every ticket. */
    private static final String PROPERTY = "cka-meeting";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK);

    private JiraComment() {}

    /** What to send, to be written as JSON. */
    static Map<String, Object> of(MeetingComment comment) {
        var content = new ArrayList<Object>();
        content.add(paragraph(
                text("This item was discussed in "),
                code(comment.meeting()),
                text(", captured on "
                        + comment.capturedAt().atZone(ZoneOffset.UTC).format(DATE) + " (UTC).")));
        content.add(paragraph(text("Notes: "), code(comment.pageLocation())));
        if (comment.excerpt() != null) {
            content.add(Map.of("type", "codeBlock", "content", List.of(text(comment.excerpt()))));
        }
        var about = Map.of("meeting", comment.meetingHash(), "chain", comment.chainId());
        return Map.of("body", document(content), "properties", List.of(Map.of("key", PROPERTY, "value", about)));
    }

    /** Whether these are the properties of this meeting's comment. The chain is ignored: a recapture starts a new one. */
    static boolean isAbout(MeetingComment comment, List<Property> properties) {
        return properties.stream()
                .anyMatch(property -> PROPERTY.equals(property.key())
                        && comment.meetingHash()
                                .equals(property.value().path("meeting").asString("")));
    }

    static Map<String, Object> document(List<Object> content) {
        return Map.of("type", "doc", "version", 1, "content", content);
    }

    static Object paragraph(Object... content) {
        return Map.of("type", "paragraph", "content", List.of(content));
    }

    static Map<String, Object> text(String text) {
        return Map.of("type", "text", "text", text);
    }

    private static Map<String, Object> code(String text) {
        return Map.of("type", "text", "text", text, "marks", List.of(Map.of("type", "code")));
    }

    record Property(String key, JsonNode value) {}
}
