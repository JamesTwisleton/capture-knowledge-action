package com.cka.provider.workitem;

import com.cka.core.ChainId;
import com.cka.core.Knowledge;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What CKA writes on a work item that was discussed: the meeting, the date and a link. What was
 * said is added only if {@code CKA_COMMENT_INCLUDE_EXCERPT} is on, because a ticket is often
 * readable by more people than were in the meeting.
 *
 * <p>The meeting's name and the excerpt are other people's words, so both are shown as code,
 * where Markdown makes {@code @name} and {@code -->} plain characters. Only a backtick ends code,
 * so backticks are replaced.
 */
@Component
public class AutomaticComment {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK).withZone(ZoneOffset.UTC);

    private static final Pattern MARKER_AT_END = Pattern.compile("<!-- cka-chain:[0-9a-f-]{36} -->\\s*\\z");

    private final boolean includeExcerpt;

    public AutomaticComment(@Value("${cka.comment.include-excerpt}") boolean includeExcerpt) {
        this.includeExcerpt = includeExcerpt;
    }

    /**
     * The date is when CKA captured the meeting, and says so: nothing in the core records when it
     * was held. Meet puts that in the title.
     */
    public String text(UUID chainId, Knowledge knowledge, String excerpt) {
        var captured = DATE.format(Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(chainId)));
        return "This item was discussed in " + inline(knowledge.content().title()) + ", captured on " + captured
                + " (UTC).\n\n"
                + "Notes: " + inline(knowledge.page().location()) + "\n\n"
                + (includeExcerpt ? "```\n" + withoutBackticks(excerpt) + "\n```\n\n" : "")
                + marker(chainId);
    }

    /** Invisible on GitHub. Says which chain wrote a comment, so it is not written twice. */
    static String marker(UUID chainId) {
        return "<!-- cka-chain:" + chainId + " -->";
    }

    /** The marker a comment ends with. One quoted further up is somebody's text, not a marker. */
    static Optional<String> markerOf(String comment) {
        var match = MARKER_AT_END.matcher(comment);
        return match.find() ? Optional.of(match.group().strip()) : Optional.empty();
    }

    private static String inline(String text) {
        return "`" + withoutBackticks(text).replaceAll("\\s+", " ") + "`";
    }

    private static String withoutBackticks(String text) {
        return text.replace('`', '\'');
    }
}
