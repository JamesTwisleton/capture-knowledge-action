package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.cka.core.WorkItem;
import com.cka.evals.EvalSet.Passage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Failure messages name passages and never answers, because CI logs are read before the blind check.
 * The two tests that need the answers are skipped where they are not available, which includes CI.
 */
@DisplayName("The eval set")
class EvalSetTest {

    private final EvalSet tuning = EvalSet.load(EvalSet.TUNING);
    private final EvalSet heldOut = EvalSet.load(EvalSet.HELD_OUT);

    @TempDir
    Path folder;

    @Test
    @DisplayName("The halves share no ticket, no passage and no speaker")
    void nothingLeaksBetweenTheHalves() {
        assertThat(titles(tuning)).doesNotContainAnyElementsOf(titles(heldOut));
        assertThat(texts(tuning)).doesNotContainAnyElementsOf(texts(heldOut));
        assertThat(speakers(tuning)).isNotEmpty().doesNotContainAnyElementsOf(speakers(heldOut));
    }

    @Test
    @DisplayName("The held-out half has at least 300 tickets, each with its own number")
    void enoughTickets() {
        assertThat(heldOut.tickets()).hasSizeGreaterThanOrEqualTo(300);
        assertThat(heldOut.ticketIds()).hasSameSizeAs(heldOut.tickets());
    }

    @Test
    @DisplayName("A ticket without a description has none, as from GitHub, and not an empty one")
    void missingDescriptions() {
        assertThat(heldOut.tickets())
                .extracting(WorkItem::description)
                .containsNull()
                .doesNotContain("");
    }

    @Test
    @DisplayName("No passage is longer than the thousand characters production sends at once")
    void passagesAreProductionSized() {
        assertThat(both()).allMatch(p -> p.text().length() <= 1000);
    }

    @Test
    @DisplayName("Every passage has an answer that names only listed tickets, and every answer a passage")
    void theKeyIsComplete() throws IOException {
        assumeTrue(Key.available(), "the answers are not in the repository until the blind check is done");
        var key = Key.load();

        assertThat(both().map(Passage::id))
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(key.entries().keySet());
        for (var set : List.of(tuning, heldOut)) {
            var allowed = Stream.concat(set.ticketIds().stream(), Stream.of(Key.UNLISTED))
                    .collect(Collectors.toSet());
            assertThat(set.passages().stream()
                            .map(Passage::id)
                            .filter(id -> !allowed.containsAll(key.of(id).answer())
                                    || !set.ticketIds().containsAll(key.of(id).tempting())
                                    || key.of(id).tempting().stream()
                                            .anyMatch(key.of(id).answer()::contains)))
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("Both halves have every kind of passage")
    void everyKindIsInBothHalves() throws IOException {
        assumeTrue(Key.available(), "the answers are not in the repository until the blind check is done");
        var key = Key.load();

        assertThat(kinds(tuning, key)).isEqualTo(kinds(heldOut, key)).hasSize(11);
    }

    @Test
    @DisplayName("Answers that were changed after their fingerprint was committed are refused")
    void changedAnswers() throws IOException {
        var answers = Files.writeString(folder.resolve("key.tsv"), "abc");
        // The published SHA-256 of "abc" (FIPS 180-2).
        var published = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\n";
        var fingerprint = Files.writeString(folder.resolve("answers.sha256"), published);
        assertThat(Key.load(answers, fingerprint).entries()).isEmpty();
        Files.writeString(answers, "abd");
        assertThatThrownBy(() -> Key.load(answers, fingerprint)).hasMessageContaining("not the file");
    }

    @Test
    @DisplayName("Answers are forgiving about spaces and capitals, and strict about everything else")
    void answers() {
        var ids = Set.of("12", "340");

        assertThat(Key.answer(" 340 ,12, Unlisted", ids)).containsExactlyInAnyOrder("12", "340", "unlisted");
        assertThat(Key.answer(" None ", ids)).isEmpty();
        for (var wrong : List.of("13", "12 340", "none, 12", "", "12,", ",")) {
            assertThatThrownBy(() -> Key.answer(wrong, ids)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private Stream<Passage> both() {
        return Stream.of(tuning, heldOut).flatMap(set -> set.passages().stream());
    }

    private static Set<String> titles(EvalSet set) {
        return set.tickets().stream().map(WorkItem::title).collect(Collectors.toSet());
    }

    private static Set<String> texts(EvalSet set) {
        return set.passages().stream().map(Passage::text).collect(Collectors.toSet());
    }

    private static Set<String> speakers(EvalSet set) {
        return set.passages().stream()
                .flatMap(p -> p.text().lines())
                .map(line -> line.split(":")[0])
                .collect(Collectors.toSet());
    }

    private static Set<String> kinds(EvalSet set, Key key) {
        return set.passages().stream().map(p -> key.of(p.id()).kind()).collect(Collectors.toSet());
    }
}
