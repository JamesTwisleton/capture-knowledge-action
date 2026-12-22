package com.cka.provider.decision;

import com.cka.core.Thresholds;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/** The action thresholds, in the one row {@code V5__action_threshold.sql} seeds. */
@Component
@RequiredArgsConstructor
public class SqlThresholds {

    private final JdbcOperations jdbc;

    /** Read from the database each time, because a person can change them while CKA runs (T23). */
    public Thresholds current() {
        return jdbc.queryForObject(
                "SELECT mention, mention_floor, close FROM action_threshold",
                (row, n) -> Thresholds.builder()
                        .mention(row.getDouble("mention"))
                        .mentionFloor(row.getDouble("mention_floor"))
                        .close(row.getDouble("close"))
                        .build());
    }
}
