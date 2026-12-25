package com.cka.provider.triage;

import com.cka.core.AuditStep;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which meetings were deleted, and the only place that knows every table holding a meeting's words, except the
 * audit chain, which {@code AuditTrail} rewrites.
 *
 * <p>A title may itself be private, so a deleted one is kept as a fingerprint. Whoever guesses a title can
 * check the guess, so it is not a secret.
 *
 * <p>Each deletion is also written to a file outside the database and the vault. A backup restored later
 * brings the meeting back and knows nothing of its deletion, and that file is how CKA can tell.
 */
@Slf4j
@Component
public class DeletedMeetings {

    /** Where something waits for a person, with the words it is about. */
    private static final List<String> HOLD_WORDS = List.of("action", "unmatched_mention", "failed_event");

    private final JdbcOperations jdbc;
    private final Clock clock;

    /** {@code null} for the demo, whose reset puts its meetings back on purpose. */
    private final Path file;

    public DeletedMeetings(
            JdbcOperations jdbc,
            Clock clock,
            @Value("${cka.deleted-meetings.file}") String file,
            @Value("${cka.demo.mode}") String demoMode) {
        this.jdbc = jdbc;
        this.clock = clock;
        // It can be blank, which means no.
        this.file = Boolean.parseBoolean(demoMode) ? null : Path.of(file).toAbsolutePath();
    }

    public static String fingerprint(String pipelineId, String title) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest((pipelineId + "\n" + title).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // Every Java has it.
        }
    }

    /** @param title {@code null} if it is not known, and then only the chain counts */
    public boolean contains(String pipelineId, UUID chainId, String title) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM deleted_meeting WHERE chain_id = ? OR (pipeline_id = ? AND fingerprint = ?)",
                        Integer.class,
                        chainId.toString(),
                        pipelineId,
                        title == null ? null : fingerprint(pipelineId, title))
                .isEmpty();
    }

    /**
     * Every time this meeting was captured, as far as the database knows.
     *
     * @param captured how the audit entry about capturing it begins. An older meeting is only there
     */
    public Set<UUID> chains(String pipelineId, String title, String captured) {
        return jdbc
                .queryForList(
                        """
                        SELECT chain_id FROM meeting WHERE pipeline_id = ? AND title = ?
                        UNION SELECT chain_id FROM failed_event
                            WHERE pipeline_id = ? AND title = ? AND chain_id IS NOT NULL
                        UNION SELECT chain_id FROM deleted_meeting WHERE pipeline_id = ? AND fingerprint = ?
                        UNION SELECT chain_id FROM audit_entry
                            WHERE pipeline_id = ? AND step = ? AND substr(detail, 1, length(?)) = ?""",
                        String.class,
                        pipelineId,
                        title,
                        pipelineId,
                        title,
                        pipelineId,
                        fingerprint(pipelineId, title),
                        pipelineId,
                        AuditStep.CONTENT_CAPTURED.name(),
                        captured,
                        captured)
                .stream()
                .map(UUID::fromString)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** Whether a person's retry, or an action a person accepted, is being carried out now. */
    public boolean isBeingWorkedOn(Collection<UUID> chains) {
        return anyRow("failed_event", "state = 'RETRYING'", chains) || anyRow("action", "state = 'ACCEPTED'", chains);
    }

    /** Whether it is remembered as captured, which it is before anything else is known of it. */
    public boolean isCaptured(String pipelineId, String title) {
        return titles(pipelineId).contains(title);
    }

    private boolean anyRow(String table, String which, Collection<UUID> chains) {
        return chains.stream()
                .anyMatch(chain -> !jdbc.queryForList(
                                "SELECT 1 FROM " + table + " WHERE chain_id = ? AND " + which,
                                Integer.class,
                                chain.toString())
                        .isEmpty());
    }

    /** Deletes every row that holds the meeting's words, except the audit chain, and records the deletion. */
    public void delete(String pipelineId, String title, Collection<UUID> chains, String person) {
        var fingerprint = fingerprint(pipelineId, title);
        jdbc.update("DELETE FROM captured_item WHERE pipeline_id = ? AND title = ?", pipelineId, title);
        // An event from an older version cannot be read, so nothing but its text says whose it is.
        jdbc.update(
                "DELETE FROM failed_event WHERE chain_id IS NULL AND instr(CAST(body AS TEXT), ?) > 0",
                "\"title\":" + new JsonMapper().writeValueAsString(title));
        for (var chain : chains) {
            for (var table : HOLD_WORDS) {
                jdbc.update("DELETE FROM " + table + " WHERE chain_id = ?", chain.toString());
            }
            jdbc.update("DELETE FROM meeting WHERE chain_id = ?", chain.toString());
        }
        chains.forEach(chain -> insert(new Row(chain, pipelineId, fingerprint, person, clock.millis())));
    }

    /** Deletes what a person could still act on, for meetings a restored database brought back. */
    public void deleteWaiting() {
        HOLD_WORDS.forEach(table ->
                jdbc.update("DELETE FROM " + table + " WHERE chain_id IN (SELECT chain_id FROM deleted_meeting)"));
    }

    /** Writes the database again without what was deleted, which SQLite otherwise leaves in the file. */
    public void compact() {
        jdbc.execute("VACUUM");
    }

    /**
     * For startup: learns again of deletions that a restored database has forgotten.
     *
     * @throws UncheckedIOException if the file is there and cannot be read
     */
    public void readFile() {
        var lines = lines();
        var rows = lines.stream().flatMap(line -> parsed(line).stream()).toList();
        if (rows.size() < lines.size()) {
            log.warn(
                    "{} lines in {} are damaged, so CKA may not know of a deleted meeting",
                    lines.size() - rows.size(),
                    file);
        }
        rows.forEach(this::insert);
    }

    /**
     * Adds each deletion the file does not have, or all of them if it was lost. Call it only once a deletion is
     * committed: one that was only in the file would be carried out by the next start.
     *
     * @throws UncheckedIOException if the file cannot be written
     */
    public void writeFile() {
        if (file == null) {
            return;
        }
        var known = lines().stream()
                .flatMap(line -> parsed(line).stream())
                .map(Row::chainId)
                .collect(Collectors.toSet());
        var missing = jdbc
                .query(
                        "SELECT * FROM deleted_meeting ORDER BY deleted_at",
                        (row, _) -> new Row(
                                UUID.fromString(row.getString("chain_id")),
                                row.getString("pipeline_id"),
                                row.getString("fingerprint"),
                                row.getString("deleted_by"),
                                row.getLong("deleted_at")))
                .stream()
                .filter(row -> !known.contains(row.chainId))
                // The line break first, in case an earlier line was cut off.
                .map(row -> "\n"
                        + String.join(
                                "\t",
                                row.chainId.toString(),
                                row.pipelineId,
                                row.fingerprint,
                                row.deletedBy,
                                Instant.ofEpochMilli(row.deletedAt).toString()))
                .collect(Collectors.joining());
        if (missing.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(
                    file, missing, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write which meetings were deleted, to " + file, e);
        }
    }

    /** Decoded leniently, so that a damaged byte costs one line and not all of them. */
    private List<String> lines() {
        if (file == null || Files.notExists(file)) {
            return List.of();
        }
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                    .lines()
                    .filter(line -> !line.isBlank())
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read which meetings were deleted, from " + file, e);
        }
    }

    private static Optional<Row> parsed(String line) {
        try {
            var fields = line.split("\t", -1);
            // A time that was cut off has no Z at its end, and is refused.
            var at = Instant.parse(fields[4]).toEpochMilli();
            return Optional.of(new Row(UUID.fromString(fields[0]), fields[1], fields[2], fields[3], at));
        } catch (IllegalArgumentException | IndexOutOfBoundsException | DateTimeException e) {
            return Optional.empty();
        }
    }

    /** What the audit chain says about capturing meetings that were deleted. */
    public List<String> capturesInAudit(String pipelineId) {
        return jdbc.queryForList("""
                SELECT detail FROM audit_entry WHERE pipeline_id = ? AND step = ?
                    AND chain_id IN (SELECT chain_id FROM deleted_meeting)""", String.class, pipelineId, AuditStep.CONTENT_CAPTURED.name());
    }

    /** Newest first. @param elsewhere the titles of the meetings that the vault and the audit chain hold */
    public List<DeletedMeeting> all(String pipelineId, Set<String> elsewhere) {
        Map<String, String> held = Stream.concat(elsewhere.stream(), titles(pipelineId).stream())
                .distinct()
                .collect(Collectors.toMap(title -> fingerprint(pipelineId, title), Function.identity()));
        return jdbc.query(
                "SELECT * FROM deleted_meeting WHERE pipeline_id = ? ORDER BY deleted_at DESC, chain_id DESC",
                (row, _) -> new DeletedMeeting(
                        UUID.fromString(row.getString("chain_id")),
                        row.getString("deleted_by"),
                        Instant.ofEpochMilli(row.getLong("deleted_at")),
                        held.get(row.getString("fingerprint"))),
                pipelineId);
    }

    private Set<String> titles(String pipelineId) {
        return new HashSet<>(jdbc.queryForList(
                "SELECT title FROM captured_item WHERE pipeline_id = ? UNION SELECT title FROM meeting WHERE pipeline_id = ?",
                String.class,
                pipelineId,
                pipelineId));
    }

    private void insert(Row row) {
        jdbc.update(
                "INSERT INTO deleted_meeting (chain_id, pipeline_id, fingerprint, deleted_by, deleted_at)"
                        + " VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                row.chainId.toString(),
                row.pipelineId,
                row.fingerprint,
                row.deletedBy,
                row.deletedAt);
    }

    private record Row(UUID chainId, String pipelineId, String fingerprint, String deletedBy, long deletedAt) {}
}
