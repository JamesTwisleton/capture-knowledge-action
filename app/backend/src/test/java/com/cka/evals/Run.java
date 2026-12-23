package com.cka.evals;

import com.cka.evals.Contender.Scores;
import com.cka.evals.EvalSet.Passage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * One contender's raw answers to one half of the set: what a results file holds. It has no verdicts
 * in it, so correcting the answer key means writing the report again, not paying for the run again.
 *
 * @param asked a fingerprint of the tickets and passages, so old answers are never scored against
 *              questions that have since changed
 */
record Run(
        String contender,
        String version,
        boolean calibrated,
        String half,
        Instant at,
        String commit,
        String asked,
        List<Answer> answers) {

    private static final JsonMapper JSON = new JsonMapper();

    /** @param tickets only those that scored above 0, to keep the file readable */
    record Answer(String passage, Map<String, Double> tickets, double unlisted, double costInUsd, double seconds) {}

    /**
     * @param unfinished where each answer is kept as it comes, so that a run that breaks off halfway
     *                   goes on from there when it is started again
     */
    static Run of(Contender contender, EvalSet set, String commit, Path unfinished) throws IOException {
        var kept = new HashMap<String, Answer>();
        if (Files.exists(unfinished)) {
            var lines = Files.readAllLines(unfinished);
            if (!lines.getFirst().equals(commit)) {
                throw new IllegalStateException(
                        "%s was started at commit %s. Go back to that commit. Deleting the file loses its answers"
                                .formatted(unfinished, lines.getFirst()));
            }
            for (var line : lines.subList(1, lines.size())) {
                try {
                    var answer = JSON.readValue(line, Answer.class);
                    kept.put(answer.passage(), answer);
                } catch (JacksonException e) {
                    throw new IllegalStateException("Delete the damaged line " + line + " from " + unfinished, e);
                }
            }
        }
        if (kept.isEmpty()) {
            Files.writeString(unfinished, commit + "\n");
        }
        var answers = new ArrayList<Answer>();
        for (var passage : set.passages()) {
            var answer = kept.get(passage.id());
            if (answer == null) {
                answer = ask(contender, set, passage);
                Files.writeString(unfinished, JSON.writeValueAsString(answer) + "\n", StandardOpenOption.APPEND);
            }
            answers.add(answer);
            if (answers.size() % 25 == 0) {
                System.out.printf(
                        "%d of %d passages, $%.2f so far%n",
                        answers.size(),
                        set.passages().size(),
                        answers.stream().mapToDouble(Answer::costInUsd).sum());
            }
        }
        var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        return new Run(
                contender.name(),
                contender.version(),
                contender.calibrated(),
                set.half(),
                now,
                commit,
                fingerprint(set),
                answers);
    }

    private static Answer ask(Contender contender, EvalSet set, Passage passage) {
        var started = System.nanoTime();
        var scores = contender.score(passage.text(), set.tickets());
        var seconds = (System.nanoTime() - started) / 1e9;
        requireUsable(passage, scores, set);
        var above = new TreeMap<>(scores.tickets());
        above.values().removeIf(score -> score == 0);
        return new Answer(passage.id(), above, scores.unlisted(), scores.costInUsd(), seconds);
    }

    private static void requireUsable(Passage passage, Scores scores, EvalSet set) {
        if (!scores.tickets().keySet().equals(set.ticketIds())) {
            throw new IllegalStateException(passage.id() + ": did not score exactly the tickets it was given");
        }
        var all = DoubleStream.concat(
                DoubleStream.of(scores.unlisted()),
                scores.tickets().values().stream().mapToDouble(score -> score));
        if (!all.allMatch(score -> score >= 0 && score <= 1)) {
            throw new IllegalStateException(passage.id() + ": a score is not between 0 and 1");
        }
    }

    static String fingerprint(EvalSet set) {
        var tickets = set.tickets().stream()
                .map(t -> t.id() + "\t" + t.title() + "\t" + Objects.toString(t.description(), "") + "\n");
        var passages = set.passages().stream().map(p -> p.id() + "\t" + p.text() + "\n");
        var asked = tickets.collect(Collectors.joining()) + passages.collect(Collectors.joining());
        return Key.sha256(asked.getBytes(StandardCharsets.UTF_8));
    }

    void write(Path file) throws IOException {
        // One passage per line, so that a changed answer is a one-line diff.
        Files.writeString(file, JSON.writeValueAsString(this).replace("{\"passage\"", "\n{\"passage\"") + "\n");
    }

    static Run read(Path file) throws IOException {
        return JSON.readValue(Files.readString(file), Run.class);
    }
}
