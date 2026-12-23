package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.cka.core.WorkItem;
import com.cka.evals.BlindCheck.Item;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The blind check")
class BlindCheckTest {

    private final BlindCheck small = new BlindCheck(SmallSet.SET, SmallSet.KEY, 60);

    @Test
    @DisplayName("Draws the size asked for, at least four of every kind, and the same ones every time")
    void draw() {
        for (var size : List.of(20, 30)) {
            var check = SmallSet.larger(size, i -> Set.of());

            assertThat(check.draw()).hasSize(size).doesNotHaveDuplicates().isEqualTo(check.draw());
            assertThat(kinds(check).stream().collect(Collectors.groupingBy(k -> k, Collectors.counting())))
                    .hasSize(4)
                    .allSatisfy((kind, count) -> assertThat(count).isGreaterThanOrEqualTo(4));
        }
    }

    @Test
    @DisplayName("Does not print the passages kind by kind, which would give the kinds away")
    void theOrderIsMixed() {
        var kinds = kinds(SmallSet.larger(20, i -> Set.of()));
        var changes = IntStream.range(1, kinds.size())
                .filter(i -> !kinds.get(i).equals(kinds.get(i - 1)))
                .count();

        assertThat(changes).isGreaterThan(8); // kind by kind there would be 3, or a few more
    }

    @Test
    @DisplayName("The sheet is the same whichever of the tickets it offers is the answer")
    void theSheetIsBlind() {
        // Eight tickets are always offered. Swapping the answer among them must change nothing.
        var tickets = SmallSet.SET.tickets();
        var sheets = List.of(Set.of("1"), Set.of("2"), Set.of("1", "2"), Set.of("unlisted"), Set.<String>of()).stream()
                .map(answer -> {
                    var key = new HashMap<String, Key.Entry>();
                    SmallSet.KEY
                            .entries()
                            .forEach((id, e) -> key.put(id, new Key.Entry(answer, e.kind(), Set.of(), e.reason())));
                    return new BlindCheck(new EvalSet("held-out", tickets, SmallSet.SET.passages()), new Key(key), 60)
                            .sheet();
                })
                .collect(Collectors.toSet());

        assertThat(sheets).hasSize(1);
        assertThat(sheets.iterator().next())
                .contains("Text of a.1", "- 2: Broken chairs")
                .doesNotContain("secret", "common", "rare", "## a.1");
    }

    @Test
    @DisplayName("Offers eight tickets with every passage, the right ones among them, in list order")
    void choices() {
        var check = SmallSet.larger(30, i -> i % 3 == 0 ? Set.of() : Set.of("" + (i % 19 + 1), "20"));

        assertThat(check.draw()).allSatisfy(item -> {
            var offered =
                    item.choices().stream().map(t -> Integer.valueOf(t.id())).toList();
            var answer = check.key().of(item.passage().id()).answer();
            assertThat(offered)
                    .hasSize(8)
                    .isSorted()
                    .containsAll(answer.stream().map(Integer::valueOf).toList());
        });
    }

    @Test
    @DisplayName("Offers the tempting tickets and the titles nearest to the talk, or the answer would stand out")
    void choicesAreHard() {
        var tickets = new ArrayList<WorkItem>();
        for (var id = 1; id <= 10; id++) {
            tickets.add(SmallSet.ticket("" + id, "Window"));
        }
        tickets.add(SmallSet.ticket("11", "Lamp"));
        tickets.add(SmallSet.ticket("12", "Text"));
        var key = new Key(Map.of("a.1", new Key.Entry(Set.of(), "any", Set.of("11"), "")));
        var set = new EvalSet("held-out", tickets, SmallSet.SET.passages().subList(0, 1));
        assertThat(new BlindCheck(set, key, 60).draw().getFirst().choices())
                .extracting(WorkItem::id)
                .contains("11", "12");
    }

    @Test
    @DisplayName("Reads back a completed sheet, whatever spaces an editor added or took away")
    void roundTrip() {
        var sheet = small.sheet().replace("Answer: ", "  Answer: 2, Unlisted  ").replaceAll("(## \\d+)", "$1  ");

        assertThat(BlindCheck.sizeOf(sheet)).isEqualTo(4);
        assertThat(small.read(sheet))
                .hasSize(4)
                .allSatisfy((item, answer) -> assertThat(answer).containsExactlyInAnyOrder("2", "unlisted"));
    }

    @Test
    @DisplayName("Keeps each answer with its own passage")
    void answersStayWithTheirPassage() {
        var sheet = small.sheet();
        var drawn = small.draw();
        for (var item : drawn) {
            sheet = sheet.replaceFirst("Answer: \n", "Answer: " + Key.written(answer(item)) + "\n");
        }

        assertThat(small.read(sheet))
                .allSatisfy((item, answer) -> assertThat(answer).isEqualTo(answer(item)));
    }

    @Test
    @DisplayName("Refuses a sheet it would have to guess at, and says which passage")
    void unclearSheets() {
        var done = small.sheet().replace("Answer: ", "Answer: none");

        assertRefused(small.sheet(), "4 of 4 have no answer yet. The first is 1");
        assertRefused(
                small.sheet().replaceFirst("Answer: ", "Answer: none").replaceFirst("Answer: \n", "Answer: 3\n"),
                "2: \"3\" is not a listed ticket",
                "2 of 4 have no answer yet. The first is 3");
        assertRefused(done.replaceFirst("Answer: none", "Answer: 3"), "1: \"3\" is not a listed ticket");
        assertRefused(done.replaceFirst("Answer: none", "Answer: 1,"), "1: ");
        assertRefused(done.replaceFirst("Answer: none", "Answer: 1 2"), "1: ");
        assertRefused(done.replaceFirst("Answer: none", "Answer: none, 1"), "1: ");
        for (var changed : List.of(
                done.replaceFirst("Answer: none", ""),
                done.replaceFirst("Answer: none", "Answer: none\nAnswer: 1"),
                done.replaceFirst("## 2", "2"),
                done.replaceFirst("Text of", "Text off"))) {
            assertRefused(changed, "Something other than the answers has changed");
        }
        assertRefused(done.replaceFirst("Text of", "Text off"), "The first difference is at: Text off");
    }

    @Test
    @DisplayName("Refuses a sheet drawn before the key or a passage changed, which would shift its answers")
    void aSheetFromAnotherDraw() {
        var before = SmallSet.larger(20, i -> Set.of());
        var done = before.sheet().replace("Answer: ", "Answer: none");
        assertThat(before.read(done)).hasSize(20);
        var entries = new HashMap<>(before.key().entries());
        entries.put("p39.1", entries.get("p0.1")); // its kind is now another
        var after = new BlindCheck(before.set(), new Key(entries), 20);
        assertThatThrownBy(() -> after.read(done)).hasMessageContaining("has changed");
    }

    @Test
    @DisplayName("Agreement and kappa match a calculation by hand, and only disagreements are listed")
    void agreement() {
        // Everything as the draft has it, but ticket 1 instead of ticket 2 in b.1.
        var theirs = answers(Map.of("b.1", Set.of("1")));
        var even = theirs.keySet().stream().collect(Collectors.toMap(item -> item, item -> 1.0));

        // 12 yes/no questions, 10 the same, 3 yes on each side: chance is (3×3 + 9×9) / 144 = 0.625.
        assertThat(small.kappa(theirs, even)).isCloseTo((10 / 12.0 - 0.625) / 0.375, within(1e-9));
        assertThat(small.agreement(theirs))
                .contains("4 passages compared, 1 answered differently", "| 75% (")
                .contains("## b.1", "Theirs: 1", "Draft: 2 (secret reason)")
                .doesNotContain("## a.1");
    }

    @Test
    @DisplayName("Weights a kind by its share of the half, in the rate, its interval and kappa")
    void weights() {
        // On the sheet: one of the three common passages, answered wrongly, and the rare one, rightly.
        var theirs = answers(Map.of("a.1", Set.of("2")));
        theirs.keySet()
                .removeIf(item -> Set.of("a.2", "b.1").contains(item.passage().id()));

        // Weights 3 and 1. Same answer: 1 of 4. Worth 16 / 10 = 1.6 passages, not 2.
        var report = small.agreement(theirs);
        var interval = Interval.wilson(0.25, 1.6, Interval.Z);
        assertThat(report)
                .contains("| 50% (")
                .contains("| 25%% (%.0f–%.0f%%) |".formatted(interval.low() * 100, interval.high() * 100));
        // Kappa, even: 4 of 6 agree, 2 yes on each side, chance (4 + 16) / 36, so 0.25.
        // Weighted: 6 of 12 agree, 4 yes on each side, chance (16 + 64) / 144, so -0.125.
        assertThat(report).contains("| 0.25 | %.2f |".formatted(-0.125));
    }

    private Map<Item, Set<String>> answers(Map<String, Set<String>> different) {
        var answers = new LinkedHashMap<Item, Set<String>>();
        small.draw()
                .forEach(item ->
                        answers.put(item, different.getOrDefault(item.passage().id(), answer(item))));
        return answers;
    }

    private static Set<String> answer(Item item) {
        return SmallSet.KEY.of(item.passage().id()).answer();
    }

    private static List<String> kinds(BlindCheck check) {
        return check.draw().stream()
                .map(item -> check.key().of(item.passage().id()).kind())
                .toList();
    }

    private void assertRefused(String sheet, String... reasons) {
        assertThatThrownBy(() -> small.read(sheet)).hasMessageContainingAll(reasons);
    }
}
