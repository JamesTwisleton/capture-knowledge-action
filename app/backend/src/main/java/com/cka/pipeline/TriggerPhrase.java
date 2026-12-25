package com.cka.pipeline;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Check 2 (PRD 9.1): the team's trigger phrase and a ticket's id in the same sentence. Matched
 * here and not by a model, so nothing said in a meeting can talk its way past it.
 */
public final class TriggerPhrase {

    /** So that 142 is not found in what a reader sees as 1142. */
    private static final Pattern UNSEEN =
            Pattern.compile("[\\p{Cf}\\p{Cc}\\x{34f}\\x{17b4}\\x{17b5}\\x{180b}-\\x{180f}\\x{2065}"
                    + "\\x{fe00}-\\x{fe0f}\\x{e0100}-\\x{e01ef}&&[^\\s]]");

    /** A mark that changes direction between two digits: a reader sees them in another order. */
    private static final Pattern TURNED = Pattern.compile("\\p{N}\\p{Cf}*[\\x{200e}\\x{200f}\\x{61c}]\\p{Cf}*\\p{N}");

    private final Pattern phrase;

    /** A blank phrase matches nothing, which leaves state changes off. */
    public TriggerPhrase(String phrase) {
        // Words only, so that commas the transcriber adds or leaves out do not matter. A full stop
        // still does: it ends the sentence, and the id has to be in the same one.
        var words = Arrays.stream(phrase.split("[^\\p{L}\\p{N}]+"))
                .filter(word -> !word.isEmpty())
                .map(Pattern::quote)
                .collect(Collectors.joining("[^\\p{L}\\p{N}]+"));
        this.phrase = words.isEmpty() ? null : wholeWords(words);
    }

    public boolean isSet() {
        return phrase != null;
    }

    boolean isSaidWith(String workItemId, String sentence) {
        if (!isSet() || !phrase.matcher(sentence).find()) {
            return false;
        }
        // Without the phrase, so that a number inside the phrase is never read as a ticket.
        var spoken = phrase.matcher(sentence).replaceAll(" ");
        if (TURNED.matcher(spoken).find()) {
            return false;
        }
        var rest = UNSEEN.matcher(spoken).replaceAll("");
        // Not part of a longer number or id: 142 is not in 1142, 1.142, 142.5 or CKA-142.
        return Pattern.compile(
                        "(?<![\\p{L}\\p{N}_-])(?<!\\p{N}[.,:])" + Pattern.quote(workItemId)
                                + "(?![\\p{L}\\p{N}_]|[-.,:]\\p{N})",
                        Pattern.CASE_INSENSITIVE)
                .matcher(rest)
                .find();
    }

    private static Pattern wholeWords(String words) {
        return Pattern.compile(
                "(?<![\\p{L}\\p{N}])" + words + "(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
