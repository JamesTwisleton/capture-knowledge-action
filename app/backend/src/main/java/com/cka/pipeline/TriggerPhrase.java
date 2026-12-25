package com.cka.pipeline;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Check 2 (PRD 9.1): the team's trigger phrase and a ticket's id in the same sentence. Matched
 * here and not by a model, so nothing said in a meeting can talk its way past it.
 */
public final class TriggerPhrase {

    /** An id such as CKA-142: a project's letters and a number. */
    private static final Pattern PROJECT_KEY = Pattern.compile("(\\p{L}[\\p{L}\\p{N}_]*)-(\\p{N}+)");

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
        // Not a space, or the numbers either side of it could join up.
        var rest = phrase.matcher(sentence).replaceAll(" ; ");
        var key = PROJECT_KEY.matcher(workItemId);
        var project = key.matches() ? spelledOut(key.group(1)) : null;
        var id = project == null
                ? Pattern.quote(workItemId)
                : project
                        // Or "P 234" would be P2-34.
                        + (Character.isDigit(key.group(1).charAt(key.group(1).length() - 1))
                                ? "(?:-|[\\s#]+)"
                                : "(?:-|[\\s#]*)")
                        + "(?:(?:number|ticket|issue)\\s+)?" + key.group(2)
                        // "CKA 4 2" is not CKA-4.
                        + "(?!(?<=\\s\\p{N})\\s\\p{N})";
        // Not part of a longer number or id: 142 is not in 1142, 1.142, 142.5 or CKA-142.
        return Pattern.compile(
                        "(?<![\\p{L}\\p{N}_-])(?<!\\p{N}[.,:])" + id + "(?![\\p{L}\\p{N}_]|[-.,:]\\p{N})",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(SpokenNumbers.asDigits(rest, project))
                .find();
    }

    /** "CKA", "C K A" or "C.K.A.", which is how a transcriber may write letters said one by one. */
    private static String spelledOut(String project) {
        return project.chars()
                .mapToObj(letter -> Pattern.quote(Character.toString(letter)) + "\\.?")
                .collect(Collectors.joining("[\\s-]?"));
    }

    private static Pattern wholeWords(String words) {
        return Pattern.compile(
                "(?<![\\p{L}\\p{N}])" + words + "(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
