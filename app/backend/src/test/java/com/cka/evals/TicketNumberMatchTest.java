package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.core.WorkItem;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The ticket-number match")
class TicketNumberMatchTest {

    private static final List<WorkItem> TICKETS = Stream.of("7", "14", "20", "87", "107", "214")
            .map(id -> SmallSet.ticket(id, "Anything"))
            .toList();

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Ticket 214, please",
                "#214 is done",
                "What about ticket two hundred and fourteen?",
                "Issue two hundred fourteen",
                "Number two-fourteen",
                "Card two one four",
                "The two fourteen ticket"
            })
    @DisplayName("Is certain when a number is called a ticket, however it is said")
    void namedNumbersAreCertain(String said) {
        assertThat(claimed(said)).containsExactly("214 1.0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"One oh seven", "107", "a hundred, no, one hundred and seven", "We sold 107 tickets"})
    @DisplayName("Is unsure when a number could be anything")
    void bareNumbersGoToAPerson(String said) {
        assertThat(claimed(said)).containsExactly("107 0.5");
    }

    @ParameterizedTest
    @ValueSource(strings = {"the 2.14 train", "2140 people", "the 7:20", "eighty-eight", "someone to attend"})
    @DisplayName("Does not find a ticket inside another number or word")
    void partsOfNumbersDoNotCount(String said) {
        assertThat(claimed(said)).isEmpty();
    }

    @Test
    @DisplayName("Notices a ticket number that is not in the list")
    void unlistedNumbers() {
        assertThat(new TicketNumberMatch().score("Ticket 999?", TICKETS).unlisted())
                .isEqualTo(1);
        assertThat(new TicketNumberMatch().score("999 people", TICKETS).unlisted())
                .isZero();
    }

    private static List<String> claimed(String said) {
        return new TicketNumberMatch()
                .score(said, TICKETS).tickets().entrySet().stream()
                        .filter(e -> e.getValue() > 0)
                        .map(e -> e.getKey() + " " + e.getValue())
                        .toList();
    }
}
