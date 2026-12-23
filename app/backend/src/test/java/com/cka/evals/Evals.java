package com.cka.evals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** The command line. {@code evals/AGENTS.md} lists the commands. */
public final class Evals {

    /** Add a contender here, and nowhere else. A supplier, so that only the one asked for needs its key. */
    private static final Map<String, Supplier<Contender>> CONTENDERS =
            Map.of("ticket-numbers", TicketNumberMatch::new, "title-words", TitleWords::new);

    private static final Path RESULTS = EvalSet.FOLDER.resolve("results");
    private static final Path BLIND_CHECK = EvalSet.FOLDER.resolve("blind-check");

    private Evals() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        switch (args.length == 0 ? "" : args[0]) {
            case "run" -> run(args[1], EvalSet.load(args[2]));
            case "report" -> report(Path.of(args[1]));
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

    private static void run(String name, EvalSet set) throws IOException, InterruptedException {
        if (!CONTENDERS.containsKey(name)) {
            throw new IllegalArgumentException("No contender \"" + name + "\": there is " + CONTENDERS.keySet());
        }
        var contender = CONTENDERS.get(name).get();
        var uncommitted = hasUncommitted(Path.of("."), ".", ":!" + RESULTS);
        var file = resultsFile(RESULTS, name, contender.version(), set.half(), uncommitted);
        Files.createDirectories(RESULTS);
        Run.of(contender, set, git("rev-parse", "--short=12", "HEAD") + (uncommitted ? "-dirty" : ""))
                .write(file);
        report(file);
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
        return folder.resolve(LocalDate.now() + ending);
    }

    private static void report(Path results) throws IOException {
        var run = Run.read(results);
        var report = new Report(run, EvalSet.load(run.half()), Key.load()).markdown();
        write(Path.of(results.toString().replace(".json", ".md")), report);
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
