package com.cka.provider.workitem;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A {@link MeetingComment} as GitHub Markdown, ending in a marker GitHub does not show.
 *
 * <p>The meeting's name and the excerpt are other people's words, so both are shown as code,
 * where Markdown makes {@code @name} and {@code -->} plain characters. Only a backtick ends code,
 * so backticks are replaced.
 */
public final class GitHubComment {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK);

    /**
     * At the end only: one quoted further up is somebody's text, not a marker. On a line of its own,
     * because GitHub starts each line of a quoted reply with {@code >}. {@code cka-meeting} holds the
     * title's hash and is what CKA wrote before T24; {@code cka-source} holds the source ID's.
     */
    private static final Pattern MARKER =
            Pattern.compile("(?m)^<!-- cka-(meeting|source):([0-9a-f]{64}) cka-chain:[0-9a-f-]{36} -->\\s*\\z");

    /**
     * The only addresses made into links, with nothing in them that means something in Markdown. A note in a
     * vault has the address of a file on CKA's own machine, which no reader of the ticket can open.
     */
    private static final Pattern WEB_ADDRESS =
            Pattern.compile("https://[a-zA-Z0-9.-]+(:\\d+)?(/[a-zA-Z0-9/._~%+=&?#-]*)?");

    private GitHubComment() {}

    static String text(MeetingComment comment) {
        return "This item was discussed in " + inline(comment.meeting()) + ", captured on "
                + comment.capturedAt().atZone(ZoneOffset.UTC).format(DATE) + " (UTC).\n\n"
                + "Notes: " + link(comment.pageLocation()) + "\n\n"
                + (comment.excerpt() == null ? "" : "```\n" + withoutBackticks(comment.excerpt()) + "\n```\n\n")
                + "<!-- cka-source:" + hash(comment.sourceId()) + " cka-chain:" + comment.chainId() + " -->";
    }

    /**
     * Whether this text ends in the marker of the meeting this comment is about. The chain is ignored, because capturing a
     * meeting again starts a new one. It does not prove CKA wrote it: a marker can be copied.
     */
    static boolean isAbout(MeetingComment comment, String text) {
        var marker = MARKER.matcher(text);
        return marker.find()
                && marker.group(2)
                        .equals(hash(marker.group(1).equals("source") ? comment.sourceId() : comment.meeting()));
    }

    /** Whether CKA wrote this text, about any meeting. T19's reset deletes the comments this accepts. */
    public static boolean isCkas(String text) {
        return MARKER.matcher(text).find();
    }

    /** Either can hold anything, including the end of the marker, so the marker holds its hash. */
    private static String hash(String meeting) {
        try {
            var sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(meeting.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }

    private static String link(String location) {
        return WEB_ADDRESS.matcher(location).matches() ? "<" + location + ">" : inline(location);
    }

    private static String inline(String text) {
        return "`" + withoutBackticks(text).replaceAll("\\s+", " ") + "`";
    }

    private static String withoutBackticks(String text) {
        return text.replace('`', '\'');
    }
}
