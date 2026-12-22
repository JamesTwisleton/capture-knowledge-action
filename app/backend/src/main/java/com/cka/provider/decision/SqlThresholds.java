package com.cka.provider.decision;

import com.cka.core.Thresholds;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/** The action thresholds, one row for each pipeline. */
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
}
