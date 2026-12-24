package com.cka.provider.triage;

import com.cka.core.Provenance;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/** What people said about each score, and never what an assistant did, read back for calibration (T23). It changes nothing. */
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

    /** @param real the person said the ticket was meant: accepted, or linked */
    public record Verdict(
            boolean real,
            boolean inBulk,
            double confidence,
            double threshold,
            Instant decidedAt,
            Provenance scoredBy) {}
}
