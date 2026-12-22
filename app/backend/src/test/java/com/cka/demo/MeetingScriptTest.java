package com.cka.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.cka.demo.MeetingScript.GitHubIssue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The meeting script gets its ticket numbers from GitHub (T22)")
class MeetingScriptTest {

    private static final List<SeedIssue> SEEDS = List.of(
            new SeedIssue("ladder", "Ladder is too short", "", List.of(), "open"),
            new SeedIssue("drill", "Drill is too loud", "", List.of(), "open"));

    @Test
    @DisplayName("Each key becomes the number of the issue with that title")
    void eachKeyBecomesANumber() {
        var onGitHub = List.of(
                new GitHubIssue(31, "Drill is too loud"),
                new GitHubIssue(30, "Something else"),
                new GitHubIssue(12, "Ladder is too short"));

        assertThat(MeetingScript.fill("Take {{drill}}, then {{ladder}}. {{drill}}!", SEEDS, onGitHub))
                .isEqualTo("Take 31, then 12. 31!");
    }

    @Test
    @DisplayName("The ticket that does not exist gets a number well past the newest issue")
    void theMissingTicketIsPastTheNewestIssue() {
        var onGitHub = List.of(new GitHubIssue(12, "Ladder is too short"), new GitHubIssue(40, "Something else"));

        assertThat(MeetingScript.fill("{{no-such-ticket}}", SEEDS, onGitHub)).isEqualTo("90");
    }

    @Test
    @DisplayName("Refuses a key that is not seeded, an issue missing or duplicated on GitHub, and a number below 10")
    void refusesToGuess() {
        var ladder = new GitHubIssue(12, "Ladder is too short");

        assertRefused("{{Hammer}}", List.of(ladder), "Hammer");
        assertRefused("{{drill}}", List.of(ladder), "found []");
        assertRefused("{{ladder}}", List.of(ladder, new GitHubIssue(13, "Ladder is too short")), "found [12, 13]");
        assertRefused("{{ladder}}", List.of(new GitHubIssue(9, "Ladder is too short")), "at least 10");
    }

    @Test
    @DisplayName("Seed keys and titles are unique, and every state is one GitHub has")
    void seedsAreUsable() throws IOException {
        var seeds = SeedIssue.all();

        assertThat(seeds).extracting(SeedIssue::key).doesNotHaveDuplicates().doesNotContain("no-such-ticket");
        assertThat(seeds).extracting(SeedIssue::title).doesNotHaveDuplicates();
        assertThat(seeds).extracting(SeedIssue::state).containsOnly("open", "closed");
        assertThat(seeds).allSatisfy(seed -> assertThat(seed).hasNoNullFieldsOrProperties());
    }

    @Test
    @DisplayName("The committed script can be filled from an empty repository, and asks to close exactly two tickets")
    void theCommittedScriptCanBeFilled() throws IOException {
        var script = Path.of("../../docs/prd/meeting-script.md");
        assumeTrue(Files.exists(script), "the backend container does not mount docs/");
        var seeds = SeedIssue.all();
        var created = new ArrayList<GitHubIssue>();
        IntStream.range(0, seeds.size())
                .forEach(i -> created.add(new GitHubIssue(i + 1, seeds.get(i).title())));

        var filled = MeetingScript.fill(Files.readString(script), seeds, created);

        assertThat(filled).doesNotContain("{{");
        assertThat(filled.lines().filter(line -> line.matches("\\*\\*[A-Z]+:.*rubber duck, please close \\d+\\..*")))
                .hasSize(2);
    }

    private static void assertRefused(String script, List<GitHubIssue> onGitHub, String reason) {
        assertThatThrownBy(() -> MeetingScript.fill(script, SEEDS, onGitHub))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(reason);
    }
}
