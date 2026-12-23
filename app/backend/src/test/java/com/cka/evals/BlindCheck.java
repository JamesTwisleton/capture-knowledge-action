package com.cka.evals;

import com.cka.core.WorkItem;
import com.cka.evals.EvalSet.Passage;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Writes a sheet of passages without their answers, and compares a completed one with the key.
 *
 * @param size how many passages; 60 take about 50 minutes
 */
record BlindCheck(EvalSet set, Key key, int size) {

    static final int DEFAULT_SIZE = 60;

    /** Fixed before anybody saw what it draws. */
    private static final long SEED = 20261222;

    /** Drawn from every kind first, because a plain draw could miss the rare ones entirely. */
    private static final int OF_EACH_KIND = 4;

    /** Nobody can hold 300 tickets in mind, so each passage comes with this many to choose from. */
    static final int CHOICES = 8;

    private static final Pattern TITLE = Pattern.compile("# Blind check: (\\d+) passages");
    private static final String ANSWER = "Answer:";

    /** One passage on the sheet, and the tickets offered with it. */
    record Item(Passage passage, List<WorkItem> choices) {}

    List<Item> draw() {
        var random = new Random(SEED);
        var rest = new ArrayList<>(set.passages());
        Collections.shuffle(rest, random);
        var byKind = rest.stream().collect(Collectors.groupingBy(this::kind, TreeMap::new, Collectors.toList()));
        var drawn = new ArrayList<Passage>();
        byKind.values().forEach(of -> drawn.addAll(of.subList(0, Math.min(OF_EACH_KIND, of.size()))));
        rest.removeAll(drawn);
        drawn.addAll(rest.subList(0, Math.clamp(size - drawn.size(), 0, rest.size())));
        Collections.shuffle(drawn, random); // or the order would give the kinds away
        return drawn.stream()
                .map(passage -> new Item(passage, choices(passage)))
                .toList();
    }

    /**
     * What the key says, what might tempt, then the titles nearest the passage's words, because eight
     * at random would make the answer obvious. In list order, so a ticket's place tells nothing.
     */
    private List<WorkItem> choices(Passage passage) {
        var shares = TitleWords.shares(passage.text(), set.tickets());
        var others = set.tickets().stream()
                .map(WorkItem::id)
                .sorted(Comparator.comparing(shares::get).reversed())
                .toList();
        var offered = new LinkedHashSet<>(draft(passage));
        offered.addAll(key.of(passage.id()).tempting());
        offered.addAll(others);
        offered.remove(Key.UNLISTED);
        var kept = offered.stream().limit(CHOICES).collect(Collectors.toSet());
        return set.tickets().stream().filter(t -> kept.contains(t.id())).toList();
    }

    String sheet() {
        var drawn = draw();
        var text = new StringBuilder("# Blind check: %d passages\n\n".formatted(drawn.size()));
        text.append("""
                Read `../LABELLING.md` first. It takes three minutes and has the rules for close calls.
                Each passage comes with eight tickets, whether or not it discusses any of them. After each
                "Answer:", on the same line, write what the passage discusses:

                - ticket numbers, separated by commas: `12, 340`
                - `unlisted`, for a ticket that exists but is not one of the eight
                - `none`

                Do not look for the answers or ask a model. If you are torn, choose, and move on.
                Commit this file before you compare it.
                """);
        var number = 1;
        for (var item : drawn) {
            var wrapped = item.passage().text().replaceAll("(?m)(.{1,95})(?: |$)\\R?", "$1\n");
            text.append("\n## %d\n\n%s\n".formatted(number++, wrapped));
            item.choices().forEach(t -> text.append("- %s: %s\n".formatted(t.id(), t.title())));
            text.append("\n%s \n".formatted(ANSWER));
        }
        return text.toString();
    }

    /** The size a sheet was written with, which decides what its numbers mean. */
    static int sizeOf(String sheet) {
        var title = TITLE.matcher(sheet.lines().findFirst().orElse(""));
        if (!title.matches()) {
            throw new IllegalArgumentException("The first line should be \"# Blind check: 60 passages\"");
        }
        return Integer.parseInt(title.group(1));
    }

    /** Refuses anything it would have to guess at: a person's hour of work must not be misread. */
    Map<Item, Set<String>> read(String sheet) {
        // The draw depends on the passages and the key. If either changed, answers would shift silently.
        var now = withoutAnswers(sheet);
        var drawn = withoutAnswers(sheet());
        if (!now.equals(drawn)) {
            var same = 0;
            while (same < Math.min(now.size(), drawn.size()) && now.get(same).equals(drawn.get(same))) {
                same++;
            }
            throw new IllegalArgumentException("Something other than the answers has changed since the sheet was"
                    + " written: either its text, or the passages, tickets or key it was drawn from. The first"
                    + " difference is at: " + (same < now.size() ? now.get(same) : "the end"));
        }
        var written = lines(sheet).filter(line -> line.startsWith(ANSWER)).toList();
        var answers = new LinkedHashMap<Item, Set<String>>();
        var problems = new ArrayList<String>();
        var blank = new ArrayList<Integer>();
        for (var item : draw()) {
            var number = answers.size() + problems.size() + blank.size() + 1;
            var answer = written.get(number - 1).substring(ANSWER.length());
            if (answer.isBlank()) {
                blank.add(number);
                continue;
            }
            try {
                answers.put(item, Key.answer(answer, set.ticketIds()));
            } catch (IllegalArgumentException e) {
                problems.add(number + ": " + e.getMessage());
            }
        }
        if (!blank.isEmpty()) {
            problems.add("%d of %d have no answer yet. The first is %d"
                    .formatted(blank.size(), written.size(), blank.getFirst()));
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("The sheet is not finished:\n" + String.join("\n", problems));
        }
        return answers;
    }

    private static List<String> withoutAnswers(String sheet) {
        return lines(sheet).map(line -> line.startsWith(ANSWER) ? ANSWER : line).toList();
    }

    private static Stream<String> lines(String sheet) {
        return sheet.lines().map(String::strip).filter(line -> !line.isEmpty());
    }

    /**
     * Rare kinds are over-represented on the sheet. The second column undoes that: a passage counts
     * for as many as its kind has in the whole half for each one of that kind on the sheet.
     */
    String agreement(Map<Item, Set<String>> theirs) {
        var onSheet = countKinds(theirs.keySet().stream().map(Item::passage).toList());
        var inHalf = countKinds(set.passages());
        var weights = new LinkedHashMap<Item, Double>();
        theirs.keySet().forEach(item -> {
            var kind = kind(item.passage());
            weights.put(item, (double) inHalf.get(kind) / onSheet.get(kind));
        });
        var even = theirs.keySet().stream().collect(Collectors.toMap(item -> item, item -> 1.0));
        var different = theirs.keySet().stream()
                .filter(item -> !theirs.get(item).equals(draft(item.passage())))
                .toList();

        var text = new StringBuilder("# Agreement with the drafted answers\n\n");
        text.append("%d passages compared, %d answered differently.\n\n".formatted(theirs.size(), different.size()));
        text.append("| | On this sheet | Estimated for the whole half |\n|---|---|---|\n");
        text.append("| Same answer (95%% interval) | %s | %s |\n".formatted(same(theirs, even), same(theirs, weights)));
        text.append("| Cohen's kappa | %.2f | %.2f |\n\n".formatted(kappa(theirs, even), kappa(theirs, weights)));
        text.append("""
                Rare, hard kinds are over-represented on the sheet, so the second column is the one to quote.
                "Same answer" means exactly the same tickets. Kappa is 1 for perfect agreement and 0 for what
                chance alone would give, over every passage and ticket offered with it. A disagreement is not
                yet a mistake in the draft: settle each one below. The drafted answer was always among the eight
                tickets offered, so missing one was less likely than with the whole list: read it as generous.
                """);
        for (var item : different) {
            var passage = item.passage();
            text.append("\n## %s\n\n%s\n\n- Theirs: %s\n- Draft: %s (%s)\n- Settled: \n"
                    .formatted(
                            passage.id(),
                            passage.text(),
                            Key.written(theirs.get(item)),
                            Key.written(draft(passage)),
                            key.of(passage.id()).reason()));
        }
        return text.toString();
    }

    private String same(Map<Item, Set<String>> theirs, Map<Item, Double> weights) {
        var all = weights.values().stream().mapToDouble(w -> w).sum();
        var squares = weights.values().stream().mapToDouble(w -> w * w).sum();
        var agreed = theirs.keySet().stream()
                .filter(item -> theirs.get(item).equals(draft(item.passage())))
                .mapToDouble(weights::get)
                .sum();
        // Unequal weights waste some of the sample; all² / squares is what it is still worth (Kish).
        var interval = Interval.wilson(agreed / all, all * all / squares, Interval.Z);
        return "%.0f%% (%.0f–%.0f%%)".formatted(agreed / all * 100, interval.low() * 100, interval.high() * 100);
    }

    /** Agreement beyond chance. Each passage asks a yes/no question per ticket offered, and "unlisted". */
    double kappa(Map<Item, Set<String>> theirs, Map<Item, Double> weights) {
        double all = 0;
        double agreed = 0;
        double theirYes = 0;
        double draftYes = 0;
        for (var item : theirs.keySet()) {
            var questions = item.choices().stream().map(WorkItem::id).collect(Collectors.toSet());
            questions.addAll(theirs.get(item));
            questions.add(Key.UNLISTED);
            for (var question : questions) {
                var a = theirs.get(item).contains(question);
                var b = draft(item.passage()).contains(question);
                var weight = weights.get(item);
                all += weight;
                agreed += a == b ? weight : 0;
                theirYes += a ? weight : 0;
                draftYes += b ? weight : 0;
            }
        }
        var chance = (theirYes * draftYes + (all - theirYes) * (all - draftYes)) / (all * all);
        return (agreed / all - chance) / (1 - chance);
    }

    private Map<String, Long> countKinds(Collection<Passage> passages) {
        return passages.stream().collect(Collectors.groupingBy(this::kind, Collectors.counting()));
    }

    private Set<String> draft(Passage passage) {
        return key.of(passage.id()).answer();
    }

    private String kind(Passage passage) {
        return key.of(passage.id()).kind();
    }
}
