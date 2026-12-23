package com.cka.evals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The command line. {@code evals/AGENTS.md} lists the commands. */
public final class Evals {

    interface Maker {
        Contender make() throws IOException;
    }

    /** James's keys. Read only by a contender that needs one, and only when it is asked for. */
    private static final Path ENV = Path.of("../.env");

    /** Add a contender here, and nowhere else. */
    static Map<String, Maker> contenders(Path env) {
        return Map.of(
                "ticket-numbers",
                TicketNumberMatch::new,
                "title-words",
                TitleWords::new,
                "jev",
                () -> ProductionQuestions.jev(env),
                "llm",
                () -> ProductionQuestions.llm(env));
    }

    private static final Path BACKEND = Path.of(".");
    private static final Path BLIND_CHECK = EvalSet.FOLDER.resolve("blind-check");

    private Evals() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        switch (args.length == 0 ? "" : args[0]) {
            case "run" -> {
                var contenders = contenders(ENV);
                if (!contenders.containsKey(args[1])) {
                    throw new IllegalArgumentException(
                            "No contender \"" + args[1] + "\": there is " + contenders.keySet());
                }
                // Loaded before anything is paid for.
                var set = EvalSet.load(args[2]);
                var key = Key.load();
                run(BACKEND, args[1], contenders.get(args[1]).make(), set, key);
            }
            case "report" -> {
                var file = Path.of(args[1]);
                report(file, EvalSet.load(Run.read(file).half()), Key.load());
            }
            case "sheet" ->
                sheet(
                        BLIND_CHECK,
                        heldOut(),
                        Key.load(),
                        args.length > 1 ? Integer.parseInt(args[1]) : BlindCheck.DEFAULT_SIZE);
            case "compare" -> compare(BLIND_CHECK, heldOut(), Key.load());
            default -> throw new IllegalArgumentException("Say run, report, sheet or compare: see evals/AGENTS.md");
        }
    }

    static void run(Path backend, String name, Contender contender, EvalSet set, Key key)
            throws IOException, InterruptedException {
        var evals = backend.resolve(EvalSet.FOLDER);
        var results = evals.resolve("results");
        // compare refuses an unfinished or uncommitted sheet, so its report shows that the sheet is done.
        if (set.half().equals(EvalSet.HELD_OUT) && !Files.exists(evals.resolve("blind-check/agreement.md"))) {
            throw new IllegalStateException(
                    "The blind check comes first: a good model's scores on the held-out half are nearly its answers");
        }
        var uncommitted = hasUncommitted(backend, ".", ":!evals/results");
        var file = resultsFile(results, name, contender.version(), set.half(), uncommitted);
        var commit = git("-C", backend.toString(), "rev-parse", "--short=12", "HEAD") + (uncommitted ? "-dirty" : "");
        Files.createDirectories(results);
        var unfinished = results.resolve("unfinished-%s-%s-%s-%s.jsonl"
                .formatted(
                        set.half(),
                        name,
                        contender.version(),
                        Run.fingerprint(set).substring(0, 8)));
        Run.of(contender, set, commit, unfinished).write(file);
        Files.delete(unfinished);
        report(file, set, key);
    }

    /**
     * The held-out half is run once per version, from committed code. Trying again until the number
     * is good would turn it into a second tuning half.
     */
    static Path resultsFile(Path folder, String name, String version, String half, boolean uncommitted)
            throws IOException {
        var ending = "-%s-%s-%s.json".formatted(half, name, version.replaceAll("[^A-Za-z0-9.]+", "-"));
        if (half.equals(EvalSet.HELD_OUT)) {
            if (uncommitted) {
                throw new IllegalStateException("Commit your changes first: a held-out run names the code it ran");
            }
            if (Files.exists(folder)) {
                try (var files = Files.list(folder)) {
                    if (files.anyMatch(f -> f.toString().endsWith(ending))) {
                        throw new IllegalStateException("This version has had its one held-out run");
                    }
                }
            }
        }
        var file = folder.resolve(LocalDate.now() + ending);
        if (Files.exists(file)) {
            throw new IllegalStateException(file + " exists, and may have been paid for. Delete it to run again");
        }
        return file;
    }

    private static void report(Path results, EvalSet set, Key key) throws IOException {
        write(Path.of(results.toString().replace(".json", ".md")), new Report(Run.read(results), set, key).markdown());
    }

    private static EvalSet heldOut() {
        return EvalSet.load(EvalSet.HELD_OUT);
    }

    static void sheet(Path folder, EvalSet set, Key key, int size) throws IOException {
        var sheet = folder.resolve("sheet.md");
        requireNew(sheet);
        write(sheet, new BlindCheck(set, key, size).sheet());
    }

    static void compare(Path folder, EvalSet set, Key key) throws IOException, InterruptedException {
        var agreement = folder.resolve("agreement.md");
        requireNew(agreement);
        var sheet = Files.readString(folder.resolve("sheet.md"));
        var check = new BlindCheck(set, key, BlindCheck.sizeOf(sheet));
        var theirs = check.read(sheet);
        if (hasUncommitted(folder, "sheet.md")) {
            throw new IllegalStateException("Commit the sheet first, so Git shows it was finished before comparing");
        }
        write(agreement, check.agreement(theirs));
    }

    /** Both files are written on by hand afterwards. */
    private static void requireNew(Path file) {
        if (Files.exists(file)) {
            throw new IllegalStateException(file + " exists, and may have your answers in it. Move it away first.");
        }
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        System.out.println("Wrote " + file);
    }

    /** New files count too, not only changed ones. */
    static boolean hasUncommitted(Path folder, String... paths) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of("-C", folder.toString(), "status", "--porcelain", "--"));
        command.addAll(List.of(paths));
        return !git(command.toArray(String[]::new)).isEmpty();
    }

    static String git(String... arguments) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(arguments));
        command.addFirst("git");
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        var output = new String(process.getInputStream().readAllBytes()).strip();
        if (process.waitFor() != 0) {
            throw new IllegalStateException("git failed: " + output);
        }
        return output;
    }
}
