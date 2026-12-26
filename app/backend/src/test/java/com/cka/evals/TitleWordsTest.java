package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The title-words match")
class TitleWordsTest {

    @Test
    @DisplayName("Counts a word for more the fewer titles it is in")
    void rareWordsWeighMore() {
        var tickets = List.of(
                SmallSet.ticket("1", "Printer jams"),
                SmallSet.ticket("2", "Printer paper"),
                SmallSet.ticket("3", "Printer queue"));

        // "jams" is in one title of three, "printer" in all: ln(1 + 2.5/1.5) = 0.981, ln(1 + 0.5/3.5) = 0.134.
        assertThat(TitleWords.shares("The jam again", tickets).get("1")).isCloseTo(0.981 / 1.114, within(0.001));
        assertThat(TitleWords.shares("My printer", tickets).get("1")).isCloseTo(0.134 / 1.114, within(0.001));
    }

    @Test
    @DisplayName("Is sure from half a title, unsure from a third, and says no below that")
    void levels() {
        var tickets = List.of(SmallSet.ticket("1", "Gate opens slowly"), SmallSet.ticket("2", "Lamp"));

        assertThat(new TitleWords().score("The gate opens", tickets).tickets()).containsEntry("1", 1.0);
        assertThat(new TitleWords().score("The gate", tickets).tickets()).containsEntry("1", 0.5);
        assertThat(new TitleWords().score("The door", tickets).tickets()).containsEntry("1", 0.0);
    }
}
