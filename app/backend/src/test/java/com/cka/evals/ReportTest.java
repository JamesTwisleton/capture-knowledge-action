package com.cka.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.cka.core.WorkItem;
import com.cka.core.WorkItemType;
import com.cka.evals.Contender.Scores;
import com.cka.evals.Interval.Tally;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("The eval report")
class ReportTest {

    /** Right about ticket 1 in a.1; wrong about it in a.2, more confidently; unsure of ticket 2 in b.1. */
    private static final Map<String, Scores> MIXED = Map.of(
            "Text of a.1", new Scores(Map.of("1", 0.9, "2", 0.0), 0, 0.01),
            "Text of a.2", new Scores(Map.of("1", 0.98, "2", 0.0), 0, 0.01),
            "Text of b.1", new Scores(Map.of("1", 0.0, "2", 0.5), 0, 0.01),
            "Text of b.2", new Scores(Map.of("1", 0.0, "2", 0.0), 0.95, 0.03));

    @TempDir
    Path folder;

    @Test
    @DisplayName("Counts what a person would count, after a trip through the results file")
    void mixedAnswers() throws IOException {
        var file = folder.resolve("run.json");
        run(MIXED::get).write(file);

        var run = Run.read(file);
        var report = new Report(run, SmallSet.SET, SmallSet.KEY).markdown();

        assertThat(line(report, "| Precision")).matches(".*50% \\(.*\\), 1 of 2 \\| 67% \\(.*\\), 2 of 3 \\|");
        assertThat(line(report, "| Recall")).matches(".*50% \\(.*\\), 1 of 2 \\| 100% \\(.*\\), 2 of 2 \\|");
        assertThat(line(report, "| \"Not listed\": precision"))
                .contains("1 of 1 |")
                .endsWith("1 of 1 |");
        assertThat(line(report, "| \"Not listed\": recall")).contains("1 of 1 |");
        assertThat(line(report, "| 95%–100%"))
                .startsWith("| 95%–100% | 98% | 0%")
                .endsWith("| too few to read |");
        assertThat(line(report, "| common")).isEqualTo("| common | 3 | 2 | 1 | 2 | 1 | 1 |");
        assertThat(line(report, "- $")).isEqualTo("- $0.0300 per meeting, $0.06 in all.");
        var seconds = run.answers().stream().mapToDouble(Run.Answer::seconds).sum();
        assertThat(slower(run, 6 - seconds)).contains("- 3.00 s per meeting");
    }

    @Test
    @DisplayName("A perfect contender gets full marks")
    void perfect() {
        var report = report(text -> {
            var answer = SmallSet.KEY.of(text.replace("Text of ", "")).answer();
            return new Scores(
                    Map.of("1", answer.contains("1") ? 1.0 : 0, "2", answer.contains("2") ? 1.0 : 0),
                    answer.contains("unlisted") ? 1 : 0,
                    0);
        });

        assertThat(line(report, "| Precision")).contains("| 100% ", "2 of 2");
        assertThat(line(report, "| Recall")).contains("| 100% ", "2 of 2");
        assertThat(report).contains("Comments posted automatically: 2. Wrong: 0,");
    }

    @Test
    @DisplayName("A contender that is sure of every ticket misses nothing, and is shown up by everything else")
    void saysYesToEverything() {
        var report = report(text -> new Scores(Map.of("1", 0.99, "2", 0.99), 0.99, 0));

        // 8 questions, 2 of them yes.
        assertThat(line(report, "| Recall")).contains("| 100% ", "2 of 2");
        assertThat(line(report, "| Precision"))
                .contains(withInterval("25%% (%.0f–%.0f%%), 2 of 8", List.of(new Tally(1, 4), new Tally(1, 4))));
        assertThat(line(report, "| 95%–100%")).startsWith("| 95%–100% | 99% | 25%");
        // Four comments: a.1 and b.1 are the first passages of their meetings, so they are the ones quoted.
        assertThat(report).contains("Comments posted automatically: 4. Wrong: 2,");
    }

    @Test
    @DisplayName("A contender that is exactly wrong scores nothing")
    void exactlyWrong() {
        var report = report(text -> {
            var answer = SmallSet.KEY.of(text.replace("Text of ", "")).answer();
            return new Scores(
                    Map.of("1", answer.contains("1") ? 0.0 : 1, "2", answer.contains("2") ? 0.0 : 1),
                    answer.contains("unlisted") ? 0 : 1,
                    0);
        });

        assertThat(line(report, "| Precision")).contains("| 0% ", "0 of 6");
        assertThat(line(report, "| Recall")).contains("| 0% ", "0 of 2");
        assertThat(line(report, "| \"Not listed\": recall")).contains("| 0% ", "0 of 1");
    }

    @Test
    @DisplayName("Judges a comment by the passage it would quote, one comment per ticket per meeting")
    void harmIsCountedAsProductionPosts() {
        // Meeting a discusses ticket 1, but the comment would quote a.2, which does not.
        assertThat(report(MIXED::get)).contains("Comments posted automatically: 1. Wrong: 1,");
    }

    @Test
    @DisplayName("Multiplies wrong comments up by tickets and by passages")
    void harmGrowsWithScale() {
        // One wrong in 2 meetings of 2 passages and 2 tickets is 50 per 100 meetings.
        var report = report(MIXED::get);
        assertThat(report).contains("Wrong: 1, which is 50 (");
        // 50 passages are 25 times as many, and 30 tickets 15 times as many again: 18,750. But thirty
        // tickets can get at most thirty comments a meeting.
        assertThat(line(report, "| 30 |")).isEqualTo("| 30 | 3000 |");
        // One wrong in 2 meetings of 50 passages and 2 tickets: 50 per 100 meetings, or 750 for 30 tickets.
        assertThat(line(oneWrongInLongMeetings(), "| 30 |")).isEqualTo("| 30 | 750 |");
    }

    @Test
    @DisplayName("Says whether 90% means 90% by the interval, not by how many answers there are")
    void calibrationVerdict() {
        assertThat(nearNinety(270, 300)).contains("within 5 points: supported");
        assertThat(nearNinety(135, 150)).contains("within 5 points: not proven");
        assertThat(nearNinety(3, 3)).contains("within 5 points: not proven");
        assertThat(nearNinety(0, 20)).contains("within 5 points: contradicted");
        assertThat(nearNinety(300, 300)).contains("within 5 points: contradicted");
        assertThat(report(text -> new Scores(Map.of("1", 0.0, "2", 0.0), 0, 0)))
                .contains("within 5 points: not proven");
    }

    @Test
    @DisplayName("Does not judge a baseline's levels as if they were probabilities")
    void baselinesAreNotCalibrated() {
        var report = new Report(SmallSet.run(new TitleWords(), SmallSet.SET), SmallSet.SET, SmallSet.KEY).markdown();

        assertThat(report).contains("Not judged").doesNotContain("It said");
    }

    @Test
    @DisplayName("Refuses a contender that leaves a ticket out, invents one or gives an impossible score")
    void unusableScores() {
        for (var scores : List.of(
                new Scores(Map.of("1", 0.9), 0, 0),
                new Scores(Map.of("1", 0.9, "2", 0.0, "3", 0.9), 0, 0),
                new Scores(Map.of("1", 92.0, "2", 0.0), 0, 0),
                new Scores(Map.of("1", 0.9, "2", 0.0), Double.NaN, 0))) {
            assertThatThrownBy(() -> run(text -> scores)).hasMessageContaining("a.1");
        }
    }

    @Test
    @DisplayName("Refuses to score old answers against questions that have changed")
    void changedQuestions() {
        var run = run(MIXED::get);
        var passages = new ArrayList<>(SmallSet.SET.passages());
        passages.set(0, new EvalSet.Passage("a.1", "a", "Something else"));
        var tickets = List.of(SmallSet.ticket("1", "Window cleaning"), SmallSet.ticket("2", "New title"));
        var described = List.of(
                WorkItem.builder()
                        .id("1")
                        .title("Window cleaning")
                        .description("New")
                        .type(WorkItemType.TASK)
                        .providerTypeName("Issue")
                        .build(),
                SmallSet.ticket("2", "Broken chairs"));

        for (var changed : List.of(
                new EvalSet("held-out", SmallSet.SET.tickets(), passages),
                new EvalSet("held-out", tickets, SmallSet.SET.passages()),
                new EvalSet("held-out", described, SmallSet.SET.passages()))) {
            assertThatThrownBy(() -> new Report(run, changed, SmallSet.KEY)).hasMessageContaining("have changed");
        }
    }

    @Test
    @DisplayName("Committed results still belong to the tickets and passages as they are now")
    void committedResultsAreCurrent() throws IOException {
        try (var files = Files.list(EvalSet.FOLDER.resolve("results"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                var run = Run.read(file);
                assertThat(run.asked()).as("%s", file).isEqualTo(Run.fingerprint(EvalSet.load(run.half())));
            }
        }
    }

    @Test
    @DisplayName("Every committed report is exactly what its results file and the answer key produce")
    void committedReportsAreGenerated() throws IOException {
        assumeTrue(Key.available(), "the answers are not in the repository until the blind check is done");
        try (var files = Files.list(EvalSet.FOLDER.resolve("results"))) {
            var results = files.filter(f -> f.toString().endsWith(".json")).toList();
            assertThat(results).isNotEmpty();
            for (var file : results) {
                var run = Run.read(file);
                assertThat(Path.of(file.toString().replace(".json", ".md")))
                        .hasContent(new Report(run, EvalSet.load(run.half()), Key.load()).markdown());
            }
        }
    }

    /** One question per meeting, scored 0.9, and 200 scored 0.8 and 0.96 that must not count. */
    private static String nearNinety(int discussed, int questions) {
        var passages = IntStream.range(0, questions + 200)
                .mapToObj(
                        i -> new EvalSet.Passage(i + ".1", "" + i, i < questions ? "0.9" : i % 2 == 0 ? "0.8" : "0.96"))
                .toList();
        var set = new EvalSet("held-out", List.of(SmallSet.ticket("1", "Any")), passages);
        var key = new HashMap<String, Key.Entry>();
        for (var i = 0; i < passages.size(); i++) {
            key.put(i + ".1", SmallSet.KEY.of(i < discussed ? "a.1" : "a.2"));
        }
        var contender = answering(text -> new Scores(Map.of("1", Double.valueOf(text)), 0, 0));
        return new Report(SmallSet.run(contender, set), set, new Key(key)).markdown();
    }

    /** The same run, but its first answer took this much longer. */
    private static String slower(Run run, double extra) {
        var answers = new ArrayList<>(run.answers());
        var first = answers.getFirst();
        answers.set(
                0,
                new Run.Answer(
                        first.passage(),
                        first.tickets(),
                        first.unlisted(),
                        first.costInUsd(),
                        first.seconds() + extra));
        var slower = new Run(
                run.contender(),
                run.version(),
                run.calibrated(),
                run.half(),
                run.at(),
                run.commit(),
                run.asked(),
                answers);
        return new Report(slower, SmallSet.SET, SmallSet.KEY).markdown();
    }

    private static String oneWrongInLongMeetings() {
        var passages = IntStream.range(0, 100)
                .mapToObj(i -> new EvalSet.Passage("" + i, i < 50 ? "a" : "b", i == 0 ? "wrong" : "quiet"))
                .toList();
        var set = new EvalSet("held-out", SmallSet.SET.tickets(), passages);
        var key = passages.stream().collect(Collectors.toMap(EvalSet.Passage::id, p -> SmallSet.KEY.of("a.2")));
        var contender = answering(text -> new Scores(Map.of("1", text.equals("wrong") ? 1.0 : 0, "2", 0.0), 0, 0));
        return new Report(SmallSet.run(contender, set), set, new Key(key)).markdown();
    }

    private static String withInterval(String format, List<Tally> meetings) {
        var interval = Interval.ofShare(meetings);
        return format.formatted(interval.low() * 100, interval.high() * 100);
    }

    private static String report(Function<String, Scores> answers) {
        return new Report(run(answers), SmallSet.SET, SmallSet.KEY).markdown();
    }

    private static Run run(Function<String, Scores> answers) {
        return SmallSet.run(answering(answers), SmallSet.SET);
    }

    private static String line(String report, String start) {
        return report.lines().filter(l -> l.startsWith(start)).findFirst().orElseThrow();
    }

    private static Contender answering(Function<String, Scores> answers) {
        return new Contender() {
            @Override
            public String name() {
                return "Fixed answers";
            }

            @Override
            public String version() {
                return "1";
            }

            @Override
            public boolean calibrated() {
                return true;
            }

            @Override
            public Scores score(String passage, List<WorkItem> tickets) {
                return answers.apply(passage);
            }
        };
    }
}
