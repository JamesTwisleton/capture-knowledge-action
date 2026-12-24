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
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which meetings were deleted, and the only place that knows every table holding a meeting's words.
 *
 * <p>A title may itself be private, so a deleted one is kept as a fingerprint. Whoever guesses a title can
 * check the guess, so it is not a secret.
 *
 * <p>Each deletion is also written to a file outside the database and the vault. A backup restored later
 * brings the meeting back and knows nothing of its deletion, and that file is how CKA can tell.
 */
@Component
public class DeletedMeetings {

    private final JdbcOperations jdbc;
    private final Clock clock;

    /** {@code null} for the demo, whose reset puts its meetings back on purpose. */
    private final Path file;

    public DeletedMeetings(
            JdbcOperations jdbc,
            Clock clock,
            @Value("${cka.deleted-meetings.file}") String file,
            @Value("${cka.demo.mode}") boolean demo) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.file = demo ? null : Path.of(file).toAbsolutePath();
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
                        chainId == null ? null : chainId.toString(),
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

    /** Whether a note was ever seen or announced, so that one has to be found. */
    public boolean hadNote(String pipelineId, String title, Collection<UUID> chains) {
        return anyRow("meeting", "page_id IS NOT NULL", chains)
                || !jdbc.queryForList(
                                "SELECT 1 FROM captured_item WHERE pipeline_id = ? AND title = ? AND stored_at IS NOT NULL",
                                Integer.class,
                                pipelineId,
                                title)
                        .isEmpty();
    }

    private boolean anyRow(String table, String which, Collection<UUID> chains) {
        return chains.stream()
                .anyMatch(chain -> !jdbc.queryForList(
                                "SELECT 1 FROM " + table + " WHERE chain_id = ? AND " + which,
                                Integer.class,
                                chain.toString())
                        .isEmpty());
    }

    /** The tickets that carry this meeting's comment, or may: a comment that failed can have arrived. */
    public List<String> ticketsCommentedOn(Collection<UUID> chains) {
        return chains.stream()
                .flatMap(chain -> jdbc.queryForList("""
                                SELECT work_item_id FROM action WHERE chain_id = ? AND type = 'COMMENT'
                                    AND state IN ('APPLIED', 'FAILED', 'DISMISSED')""", String.class, chain.toString()).stream())
                .distinct()
                .sorted()
                .toList();
    }

    /** Deletes every row that holds the meeting's words, except the audit chain, and records the deletion. */
    public void delete(String pipelineId, String title, Collection<UUID> chains, String person) {
        var fingerprint = fingerprint(pipelineId, title);
        jdbc.update("DELETE FROM captured_item WHERE pipeline_id = ? AND title = ?", pipelineId, title);
        // An event from an older version cannot be read, so nothing but its text says whose it is.
        jdbc.update(
                "DELETE FROM failed_event WHERE chain_id IS NULL AND instr(CAST(body AS TEXT), ?) > 0",
                new JsonMapper().writeValueAsString(title));
        for (var chain : chains) {
            for (var table : List.of("meeting", "action", "unmatched_mention", "failed_event")) {
                jdbc.update("DELETE FROM " + table + " WHERE chain_id = ?", chain.toString());
            }
            var row = new Row(chain.toString(), pipelineId, fingerprint, person, clock.millis());
            if (insert(row)) {
                append(row);
            }
        }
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
        if (file == null || Files.notExists(file)) {
            return;
        }
        try (var lines = Files.lines(file)) {
            lines.map(line -> line.split("\t", -1))
                    // One cut off in the middle belongs to a deletion that failed, and was reported.
                    .filter(fields -> fields.length == 5 && fields[4].matches("\\d+"))
                    .map(fields -> new Row(fields[0], fields[1], fields[2], fields[3], Long.parseLong(fields[4])))
                    .forEach(this::insert);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read which meetings were deleted, from " + file, e);
        }
    }

    /** Newest first. @param inVault the titles of the notes there are now */
    public List<DeletedMeeting> all(String pipelineId, Set<String> inVault) {
        Map<String, String> held = Stream.concat(inVault.stream(), titles(pipelineId).stream())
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

    private boolean insert(Row row) {
        return jdbc.update(
                        "INSERT INTO deleted_meeting (chain_id, pipeline_id, fingerprint, deleted_by, deleted_at)"
                                + " VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                        row.chainId,
                        row.pipelineId,
                        row.fingerprint,
                        row.deletedBy,
                        row.deletedAt)
                > 0;
    }

    /** Before the transaction ends, so that nothing is deleted without it. */
    private void append(Row row) {
        if (file == null) {
            return;
        }
        // The line break first, in case an earlier line was cut off.
        var line = "\n"
                + String.join(
                        "\t",
                        row.chainId,
                        row.pipelineId,
                        row.fingerprint,
                        row.deletedBy,
                        String.valueOf(row.deletedAt));
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(
                    file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not record the deletion in " + file, e);
        }
    }

    private record Row(String chainId, String pipelineId, String fingerprint, String deletedBy, long deletedAt) {}
}
