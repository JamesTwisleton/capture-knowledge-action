package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import java.util.List;
import java.util.regex.Pattern;

/** What a meeting's title says about it, whichever source it came from. */
final class MeetingName {

    /**
     * Where Meet's own timestamp begins, in the two forms a real folder has shown:
     * "Sprint Refinement started 2026/06/27 21:43 BST" and "Meeting Jun 27, 2026 at 21:43 BST".
     * A dash or an opening bracket before the date is allowed for too, though not yet seen.
     * Cutting at the date — rather than at " at ", which leaves the date behind — is what leaves
     * the name somebody actually gave the meeting.
     */
    private static final Pattern MEET_TIMESTAMP = Pattern.compile("(^|\\s+)([-(]\\s*)?(started\\s+)?"
            + "(\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}|[A-Z][a-z]{2}\\s+\\d{1,2},\\s*\\d{4})");

    /** A date and a time. A date alone may be part of the name, as in "Budget 2027-01-01 review", used every week. */
    private static final Pattern MEET_TIME = Pattern.compile(MEET_TIMESTAMP.pattern() + "(\\s+at)?\\s+\\d{1,2}:\\d{2}");

    /**
     * The word Meet uses when nobody named the meeting. Everything after it is a date, so what
     * is left is a placeholder rather than a type, and calling it one would give every unnamed
     * meeting a type of "Meeting".
     */
    private static final List<String> UNNAMED = List.of("Meeting", "Meet");

    /** What Drive prepends to a duplicated file, and prepends again to a duplicate of that. */
    private static final String COPY_PREFIX = "Copy of ";

    private MeetingName() {}

    static boolean hasTime(String title) {
        return MEET_TIME.matcher(normalised(title)).find();
    }

    /**
     * The content type is the meeting's own name, and nothing here maps it to anything. PRD 7.6
     * keys prompts by content type and lets a team add one by adding a row, and
     * {@code PromptStore.current} already falls back to the General prompt for a type it has
     * never seen — so a table of known meeting names here would be a second place to add a
     * meeting type, and the one that silently wins.
     *
     * <p>The name is the title with Meet's timestamp removed: "Sprint Refinement started
     * 2026/11/08 14:32 GMT" is one meeting, but the type it shares with every other refinement is
     * "Sprint Refinement". Brackets are left alone — "Planning (Q4)" is a name, not a timestamp.
     *
     * <p>A title with no name left in it is {@link CapturedContent#UNKNOWN_CONTENT_TYPE} rather
     * than empty, since {@code contentType} is {@code @NonNull} and an empty one gives a prompt
     * nothing to key on.
     */
    static String contentType(String title) {
        // Drive's own prefix when somebody duplicates a file, not part of what the meeting was
        // called — and without removing it the placeholder check below sees "Copy of Meeting"
        // rather than "Meeting", so a nameless meeting quietly acquires a content type.
        var name = title.trim();
        while (name.startsWith(COPY_PREFIX)) {
            name = name.substring(COPY_PREFIX.length()).trim();
        }
        var timestamp = MEET_TIMESTAMP.matcher(normalised(name));
        if (timestamp.find()) {
            name = name.substring(0, timestamp.start()).trim();
        }
        return name.isEmpty() || UNNAMED.contains(name) ? CapturedContent.UNKNOWN_CONTENT_TYPE : name;
    }

    /**
     * Dashes, flattened to one kind. Meet separates a meeting's name from the file's role with an
     * <em>en</em> dash — "Meeting started 2026/06/27 21:43 BST – Notes by Gemini", U+2013 — and
     * matching an ASCII hyphen against that finds nothing at all, silently, because a file that
     * matches no suffix is simply not part of any meeting. Normalising rather than writing the
     * en dash into the constants keeps them readable and accepts either, which matters because
     * the character is a vendor's choice and nothing promises it will not change again.
     *
     * <p>One character for one, so an index into the normalised name is an index into the
     * original, and the title keeps the dash the folder actually used.
     */
    static String normalised(String name) {
        return name.replace('\u2013', '-').replace('\u2014', '-');
    }
}
