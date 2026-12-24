package com.cka.provider.decision;

import com.cka.core.Thresholds;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/** The action thresholds, one row for each pipeline. Only {@code CalibrationService} moves one. */
@Component
@RequiredArgsConstructor
public class SqlThresholds {

    private final JdbcOperations jdbc;

    /** Read from the database each time, because a person can change them while CKA runs (T23). */
    public Thresholds current(String pipelineId) {
        return jdbc.queryForObject(
                "SELECT mention, mention_floor, close FROM action_threshold WHERE pipeline_id = ?",
                (row, n) -> Thresholds.builder()
                        .mention(row.getDouble("mention"))
                        .mentionFloor(row.getDouble("mention_floor"))
                        .close(row.getDouble("close"))
                        .build(),
                pipelineId);
    }

    public LastMoved lastMoved(String pipelineId) {
        return jdbc.queryForObject(
                "SELECT mention_moved_at, mention_floor_moved_at FROM action_threshold WHERE pipeline_id = ?",
                // A null reads as 0, which is EPOCH.
                (row, n) -> new LastMoved(
                        Instant.ofEpochMilli(row.getLong("mention_moved_at")),
                        Instant.ofEpochMilli(row.getLong("mention_floor_moved_at"))),
                pipelineId);
    }

    /**
     * Moves one line, if it is still at {@code from} and stays on its own side of the other. Checked in
     * the {@code UPDATE}, so that two people moving lines at once cannot cross them.
     *
     * @return whether it moved
     */
    public boolean move(String pipelineId, Line line, double from, double to, Instant at) {
        var sql = switch (line) {
            case MENTION -> """
                        UPDATE action_threshold SET mention = ?, mention_moved_at = ?
                        WHERE pipeline_id = ? AND mention = ? AND mention_floor < ?""";
            case MENTION_FLOOR -> """
                        UPDATE action_threshold SET mention_floor = ?, mention_floor_moved_at = ?
                        WHERE pipeline_id = ? AND mention_floor = ? AND mention > ?""";
        };
        return jdbc.update(sql, to, at.toEpochMilli(), pipelineId, from, to) > 0;
    }

    /** The lines a person can move. */
    public enum Line {
        MENTION,
        MENTION_FLOOR
    }

    /** When a person last moved each line, or {@link Instant#EPOCH} if nobody has. */
    public record LastMoved(Instant mention, Instant mentionFloor) {}
}
