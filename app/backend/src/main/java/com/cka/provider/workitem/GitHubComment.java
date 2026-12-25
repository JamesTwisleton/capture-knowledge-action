package com.cka.provider.workitem;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A {@link MeetingComment} or a {@link CloseReason} as GitHub Markdown, ending in a marker GitHub does not show.
 *
 * <p>The meeting's name and the excerpt are other people's words, so both are shown as code,
 * where Markdown makes {@code @name} and {@code -->} plain characters. Only a backtick ends code,
 * so backticks are replaced.
 */
public final class GitHubComment {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK);

    /**
     * At the end only: one quoted further up is somebody's text, not a marker. On a line of its own,
     * because GitHub starts each line of a quoted reply with {@code >}.
     */
    private static final Pattern MARKER =
            Pattern.compile("(?m)^<!-- cka-meeting:([0-9a-f]{64}) cka-chain:[0-9a-f-]{36} -->\\s*\\z");

    /** Ends the comment that says why an item was closed. One chain proposes closing an item once. */
    private static final Pattern CLOSE_MARKER =
            Pattern.compile("(?m)^<!-- cka-closed cka-chain:([0-9a-f-]{36}) -->\\s*\\z");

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
                + block(comment.excerpt())
                + "<!-- cka-meeting:" + hash(comment.sourceId()) + " cka-chain:" + comment.chainId() + " -->";
    }

    /** True even if somebody else closed the item first, because it claims the approval and not the close. */
    static String text(CloseReason reason) {
        return "A person approved closing this item in CKA.\n\n"
                + "Somebody asked for it in "
                + (reason.meeting() == null ? "a meeting" : inline(reason.meeting())) + ", captured on "
                + reason.capturedAt().atZone(ZoneOffset.UTC).format(DATE) + " (UTC). CKA's score for that was "
                + String.format(Locale.UK, "%.1f", reason.confidence() * 100)
                + "%.\n\n"
                + (reason.approvedBy() == null ? "" : "Approved by: " + inline(reason.approvedBy()) + "\n\n")
                + block(reason.excerpt())
                + "<!-- cka-closed cka-chain:" + reason.chainId() + " -->";
    }

    /** Whether this text ends in the marker of the close this chain led to. */
    static boolean saysWhyClosed(UUID chainId, String text) {
        var marker = CLOSE_MARKER.matcher(text);
        return marker.find() && marker.group(1).equals(chainId.toString());
    }

    /**
     * Whether this text ends in the marker of the meeting this comment is about. The chain is ignored, because
     * capturing a meeting again starts a new one. The title's hash will do too: before T24 nothing else was kept.
     * It does not prove CKA wrote it, because a marker can be copied.
     */
    static boolean isAbout(MeetingComment comment, String text) {
        var marker = MARKER.matcher(text);
        return marker.find()
                && (marker.group(1).equals(hash(comment.sourceId()))
                        || marker.group(1).equals(hash(comment.meeting())));
    }

    /** Whether CKA wrote this text, about any meeting. T19's reset deletes the comments this accepts. */
    public static boolean isCkas(String text) {
        return MARKER.matcher(text).find() || CLOSE_MARKER.matcher(text).find();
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

    private static String block(String excerpt) {
        return excerpt == null ? "" : "```\n" + withoutBackticks(excerpt) + "\n```\n\n";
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
