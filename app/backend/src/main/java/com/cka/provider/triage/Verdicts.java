package com.cka.provider.triage;

import com.cka.core.Provenance;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/**
 * What people said about each score, read back for calibration (T23). It changes nothing. Suggestions never count
 * what an assistant answered; a look at what lies between two scores counts everything.
 */
@Component
@RequiredArgsConstructor
public class Verdicts {

    private final JdbcOperations jdbc;

    /** Proposed comments that a person accepted or rejected. Whether it could then be posted does not matter. */
    public List<Verdict> onComments(String pipelineId, Instant since) {
        return read("""
                SELECT state <> 'REJECTED' AS real, decided_in_bulk, confidence, threshold, decided_at, provider, model
                FROM action WHERE pipeline_id = ? AND decided_at >= ? AND type = 'COMMENT'
                    AND decided_by_assistant = 0""", pipelineId, since);
    }

    /** Unmatched mentions that a person linked or dismissed. */
    public List<Verdict> onUnmatched(String pipelineId, Instant since) {
        return read("""
                SELECT state = 'LINKED' AS real, 0 AS decided_in_bulk, confidence, threshold, decided_at, provider, model
                FROM unmatched_mention WHERE pipeline_id = ? AND decided_at >= ? AND decided_by_assistant = 0""", pipelineId, since);
    }

    /**
     * Who scored the latest meeting that anything was found in: the nearest thing to "the model in use",
     * which only an answer names. The chain ID gives the order, because it starts with the time of capture.
     * A comment made by linking is newer than its score, so its own time would not do.
     */
    public Optional<Provenance> latestScorer(String pipelineId) {
        return jdbc
                .query(
                        """
                        SELECT provider, model FROM (
                            SELECT chain_id, provider, model FROM action WHERE pipeline_id = ?
                            UNION ALL
                            SELECT chain_id, provider, model FROM unmatched_mention WHERE pipeline_id = ?)
                        ORDER BY chain_id DESC LIMIT 1""",
                        (row, n) -> new Provenance(row.getString("provider"), row.getString("model")),
                        pipelineId,
                        pipelineId)
                .stream()
                .findFirst();
    }

    /**
     * The comments that scored from {@code low} up to {@code high}, by what became of them. Without those made by
     * linking a mention, which carry its score and its floor: the mention is counted instead.
     */
    public Comments commentsBetween(String pipelineId, Instant since, double low, double high) {
        return jdbc.queryForObject(
                """
                        SELECT total(decided_by IS NOT NULL AND state <> 'REJECTED') AS accepted,
                            total(decided_by IS NOT NULL AND state = 'REJECTED') AS rejected,
                            total(decided_by IS NULL AND state = 'PENDING') AS waiting,
                            total(decided_by IS NULL AND state <> 'PENDING') AS automatic
                        FROM action WHERE pipeline_id = ? AND created_at >= ? AND type = 'COMMENT'
                            AND confidence >= ? AND confidence < ?
                            AND NOT EXISTS (SELECT 1 FROM unmatched_mention m WHERE m.chain_id = action.chain_id
                                AND m.work_item_id = action.work_item_id AND m.threshold = action.threshold)""",
                (row, n) -> new Comments(
                        row.getInt("accepted"), row.getInt("rejected"), row.getInt("waiting"), row.getInt("automatic")),
                pipelineId,
                since.toEpochMilli(),
                low,
                high);
    }

    /** The mentions of no known ticket that scored from {@code low} up to {@code high}. */
    public Mentions mentionsBetween(String pipelineId, Instant since, double low, double high) {
        return jdbc.queryForObject(
                """
                        SELECT total(state = 'LINKED') AS linked, total(state = 'DISMISSED') AS dismissed,
                            total(state = 'OPEN') AS open
                        FROM unmatched_mention WHERE pipeline_id = ? AND found_at >= ?
                            AND confidence >= ? AND confidence < ?""",
                (row, n) -> new Mentions(row.getInt("linked"), row.getInt("dismissed"), row.getInt("open")),
                pipelineId,
                since.toEpochMilli(),
                low,
                high);
    }

    private List<Verdict> read(String sql, String pipelineId, Instant since) {
        return jdbc.query(
                sql,
                (row, n) -> new Verdict(
                        row.getBoolean("real"),
                        row.getBoolean("decided_in_bulk"),
                        row.getDouble("confidence"),
                        row.getDouble("threshold"),
                        Instant.ofEpochMilli(row.getLong("decided_at")),
                        new Provenance(row.getString("provider"), row.getString("model"))),
                pipelineId,
                since.toEpochMilli());
    }

    /** @param automatic posted without asking anybody, or failed to be */
    public record Comments(int accepted, int rejected, int waiting, int automatic) {}

    public record Mentions(int linked, int dismissed, int open) {}

    /** @param real the person said the ticket was meant: accepted, or linked */
    public record Verdict(
            boolean real,
            boolean inBulk,
            double confidence,
            double threshold,
            Instant decidedAt,
            Provenance scoredBy) {}
}
