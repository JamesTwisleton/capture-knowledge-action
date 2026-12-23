package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.cka.core.WorkItem;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("The eval commands")
class EvalsTest {

    @TempDir
    Path folder;

    @Test
    @DisplayName("The held-out half is run once per version, and no result is written over")
    void oneHeldOutRun() throws IOException {
        Files.createFile(Evals.resultsFile(folder, "jev", "model 1/prompt 2", "held-out", false));
        Files.createFile(Evals.resultsFile(folder, "jev", "model 1/prompt 2", "tuning", false));

        assertThatThrownBy(() -> Evals.resultsFile(folder, "jev", "model 1/prompt 2", "held-out", false))
                .hasMessageContaining("one held-out run");
        assertThat(Evals.resultsFile(folder, "jev", "model 1/prompt 3", "held-out", false))
                .doesNotExist();
        assertThatThrownBy(() -> Evals.resultsFile(folder, "jev", "model 1/prompt 2", "tuning", false))
                .hasMessageContaining("Delete it to run again");
    }

    @Test
    @DisplayName("The held-out half is run from committed code")
    void committedCode() throws IOException {
        assertThatThrownBy(() -> Evals.resultsFile(folder, "jev", "1", "held-out", true))
                .hasMessageContaining("Commit your changes first");
        assertThat(Evals.resultsFile(folder, "jev", "1", "tuning", true)).doesNotExist();
    }

    @Test
    @DisplayName("Compares only a committed sheet, and never writes over what a person has written on")
    void theBlindCheck() throws IOException, InterruptedException {
        Evals.git("-C", folder.toString(), "init");
        Evals.sheet(folder, SmallSet.SET, SmallSet.KEY, 60);
        assertThatThrownBy(() -> Evals.sheet(folder, SmallSet.SET, SmallSet.KEY, 60))
                .hasMessageContaining("may have your answers");

        var sheet = folder.resolve("sheet.md");
        Files.writeString(sheet, Files.readString(sheet).replace("Answer: ", "Answer: none"));
        assertThatThrownBy(() -> Evals.compare(folder, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("Commit the sheet first");
        assertThat(folder.resolve("agreement.md")).doesNotExist();

        commit();
        Evals.compare(folder, SmallSet.SET, SmallSet.KEY);
        assertThat(folder.resolve("agreement.md")).content().contains("4 passages compared, 3 answered differently");
        assertThatThrownBy(() -> Evals.compare(folder, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("may have your answers");
    }

    @Test
    @DisplayName("Knows a new, changed or committed file apart, in Git itself")
    void uncommittedFiles() throws IOException, InterruptedException {
        Evals.git("-C", folder.toString(), "init");
        var sheet = Files.writeString(folder.resolve("sheet.md"), "Answer: ");
        assertThat(Evals.hasUncommitted(folder, "sheet.md")).isTrue();
        assertThat(Evals.hasUncommitted(folder, ".", ":!sheet.md")).isFalse();
        commit();
        assertThat(Evals.hasUncommitted(folder, "sheet.md")).isFalse();
        Files.writeString(sheet, "Answer: 1");
        assertThat(Evals.hasUncommitted(folder, "sheet.md")).isTrue();
    }

    @Test
    @DisplayName("Nothing is asked about the held-out half until the blind check is done, and that is said first")
    void theBlindCheckComesFirst() throws IOException, InterruptedException {
        Evals.git("-C", folder.toString(), "init");
        Files.writeString(folder.resolve("code"), "");
        commit();
        Files.writeString(folder.resolve("draft"), "");
        var model = new BreaksOff(99);
        assertThatThrownBy(() -> Evals.run(folder, "model", model, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("The blind check comes first");
        assertThat(model.asked).isEmpty();
        Files.delete(folder.resolve("draft"));

        var tuning = new EvalSet("tuning", SmallSet.SET.tickets(), SmallSet.SET.passages());
        Evals.run(folder, "model", model, tuning, SmallSet.KEY);
        assertThat(model.asked).hasSize(4);
        assertThat(Run.read(results().stream()
                                .filter(it -> it.toString().endsWith(".json"))
                                .findFirst()
                                .orElseThrow())
                        .commit())
                .doesNotContain("dirty");

        Files.writeString(folder.resolve("code"), "changed");
        model.version = "2";
        Evals.run(folder, "model", model, tuning, SmallSet.KEY);
        var second = results().stream()
                .filter(it -> it.toString().endsWith("2.json"))
                .findFirst();
        assertThat(Run.read(second.orElseThrow()).commit()).endsWith("-dirty");
    }

    @Test
    @DisplayName("A run that breaks off is finished by running it again, asking only what was not answered")
    void aBrokenRunGoesOn() throws IOException, InterruptedException {
        Evals.git("-C", folder.toString(), "init");
        Files.createDirectories(folder.resolve("evals/blind-check"));
        Files.writeString(folder.resolve("evals/blind-check/agreement.md"), "");
        Files.writeString(folder.resolve(".gitignore"), "unfinished-*");
        commit();
        assertThatThrownBy(() -> Evals.run(folder, "model", new BreaksOff(2), SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("no connection");
        assertThat(results()).singleElement().asString().endsWith(".jsonl");

        // Neither another version nor a changed ticket may take over those two answers.
        var otherVersion = new BreaksOff(1);
        otherVersion.version = "2";
        var tickets = List.of(SmallSet.ticket("1", "Window cleaning"), SmallSet.ticket("2", "New title"));
        var otherQuestions = new BreaksOff(1);
        assertThatThrownBy(() -> Evals.run(folder, "model", otherVersion, SmallSet.SET, SmallSet.KEY));
        assertThatThrownBy(() -> Evals.run(
                folder,
                "model",
                otherQuestions,
                new EvalSet("held-out", tickets, SmallSet.SET.passages()),
                SmallSet.KEY));
        assertThat(otherVersion.asked).containsExactly("Text of a.1");
        assertThat(otherQuestions.asked).containsExactly("Text of a.1");

        var again = new BreaksOff(99);
        Files.writeString(folder.resolve("code"), "");
        commit();
        assertThatThrownBy(() -> Evals.run(folder, "model", again, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("was started at commit");
        Evals.git("-C", folder.toString(), "checkout", "HEAD~1");
        var unfinished = results().stream()
                .filter(it -> it.toString().contains("-1-"))
                .filter(it -> lines(it).size() == 3)
                .findFirst()
                .orElseThrow();
        var whole = Files.readString(unfinished);
        Files.writeString(unfinished, "{\"passage\":", StandardOpenOption.APPEND);
        assertThatThrownBy(() -> Evals.run(folder, "model", again, SmallSet.SET, SmallSet.KEY))
                .hasMessage("Delete the damaged line {\"passage\": from " + unfinished);
        Files.writeString(unfinished, whole);
        Evals.run(folder, "model", again, SmallSet.SET, SmallSet.KEY);

        assertThat(again.asked).containsExactly("Text of b.1", "Text of b.2");
        assertThat(results())
                .as("the results, the report, and two others unfinished")
                .hasSize(4);
        var file =
                results().stream().filter(it -> it.toString().endsWith(".json")).findFirst();
        assertThat(Run.read(file.orElseThrow()).answers())
                .as("with what the first two cost")
                .extracting(Run.Answer::passage, Run.Answer::costInUsd)
                .containsExactly(tuple("a.1", 0.01), tuple("a.2", 0.01), tuple("b.1", 0.01), tuple("b.2", 0.01));
        assertThatThrownBy(() -> Evals.run(folder, "model", again, SmallSet.SET, SmallSet.KEY))
                .hasMessageContaining("one held-out run");
        assertThat(again.asked).hasSize(2);
    }

    private static List<String> lines(Path file) {
        try {
            return Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<Path> results() throws IOException {
        try (var files = Files.list(folder.resolve("evals/results"))) {
            return files.toList();
        }
    }

    /** Answers this many passages, and then loses its connection. */
    private static class BreaksOff implements Contender {

        private final int answers;
        private String version = "1";
        private final List<String> asked = new ArrayList<>();

        BreaksOff(int answers) {
            this.answers = answers;
        }

        @Override
        public String name() {
            return "Model";
        }

        @Override
        public String version() {
            return version;
        }

        @Override
        public boolean calibrated() {
            return true;
        }

        @Override
        public Scores score(String passage, List<WorkItem> tickets) {
            if (asked.size() == answers) {
                throw new IllegalStateException("no connection");
            }
            asked.add(passage);
            return new Scores(Map.of("1", 0.5, "2", 0.5), 0, 0.01);
        }
    }

    private void commit() throws IOException, InterruptedException {
        var repository = folder.toString();
        Evals.git("-C", repository, "add", ".");
        Evals.git("-C", repository, "-c", "user.name=a", "-c", "user.email=a@example.com", "commit", "-m", "Sheet");
    }
}
