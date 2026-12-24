package com.cka.provider.eventbus;

import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/**
 * Which events each named subscriber has begun handling, and finished. Never deleted: a person may retry a
 * failed step months later, and what it announces again must still be recognised.
 */
@Component
@RequiredArgsConstructor
class StartedEvents {

    private static final int STARTS_ALLOWED = 2;

    private final JdbcOperations jdbc;
    private final Clock clock;

    /** Records one more start, unless the event has had both of those it is allowed. */
    boolean mayStart(String subscriber, String messageId) {
        return jdbc.update("""
                        INSERT INTO started_event (subscriber, message_id, starts, started_at) VALUES (?, ?, 1, ?)
                        ON CONFLICT (subscriber, message_id) DO UPDATE SET starts = started_event.starts + 1
                        WHERE started_event.starts < ?
                        """, subscriber, messageId, Instant.now(clock).toEpochMilli(), STARTS_ALLOWED) > 0;
    }

    void finished(String subscriber, String messageId) {
        jdbc.update(
                "UPDATE started_event SET finished = 1 WHERE subscriber = ? AND message_id = ?", subscriber, messageId);
    }

    boolean isFinished(String subscriber, String messageId) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM started_event WHERE subscriber = ? AND message_id = ? AND finished = 1",
                        Integer.class,
                        subscriber,
                        messageId)
                .isEmpty();
    }
}
