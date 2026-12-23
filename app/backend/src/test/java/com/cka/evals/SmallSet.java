package com.cka.evals;

import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.evals.EvalSet.Passage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/** Sets small enough to work out every figure by hand. */
final class SmallSet {

    /** Two tickets; meeting a has passages a.1 and a.2, meeting b has b.1 and b.2. */
    static final EvalSet SET = new EvalSet(
            "held-out",
            List.of(ticket("1", "Window cleaning"), ticket("2", "Broken chairs")),
            Stream.of("a.1", "a.2", "b.1", "b.2").map(SmallSet::passage).toList());

    static final Key KEY = new Key(Map.of(
            "a.1", entry(Set.of("1"), "common"),
            "a.2", entry(Set.of(), "common"),
            "b.1", entry(Set.of("2"), "common"),
            "b.2", entry(Set.of("unlisted"), "rare")));

    private SmallSet() {}

    /** 40 passages of four kinds and 20 tickets, where {@code answers} decides what the key says. */
    static BlindCheck larger(int size, Function<Integer, Set<String>> answers) {
        var tickets = new ArrayList<WorkItem>();
        for (var id = 1; id <= 20; id++) {
            tickets.add(ticket("" + id, "Title" + (char) ('a' + id)));
        }
        var passages = new ArrayList<Passage>();
        var key = new LinkedHashMap<String, Key.Entry>();
        for (var i = 0; i < 40; i++) {
            passages.add(passage("p" + i + ".1"));
            var kind = i < 4 ? "zrare" : i < 12 ? "arare" : i < 24 ? "mcommon" : "bcommon";
            key.put("p" + i + ".1", entry(answers.apply(i), kind));
        }
        return new BlindCheck(new EvalSet("held-out", tickets, passages), new Key(key), size);
    }

    static Run run(Contender contender, EvalSet set) {
        try {
            var unfinished = Files.createTempDirectory("evals").resolve("unfinished.jsonl");
            var run = Run.of(contender, set, "abc", unfinished);
            Files.delete(unfinished);
            Files.delete(unfinished.getParent());
            return run;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static WorkItem ticket(String id, String title) {
        return WorkItem.builder()
                .id(id)
                .title(title)
                .type(WorkItemType.TASK)
                .providerTypeName("Issue")
                .build();
    }

    private static Passage passage(String id) {
        return new Passage(id, id.split("\\.")[0], "Text of " + id);
    }

    private static Key.Entry entry(Set<String> answer, String kind) {
        return new Key.Entry(answer, kind, Set.of(), "secret reason");
    }
}
