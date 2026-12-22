package com.cka.evals;

import com.cka.evals.EvalSet.Passage;
import com.cka.evals.Interval.Tally;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/** Turns a run and the answer key into the report people read. */
final class Report {

    /** At or above it, CKA comments without asking. */
    static final double AUTOMATIC = 0.9;

    /** Below it, a score is not a mention at all. Between the two, a person decides. */
    static final double FLOOR = 0.5;

    private static final double[] BANDS = {0, 0.1, 0.5, 0.85, 0.95, 1};

    /** Below this many answers, a band is shown but should not be read. */
    private static final int ENOUGH_TO_READ = 30;

    /** About how many it takes to pin a share near 90% down to 5 points either way. */
    static final int ENOUGH_TO_JUDGE = 150;

    private static final int[] TICKET_COUNTS = {30, 100, 300, 1000};
    private static final int PASSAGES_IN_AN_HOUR = 50;

    /** One yes/no question: does this passage discuss this ticket? */
    record Pair(Passage passage, String ticket, double score, boolean discussed) {}

    private final Run run;
    private final EvalSet set;
    private final Key key;
    private final List<String> meetings;
    private final List<Pair> pairs = new ArrayList<>();
    private final List<Pair> unlisted = new ArrayList<>();

    Report(Run run, EvalSet set, Key key) {
        if (!run.asked().equals(Run.fingerprint(set))) {
            throw new IllegalStateException("The tickets or meetings have changed since this run: run it again");
        }
        this.run = run;
        this.set = set;
        this.key = key;
        this.meetings = set.passages().stream().map(Passage::meeting).distinct().toList();
        var answers = run.answers().stream().collect(Collectors.toMap(Run.Answer::passage, a -> a));
        for (var passage : set.passages()) {
            var answer = answers.get(passage.id());
            var correct = key.of(passage.id()).answer();
            for (var ticket : set.tickets()) {
                var score = answer.tickets().getOrDefault(ticket.id(), 0.0);
                pairs.add(new Pair(passage, ticket.id(), score, correct.contains(ticket.id())));
            }
            unlisted.add(new Pair(passage, Key.UNLISTED, answer.unlisted(), correct.contains(Key.UNLISTED)));
        }
    }

    String markdown() {
        var text = new StringBuilder("# %s: %s half\n\n".formatted(run.contender(), run.half()));
        text.append("Run %s, version %s, code %s. Generated from the results file beside it; do not edit.\n\n"
                .formatted(run.at(), run.version(), run.commit()));
        text.append("%d meetings, %d passages and %d tickets make %d yes/no questions. %d should be yes. "
                .formatted(
                        meetings.size(),
                        set.passages().size(),
                        set.tickets().size(),
                        pairs.size(),
                        count(pairs, Pair::discussed)));
        text.append("Brackets hold 95% intervals.\n");
        text.append("\n## Right and complete\n\n").append(rightAndComplete());
        text.append("\n## Honest confidence\n\n")
                .append(
                        run.calibrated()
                                ? calibration()
                                : "Not judged: a "
                                        + "baseline's scores are only three levels (no, maybe, sure), not probabilities.\n");
        text.append("\n## Harm\n\n").append(harm());
        text.append("\n## Where it goes wrong\n\n").append(byKind());
        text.append("\n## Cost and time\n\n").append(costAndTime());
        return text.toString();
    }

    private String rightAndComplete() {
        return "| | Automatic, 90% and up | Mentions, 50% and up |\n|---|---|---|\n"
                + row("Precision: of those it named, how many were right", pairs, true)
                + row("Recall: of those discussed, how many it named", pairs, false)
                + row("\"Not listed\": precision", unlisted, true)
                + row("\"Not listed\": recall", unlisted, false);
    }

    private String row(String label, List<Pair> of, boolean precision) {
        return "| %s | %s | %s |\n".formatted(label, cell(of, precision, AUTOMATIC), cell(of, precision, FLOOR));
    }

    private String cell(List<Pair> of, boolean precision, double threshold) {
        Predicate<Pair> named = p -> p.score() >= threshold;
        return precision
                ? share(of.stream().filter(named).toList(), Pair::discussed)
                : share(of.stream().filter(Pair::discussed).toList(), named);
    }

    private String calibration() {
        var text = new StringBuilder("| It said | Average said | Really were discussed | |\n|---|---|---|---|\n");
        for (var i = 0; i + 1 < BANDS.length; i++) {
            var band = band(BANDS[i], BANDS[i + 1]);
            var said = band.stream().mapToDouble(Pair::score).average().orElse(0);
            text.append("| %s–%s | %s | %s | %s |\n"
                    .formatted(
                            percent(BANDS[i]),
                            percent(BANDS[i + 1]),
                            band.isEmpty() ? "–" : percent(said),
                            share(band, Pair::discussed),
                            band.size() < ENOUGH_TO_READ ? "too few to read" : ""));
        }
        var near90 = band(0.85, 0.95).size();
        return text
                + (near90 >= ENOUGH_TO_JUDGE
                                ? "\nEnough answers fell between 85%% and 95%% (%d) to judge whether \"90%%\" means 90%%.\n"
                                : "\n**\"90%%\" means 90%%: not proven.** Only %d answers fell between 85%% and 95%%, and it takes %d.\n")
                        .formatted(near90, ENOUGH_TO_JUDGE);
    }

    private List<Pair> band(double low, double high) {
        return pairs.stream()
                .filter(p -> p.score() >= low && (p.score() < high || high == 1))
                .toList();
    }

    /**
     * Counted the way production posts: one comment per ticket per meeting, quoting the passage that
     * scored highest. It is wrong if that passage does not discuss the ticket.
     */
    private String harm() {
        var best = new LinkedHashMap<String, Pair>();
        for (var pair : pairs) {
            best.merge(pair.passage().meeting() + " " + pair.ticket(), pair, (a, b) -> b.score() > a.score() ? b : a);
        }
        var posted = best.values().stream().filter(p -> p.score() >= AUTOMATIC).toList();
        var wrong = posted.stream().filter(p -> !p.discussed()).toList();
        var rate = Interval.ofRate(meetings.stream()
                .map(meeting -> count(wrong, p -> p.passage().meeting().equals(meeting)))
                .toList());
        var passages = (double) set.passages().size() / meetings.size();
        var text = new StringBuilder(
                "Of %d comments posted automatically, %d were wrong.\n\n".formatted(posted.size(), wrong.size()));
        text.append(
                "Every ticket is another chance to be wrong in every passage. Wrong comments per 100 meetings:\n\n");
        text.append("| Tickets | Meetings like these, %.0f passages | An hour, %d passages |\n|---|---|---|\n"
                .formatted(passages, PASSAGES_IN_AN_HOUR));
        for (var tickets : TICKET_COUNTS) {
            text.append("| %d |".formatted(tickets));
            for (var length : new double[] {passages, PASSAGES_IN_AN_HOUR}) {
                var scale = 100.0 * tickets / set.tickets().size() * length / passages;
                text.append(" %.0f (%.0f–%.0f) |"
                        .formatted(scale * wrong.size() / meetings.size(), scale * rate.low(), scale * rate.high()));
            }
            text.append("\n");
        }
        return text
                + "\nOnly the row nearest %d tickets was measured, on short meetings. The rest is multiplication, and\n"
                        .formatted(set.tickets().size())
                + "assumes that more tickets and more talk are as easy to confuse as these.\n";
    }

    private String byKind() {
        var text = new StringBuilder("| Kind of passage | Passages | Discussed | Found at 90% | Found at 50% ");
        text.append("| Wrong at 90% | Wrong at 50% |\n|---|---|---|---|---|---|---|\n");
        pairs.stream()
                .collect(Collectors.groupingBy(p -> key.of(p.passage().id()).kind(), TreeMap::new, Collectors.toList()))
                .forEach((kind, of) -> text.append("| %s | %d | %d | %d | %d | %d | %d |\n"
                        .formatted(
                                kind,
                                of.size() / set.tickets().size(),
                                count(of, Pair::discussed),
                                count(of, p -> p.discussed() && p.score() >= AUTOMATIC),
                                count(of, p -> p.discussed() && p.score() >= FLOOR),
                                count(of, p -> !p.discussed() && p.score() >= AUTOMATIC),
                                count(of, p -> !p.discussed() && p.score() >= FLOOR))));
        return text.toString();
    }

    private String costAndTime() {
        var seconds = run.answers().stream().map(Run.Answer::seconds).sorted().toList();
        return "- $%.4f per meeting, $%.2f in all.\n"
                        .formatted(total(Run.Answer::costInUsd) / meetings.size(), total(Run.Answer::costInUsd))
                + "- %.2f s per meeting, one passage after another. Half the passages took under %.3f s, and 95%% under %.3f s.\n"
                        .formatted(
                                total(Run.Answer::seconds) / meetings.size(),
                                seconds.get(seconds.size() / 2),
                                seconds.get((int) Math.ceil(seconds.size() * 0.95) - 1));
    }

    /** For example "80% (62–91%), 24 of 30". */
    private static String share(List<Pair> of, Predicate<Pair> hit) {
        if (of.isEmpty()) {
            return "none to judge";
        }
        var interval = Interval.ofShare(
                of.stream().collect(Collectors.groupingBy(p -> p.passage().meeting())).values().stream()
                        .map(mine -> new Tally(count(mine, hit), mine.size()))
                        .toList());
        var hits = count(of, hit);
        return "%s (%.0f–%s), %d of %d"
                .formatted(
                        percent((double) hits / of.size()),
                        interval.low() * 100,
                        percent(interval.high()),
                        hits,
                        of.size());
    }

    private double total(ToDoubleFunction<Run.Answer> of) {
        return run.answers().stream().mapToDouble(of).sum();
    }

    private static int count(List<Pair> of, Predicate<Pair> hit) {
        return (int) of.stream().filter(hit).count();
    }

    private static String percent(double share) {
        return "%.0f%%".formatted(share * 100);
    }
}
