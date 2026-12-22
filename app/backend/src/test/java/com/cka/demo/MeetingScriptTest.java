package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("The demo's meeting script agrees with its synthetic issues (T22)")
class MeetingScriptTest {

    private static final int NO_SUCH_TICKET = 61;

    private record Issue(int number, String title, String body, List<String> labels, String state) {}

    /** A row of the script's table: a quoted line, and the tickets it should reach. */
    private record Row(String quote, String tickets) {}

    @Test
    @DisplayName("There are 40 complete issues, numbered 1 to 40 in file order, with different titles")
    void theIssuesCanBeSeeded() throws IOException {
        var issues = issues();

        assertThat(issues)
                .extracting(Issue::number)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 40).boxed().toList());
        assertThat(issues).extracting(Issue::title).doesNotHaveDuplicates();
        assertThat(issues).extracting(Issue::state).containsOnly("open", "closed");
        assertThat(issues).allSatisfy(issue -> {
            assertThat(issue.title()).isNotBlank();
            assertThat(issue.body()).isNotBlank();
            assertThat(issue.labels()).isNotEmpty();
        });
    }

    @Test
    @DisplayName("Every number spoken is two digits and an open issue, except the one meant not to exist")
    void everySpokenNumberIsAnOpenIssue() throws IOException {
        var spoken = find("\\d+", dialogue())
                .map(MatchResult::group)
                .map(Integer::valueOf)
                .toList();
        var open = issues().stream()
                .filter(issue -> issue.state().equals("open") && issue.number() >= 10)
                .map(Issue::number)
                .toList();

        assertThat(issues()).extracting(Issue::number).doesNotContain(NO_SUCH_TICKET);
        assertThat(spoken).contains(NO_SUCH_TICKET);
        assertThat(spoken)
                .filteredOn(number -> number != NO_SUCH_TICKET)
                .isNotEmpty()
                .isSubsetOf(open);
    }

    @Test
    @DisplayName("A name spoken straight after a number comes from that issue's title")
    void everySpokenNameIsThatIssues() throws IOException {
        var titles = titles();
        var named = find("(\\d+), (?:the )?([a-z ]+)[,.]", dialogue()).toList();

        assertThat(named)
                .hasSize(5)
                .allSatisfy(match ->
                        assertThat(titles.get(Integer.valueOf(match.group(1)))).containsIgnoringCase(match.group(2)));
    }

    @Test
    @DisplayName("Every table row quotes the dialogue exactly and gives each ticket its real title")
    void theTableMatchesTheDialogueAndTheIssues() throws IOException {
        var titles = titles();
        var dialogue = dialogue();

        assertThat(rows()).hasSize(12).allSatisfy(row -> {
            assertThat(dialogue).containsOnlyOnce(row.quote());
            if (!row.tickets().equals("none")) {
                assertThat(row.tickets().split("<br>")).allSatisfy(ticket -> {
                    var parts = ticket.split("\\*\\* ", 2);
                    assertThat(parts[1]).isEqualTo(titles.get(Integer.valueOf(parts[0].substring(2))));
                });
            }
        });
    }

    @Test
    @DisplayName("Every number spoken is in the table, on the row for that ticket")
    void everySpokenNumberHasARow() throws IOException {
        var spoken = find("\\d+", dialogue()).map(MatchResult::group).toList();
        var quoted = rows().stream()
                .flatMap(row -> find("\\d+", row.quote())
                        .map(MatchResult::group)
                        .peek(number -> assertThat(row.tickets())
                                .contains(number.equals("" + NO_SUCH_TICKET) ? "none" : "**" + number + "**")))
                .toList();

        assertThat(quoted).containsExactlyInAnyOrderElementsOf(spoken);
    }

    @Test
    @DisplayName("Two tickets are asked to be closed: 37, and 28 by mistake, each in one sentence with the phrase")
    void twoClosesAreAskedFor() throws IOException {
        assertThat(find("For the rubber duck, please close (\\d+)\\.", dialogue())
                        .map(match -> match.group(1)))
                .containsExactly("37", "28");
    }

    private static List<Issue> issues() throws IOException {
        try (var json = MeetingScriptTest.class.getResourceAsStream("/demo/issues.json")) {
            return List.of(JsonMapper.shared().readValue(json, Issue[].class));
        }
    }

    private static Map<Integer, String> titles() throws IOException {
        return issues().stream().collect(Collectors.toMap(Issue::number, Issue::title));
    }

    /** What is said, without speaker labels, headings and line wrapping. */
    private static String dialogue() throws IOException {
        var section = script().split("## The script\n")[1].split("\n---\n")[0];
        return Arrays.stream(section.split("\n\n"))
                .filter(paragraph -> paragraph.startsWith("**"))
                .map(paragraph ->
                        paragraph.replaceFirst("\\*\\*[A-Z]+:\\*\\* ", "").replace('\n', ' '))
                .collect(Collectors.joining("\n"));
    }

    private static List<Row> rows() throws IOException {
        var table = script().split("## What each line should do\n")[1].split("\n## ")[0];
        return find("(?m)^\\| \"(.+?)\" \\| (.+?) \\|", table)
                .map(match -> new Row(match.group(1), match.group(2)))
                .toList();
    }

    private static String script() throws IOException {
        var file = Path.of("../../docs/prd/meeting-script.md");
        assumeTrue(Files.exists(file), "the backend container does not mount docs/");
        return Files.readString(file);
    }

    private static Stream<MatchResult> find(String regex, String text) {
        return Pattern.compile(regex).matcher(text).results();
    }
}
