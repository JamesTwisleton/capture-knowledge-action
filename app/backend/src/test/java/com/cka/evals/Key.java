package com.cka.evals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** The drafted answers, by passage id. */
record Key(Map<String, Entry> entries) {

    static final String UNLISTED = "unlisted";
    private static final String NONE = "none";

    private static final Path COMMITTED = EvalSet.FOLDER.resolve("answers/key.tsv");
    private static final Path FINGERPRINT = EvalSet.FOLDER.resolve("answers.sha256");

    /** Outside the repository until the blind check is done, so that nobody sees them by accident. */
    private static final Path UNCOMMITTED =
            Path.of(System.getProperty("user.home"), "cka-eval-answers-do-not-open", "key.tsv");

    /**
     * @param answer   the tickets discussed, and {@code unlisted} if there is one that is not listed
     * @param kind     which of the hard cases it is, for example {@code misheard}
     * @param tempting tickets a careless reader would name
     */
    record Entry(Set<String> answer, String kind, Set<String> tempting, String reason) {}

    static boolean available() {
        return Files.exists(COMMITTED) || Files.exists(UNCOMMITTED);
    }

    static Key load() throws IOException {
        if (Files.exists(COMMITTED)) {
            return read(COMMITTED);
        }
        requireFingerprint(UNCOMMITTED, Files.readString(FINGERPRINT));
        return read(UNCOMMITTED);
    }

    /** Proves that the answers are the ones drafted before anybody filled in a sheet. */
    static void requireFingerprint(Path answers, String expected) throws IOException {
        if (!sha256(Files.readAllBytes(answers)).equals(expected.strip())) {
            throw new IllegalStateException(answers + " is not the file whose fingerprint was committed");
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Key read(Path file) {
        var entries = new LinkedHashMap<String, Entry>();
        for (var row : EvalSet.rows(file)) {
            entries.put(row[0], new Entry(parts(row[1]), row[2], row[3].isEmpty() ? Set.of() : parts(row[3]), row[4]));
        }
        return new Key(entries);
    }

    Entry of(String passage) {
        return entries.get(passage);
    }

    /** Reads what a person wrote: "87, 78", "unlisted" or "none", as LABELLING.md describes. */
    static Set<String> answer(String written, Set<String> ticketIds) {
        var answer = parts(written);
        for (var part : answer) {
            if (!ticketIds.contains(part) && !part.equals(UNLISTED)) {
                throw new IllegalArgumentException("\"" + part + "\" is not a listed ticket, unlisted or none");
            }
        }
        return answer;
    }

    static String written(Set<String> answer) {
        return answer.isEmpty() ? NONE : String.join(", ", answer);
    }

    /** "none" alone is the empty answer. Beside anything else it stays, and is refused as a ticket. */
    private static Set<String> parts(String written) {
        var parts = Arrays.stream(written.split(",", -1))
                .map(part -> part.strip().toLowerCase())
                .collect(Collectors.toCollection(TreeSet::new));
        return parts.equals(Set.of(NONE)) ? Set.of() : parts;
    }
}
