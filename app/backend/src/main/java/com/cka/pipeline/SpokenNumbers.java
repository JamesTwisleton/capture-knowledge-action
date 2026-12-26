package com.cka.pipeline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Ticket numbers as people say them, written as digits: "one four two", "one forty-two" and "a hundred and
 * forty-two" are all 142. Words that make no single number, such as "forty-two two", stay words.
 */
final class SpokenNumbers {

    private static final Map<String, Integer> DIGITS =
            numbered(1, "one", "two", "three", "four", "five", "six", "seven", "eight", "nine");
    private static final Map<String, Integer> TEENS = numbered(
            10,
            "ten",
            "eleven",
            "twelve",
            "thirteen",
            "fourteen",
            "fifteen",
            "sixteen",
            "seventeen",
            "eighteen",
            "nineteen");
    private static final Map<String, Integer> TENS =
            numbered(2, "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety");
    private static final List<String> ZEROS = List.of("zero", "nought", "oh", "o");

    private static final String END = "(?![\\p{L}\\p{N}_])";
    private static final String COUNTING = "(?:" + String.join("|", DIGITS.keySet()) + "|"
            + String.join("|", TEENS.keySet()) + "|" + String.join("|", TENS.keySet()) + ")" + END;
    private static final String LARGE = "hundred|thousand|million|billion";
    private static final String OTHERS = "(?:" + LARGE + "|zero|nought)" + END;
    /** Not a dash with spaces, which starts a new thought: "ticket forty - two of us agreed". */
    private static final String JOIN = "(?:\\s+|-)";
    /** "Oh" only before another number or the end of a clause. In "one four oh no" it could be either. */
    private static final String NEXT = "(?:" + COUNTING + "|" + OTHERS + "|oh?(?=(?:" + JOIN + "oh?)*(?:" + JOIN
            + COUNTING + "|\\s*(?:[.,;:?!]|$))))";

    /**
     * As many number words as there are, or none: possessive, so that it never settles for some of them. Words
     * that may be the end of a longer number, or are followed by the rest of one, are none.
     */
    private static final Pattern WORDS = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])(?<!\\bpoint\\s)(?<!\\p{N}[\\s-])"
                    + "(?:" + COUNTING + "|" + OTHERS + "|a(?=\\s+(?:hundred|thousand)" + END + "))"
                    + "(?:(?:" + JOIN + "|(?<=" + LARGE + ")\\s+and\\s+|(?<=thousand),\\s+)" + NEXT + ")*+"
                    + "(?!-\\p{L}|\\s+(?:oh?|point|per\\s?cent|double|triple|hundredth|thousandth)" + END
                    + "|" + JOIN + "\\p{N}|(?<=" + LARGE + ")\\s+and\\s+\\p{N}"
                    + "|(?<=ty|hundred|thousand)(?:\\s+and)?\\s+(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth)"
                    + END + ")",
            Pattern.CASE_INSENSITIVE);

    /** Three or more, because two may well be two numbers: "7 2 days ago". */
    private static final Pattern SPACED_DIGITS =
            Pattern.compile("(?<![\\p{L}\\p{N}_-])(?<!\\p{N}[.,:\\s])\\p{Nd}(?:\\s\\p{Nd}){2,}+(?![\\p{L}\\p{N}_])");

    private static final String TICKET_WORDS = "\\b(?:ticket|issue|number|item|story|bug|task|card)s?";

    /** Longer than any introduction. A line with no full stop can be very long, and is looked at for every ticket. */
    private static final int INTRODUCTION_LENGTH = 60;

    private SpokenNumbers() {}

    /**
     * @param project the pattern of a ticket key's letters, or {@code null}. A number said in one word, or as two
     *                digits, counts only straight after them, or after a word such as "ticket": "close this one" is
     *                not ticket 1, and "one two" is not ticket 12
     */
    static String asDigits(String text, String project) {
        var introduction = Pattern.compile(
                "(?:" + TICKET_WORDS + (project == null ? "" : "|" + project) + ")(?:-|[\\s#:]*)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        // Transcribers and editors write several hyphens and spaces. A long dash is no hyphen.
        var plain = text.replaceAll("(?<=\\p{L})[\\p{Pd}&&[^\u2014\u2015]](?=\\p{L})", "-")
                .replaceAll("\\p{Z}", " ");
        var joined = SPACED_DIGITS.matcher(plain).replaceAll(run -> run.group().replaceAll("\\s", ""));
        return WORDS.matcher(joined).replaceAll(run -> digits(run, joined, introduction));
    }

    private static String digits(MatchResult run, String text, Pattern introduction) {
        var words = Arrays.stream(run.group().toLowerCase(Locale.ROOT).split("[\\s,-]+"))
                .filter(word -> !word.equals("and"))
                .toList();
        var few = words.size() == 1 || words.size() == 2 && DIGITS.keySet().containsAll(words);
        var before = text.substring(Math.max(0, run.start() - INTRODUCTION_LENGTH), run.start());
        if (few && !introduction.matcher(before).find()) {
            return run.group();
        }
        var number = words.contains("hundred") || words.contains("thousand") ? counted(words) : sideBySide(words);
        return number == null ? run.group() : number;
    }

    /** "Twelve hundred and five": each part once, largest first. */
    private static String counted(List<String> words) {
        var total = 0;
        var rest = words;
        for (var unit : List.of("thousand", "hundred")) {
            var at = rest.indexOf(unit);
            if (at >= 0) {
                var times = underAHundred(rest.subList(0, at));
                if (times == null) {
                    return null;
                }
                total += times * (unit.equals("thousand") ? 1000 : 100);
                rest = rest.subList(at + 1, rest.size());
            }
        }
        var units = rest.isEmpty() ? Integer.valueOf(0) : underAHundred(rest);
        return units == null ? null : String.valueOf(total + units);
    }

    private static Integer underAHundred(List<String> words) {
        if (words.equals(List.of("a"))) {
            return 1;
        }
        var parts = words.stream().anyMatch(word -> word.matches(LARGE)) ? List.<String>of() : parts(words);
        return parts.size() == 1 ? Integer.valueOf(parts.getFirst()) : null;
    }

    /** "One four two", or "one forty-two" and "twelve oh five", where all but the first have two digits. */
    private static String sideBySide(List<String> words) {
        var parts = parts(words);
        if (parts.stream().allMatch(part -> part.length() == 1)) {
            return String.join("", parts);
        }
        var pairs = new ArrayList<String>();
        for (var part : parts) {
            if (!pairs.isEmpty() && pairs.getLast().equals("0")) {
                pairs.set(pairs.size() - 1, "0" + part);
            } else {
                pairs.add(part);
            }
        }
        return pairs.stream().skip(1).allMatch(part -> part.length() == 2) ? String.join("", pairs) : null;
    }

    /** "Forty two" is one part, 42. */
    private static List<String> parts(List<String> words) {
        var parts = new ArrayList<String>();
        for (var i = 0; i < words.size(); i++) {
            var word = words.get(i);
            if (TENS.containsKey(word)) {
                var unit = i + 1 < words.size() ? DIGITS.get(words.get(i + 1)) : null;
                parts.add(String.valueOf(TENS.get(word) * 10 + (unit == null ? 0 : unit)));
                i += unit == null ? 0 : 1;
            } else if (ZEROS.contains(word)) {
                parts.add("0");
            } else {
                var number = DIGITS.getOrDefault(word, TEENS.get(word));
                // Too long to be a part, so "two million and forty two" stays words.
                parts.add(number == null ? word : String.valueOf(number));
            }
        }
        return parts;
    }

    private static Map<String, Integer> numbered(int first, String... words) {
        return IntStream.range(0, words.length).boxed().collect(Collectors.toMap(i -> words[i], i -> first + i));
    }
}
