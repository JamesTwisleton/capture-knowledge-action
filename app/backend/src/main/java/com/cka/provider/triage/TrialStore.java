package com.cka.provider.triage;

import com.cka.core.ActionType;
import com.cka.core.ChainId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** What CKA keeps about a trial (T28): whether one is on, which meetings were in one, and what people say was discussed. */
@Component
@RequiredArgsConstructor
public class TrialStore {

    private static final TypeReference<List<String>> TICKETS = new TypeReference<>() {};

    private final JdbcOperations jdbc;
    private final Clock clock;
    private final JsonMapper json;

    /**
     * @param on also when CKA cannot tell, so that nothing is posted by mistake
     * @param known false if the database no longer says, for example after a faulty restore
     * @param changedAt {@code null} until somebody switches it
     */
    public record Mode(
            boolean on,
            boolean known,
            @Nullable Instant changedAt,
            @Nullable String changedBy) {

        /** Why nothing is posted, for the start of a sentence. */
        public String why() {
            return known ? "Trial mode is on" : "CKA cannot tell whether trial mode is on";
        }
    }

    public Mode mode() {
        return jdbc
                .query("SELECT * FROM trial_mode WHERE id = 1", (row, n) -> {
                    var changedAt = row.getLong("changed_at");
                    return new Mode(
                            row.getBoolean("is_on"),
                            true,
                            row.wasNull() ? null : Instant.ofEpochMilli(changedAt),
                            row.getString("changed_by"));
                })
                .stream()
                .findFirst()
                .orElse(new Mode(true, false, null, null));
    }

    public boolean isOn() {
        return mode().on();
    }

    /** @return whether this changed it */
    public boolean set(boolean on, String person) {
        var mode = mode();
        if (mode.known() && mode.on() == on) {
            return false;
        }
        jdbc.update("""
                INSERT INTO trial_mode (id, is_on, changed_at, changed_by) VALUES (1, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET is_on = excluded.is_on, changed_at = excluded.changed_at,
                    changed_by = excluded.changed_by""", on, clock.millis(), person);
        return true;
    }

    /** Puts a meeting in the trial, for good. @param judged whether CKA has finished judging it */
    public void add(String pipelineId, UUID chainId, boolean judged) {
        jdbc.update(
                "UPDATE meeting SET trial = CASE WHEN ? THEN 'JUDGED' ELSE coalesce(trial, 'TRIED') END"
                        + " WHERE pipeline_id = ? AND chain_id = ?",
                judged,
                pipelineId,
                chainId.toString());
    }

    /**
     * Whether a meeting was ever in a trial. Captured again it has a new chain, so its source ID tells, or its title,
     * as for a comment somebody turned down. An earlier meeting that only shares the title was not in it.
     */
    public boolean covers(String pipelineId, UUID chainId) {
        return jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM meeting this JOIN meeting m ON m.pipeline_id = this.pipeline_id
                        AND (m.source_id = this.source_id OR (m.title = this.title AND m.chain_id < this.chain_id))
                    WHERE this.pipeline_id = ? AND this.chain_id = ? AND m.trial IS NOT NULL)""", Boolean.class, pipelineId, chainId.toString());
    }

    /**
     * A meeting CKA judged in a trial.
     *
     * @param listed what somebody who was there says was discussed, or {@code null} until they have
     * @param wouldHaveDone {@code null} until then too, so that nobody sees it first
     */
    public record Meeting(
            UUID chainId,
            String title,
            Instant capturedAt,
            @Nullable Listed listed,
            @Nullable List<Finding> wouldHaveDone) {}

    public record Listed(List<String> tickets, String by, Instant at) {}

    /** @param withoutAsking whether CKA would have done it by itself, and not proposed it to a person */
    public record Finding(String workItemId, ActionType type, boolean withoutAsking, double confidence) {}

    /** Newest first. One captured twice is here once, or its second blank list could be filled in after seeing the first. */
    public List<Meeting> meetings(String pipelineId) {
        return meetings(pipelineId, "%");
    }

    public Optional<Meeting> meeting(String pipelineId, UUID chainId) {
        return meetings(pipelineId, chainId.toString()).stream().findFirst();
    }

    private List<Meeting> meetings(String pipelineId, String chainId) {
        var judged = jdbc.query("""
                SELECT m.chain_id, m.title, t.tickets, t.listed_by, t.listed_at
                FROM meeting m LEFT JOIN trial_answer t ON t.chain_id = m.chain_id
                WHERE m.pipeline_id = ? AND m.chain_id LIKE ? AND m.trial = 'JUDGED'
                    AND NOT EXISTS (SELECT 1 FROM meeting first WHERE first.pipeline_id = m.pipeline_id
                        AND first.source_id = m.source_id AND first.trial = 'JUDGED' AND first.chain_id < m.chain_id)
                ORDER BY m.chain_id DESC""", this::meeting, pipelineId, chainId);
        // After that query has ended, because SQLite is given one connection.
        return judged.stream()
                .map(meeting -> meeting.listed() == null
                        ? meeting
                        : new Meeting(
                                meeting.chainId(),
                                meeting.title(),
                                meeting.capturedAt(),
                                meeting.listed(),
                                findings(meeting.chainId())))
                .toList();
    }

    private Meeting meeting(ResultSet row, int n) throws SQLException {
        var chainId = UUID.fromString(row.getString("chain_id"));
        var tickets = row.getString("tickets");
        var listed = tickets == null
                ? null
                : new Listed(
                        json.readValue(tickets, TICKETS),
                        row.getString("listed_by"),
                        Instant.ofEpochMilli(row.getLong("listed_at")));
        return new Meeting(
                chainId,
                row.getString("title"),
                Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(chainId)),
                listed,
                null);
    }

    /** Without the comment a person asked for by linking a mention, which CKA did not find. */
    private List<Finding> findings(UUID chainId) {
        return jdbc.query(
                """
                SELECT a.* FROM action a WHERE a.chain_id = ? AND NOT EXISTS (SELECT 1 FROM unmatched_mention u
                    WHERE u.chain_id = a.chain_id AND a.type = 'COMMENT' AND u.work_item_id = a.work_item_id
                        AND u.excerpt = a.excerpt AND u.confidence = a.confidence)
                ORDER BY a.id""",
                (row, n) -> new Finding(
                        row.getString("work_item_id"),
                        ActionType.valueOf(row.getString("type")),
                        // Or it was already doing so by itself when the mode was switched on.
                        row.getBoolean("held_back")
                                || (row.getString("decided_by") == null && !"PENDING".equals(row.getString("state"))),
                        row.getDouble("confidence")),
                chainId.toString());
    }

    /** @return whether this was the first list for the meeting. A later one is not kept: its writer may have looked */
    public boolean list(UUID chainId, List<String> tickets, String person) {
        return jdbc.update(
                        "INSERT INTO trial_answer (chain_id, tickets, listed_by, listed_at) VALUES (?, ?, ?, ?)"
                                + " ON CONFLICT DO NOTHING",
                        chainId.toString(),
                        json.writeValueAsString(tickets),
                        person,
                        clock.millis())
                > 0;
    }
}
