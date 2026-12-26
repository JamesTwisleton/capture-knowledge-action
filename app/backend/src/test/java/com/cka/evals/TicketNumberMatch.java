package com.cka.evals;

import com.cka.core.WorkItem;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The floor: no AI, only numbers. "Ticket 87", "#87" and "number eighty-seven" are certain; a bare
 * "87" might be a price, so it goes to a person, and so does "87 tickets".
 */
final class TicketNumberMatch implements Contender {

    static final double NAMED = 1.0;
    static final double BARE = 0.5;

    private static final String[] TO_NINETEEN = ("oh one two three four five six seven eight nine ten eleven twelve"
                    + " thirteen fourteen fifteen sixteen seventeen eighteen nineteen")
            .split(" ");
    private static final String[] TENS = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ");

    private static final String WORD =
            "(?:zero|hundred|" + String.join("|", TO_NINETEEN) + "|" + String.join("|", TENS) + ")";
    private static final String TICKET = "(?:ticket|issue|card|bug|number)";

    /** A number in digits or in words. "2.40" and "1,200" are matched whole, so they are not tickets. */
    private static final Pattern NUMBER = Pattern.compile("(?<before>#|\\b" + TICKET + " )?"
            + "\\b(?<number>\\d+(?:[.,:]\\d+)*|" + WORD + "(?: (?:and )?" + WORD + ")*)\\b"
            + "(?<after> " + TICKET + "\\b)?");

    @Override
    public String name() {
        return "Ticket numbers, no AI (baseline)";
    }

    @Override
    public String version() {
        return "1";
    }

    @Override
    public boolean calibrated() {
        return false;
    }

    @Override
    public Scores score(String passage, List<WorkItem> tickets) {
        var ticketSaidAs = new HashMap<String, String>();
        tickets.forEach(ticket -> waysToSay(ticket.id()).forEach(way -> ticketSaidAs.put(way, ticket.id())));
        var scores = tickets.stream().collect(Collectors.toMap(WorkItem::id, ticket -> 0.0));
        var unlisted = 0.0;

        var numbers = NUMBER.matcher(passage.toLowerCase().replace('-', ' '));
        while (numbers.find()) {
            var named = numbers.group("before") != null || numbers.group("after") != null;
            var ticket = ticketSaidAs.get(numbers.group("number"));
            if (ticket != null) {
                scores.merge(ticket, named ? NAMED : BARE, Math::max);
            } else if (named) {
                unlisted = NAMED;
            }
        }
        return new Scores(scores, unlisted, 0);
    }

    /** 214 is "214", "two hundred and fourteen", "two hundred fourteen", "two fourteen" or "two one four". */
    private static List<String> waysToSay(String id) {
        var ways = new ArrayList<>(List.of(id));
        var number = Integer.parseInt(id);
        ways.add(id.chars().mapToObj(digit -> TO_NINETEEN[digit - '0']).collect(Collectors.joining(" ")));
        if (number < 100) {
            ways.add(belowHundred(number));
        } else {
            var hundreds = belowHundred(number / 100);
            var rest = belowHundred(number % 100);
            ways.add(hundreds + " hundred and " + rest);
            ways.add(hundreds + " hundred " + rest);
            ways.add(hundreds + (number % 100 < 10 ? " oh " : " ") + rest);
        }
        return ways;
    }

    private static String belowHundred(int number) {
        if (number < 20) {
            return TO_NINETEEN[number];
        }
        return TENS[number / 10 - 2] + (number % 10 == 0 ? "" : " " + TO_NINETEEN[number % 10]);
    }
}
