package com.cka.provider.eventbus;

import com.cka.core.CapturedContent;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.provider.decision.DecisionFailedException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.support.converter.AbstractJavaTypeMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The steps CKA could not finish, each with its event, kept until a person retries or dismisses it (T17).
 *
 * <p>Every change checks the state in the {@code UPDATE} itself, so of two retries one runs.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FailedEvents {

    private static final JsonMapper JSON = new JsonMapper();
    private static final Map<String, Class<?>> TYPES = Arrays.stream(PipelineEvent.class.getPermittedSubclasses())
            .collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    private final JdbcOperations jdbc;
    private final Clock clock;

    /** Keeps a failed step. Nothing happens if this message is known already, or another copy of it was handled. */
    public void add(String subscriber, Message message, Throwable error) {
        var properties = message.getMessageProperties();
        // As text, because one published by hand may hold anything.
        var header = properties.getHeaders().get(AbstractJavaTypeMapper.DEFAULT_CLASSID_FIELD_NAME);
        var type = header == null ? null : header.toString();
        var event = read(type, message.getBody());
        // One published from outside CKA may have none.
        var id = Objects.requireNonNullElseGet(
                properties.getMessageId(),
                () -> UUID.nameUUIDFromBytes(message.getBody()).toString());
        untilWritten(() -> jdbc.update(
                """
                INSERT INTO failed_event (pipeline_id, chain_id, source_id, title, subscriber, message_id, type, body,
                    unsent_type, unsent_body, error, decision_failed, failed_at, state)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'FAILED'
                WHERE NOT EXISTS (SELECT 1 FROM started_event WHERE subscriber = ? AND message_id = ? AND finished = 1)
                ON CONFLICT (subscriber, message_id) DO NOTHING""",
                event.map(PipelineEvent::pipelineId).orElse(null),
                event.map(PipelineEvent::chainId).map(UUID::toString).orElse(null),
                event.flatMap(FailedEvents::content)
                        .map(CapturedContent::sourceId)
                        .orElse(null),
                event.flatMap(FailedEvents::content).map(CapturedContent::title).orElse(null),
                subscriber,
                id,
                type,
                message.getBody(),
                unsentType(error),
                unsentBody(error),
                reason(error),
                error instanceof DecisionFailedException,
                now(),
                subscriber,
                id));
    }

    /** Starts it again. @return whether this call did. If not, it had not failed, or somebody already had */
    public boolean claim(long id) {
        return jdbc.update("UPDATE failed_event SET state = 'RETRYING' WHERE id = ? AND state = 'FAILED'", id) > 0;
    }

    /** It worked this time. The copy of the meeting goes. */
    public void done(long id) {
        untilWritten(() -> end(FailedEvent.State.DONE, "id = ? AND state = 'RETRYING'", id));
    }

    /** As {@link #done(long)}, or a failure that was listed while another copy of its event was being handled. */
    void done(String subscriber, String messageId) {
        end(
                FailedEvent.State.DONE,
                "subscriber = ? AND message_id = ? AND state IN ('FAILED', 'RETRYING')",
                subscriber,
                messageId);
    }

    /** Gives it up. The copy of the meeting goes. @return as for {@link #claim} */
    public boolean dismiss(long id) {
        return end(FailedEvent.State.DISMISSED, "id = ? AND state = 'FAILED'", id);
    }

    private boolean end(FailedEvent.State state, String which, Object... values) {
        return jdbc.update(
                        "UPDATE failed_event SET body = NULL, unsent_type = NULL, unsent_body = NULL, state = '" + state
                                + "' WHERE " + which,
                        values)
                > 0;
    }

    /** It failed again. What an earlier try had made and could not hand on is kept. */
    public void failedAgain(long id, Throwable error) {
        untilWritten(() -> jdbc.update(
                """
                UPDATE failed_event SET state = 'FAILED', error = ?, decision_failed = ?, failed_at = ?,
                    unsent_type = COALESCE(?, unsent_type), unsent_body = COALESCE(?, unsent_body)
                WHERE id = ? AND state = 'RETRYING'""",
                reason(error),
                error instanceof DecisionFailedException,
                now(),
                unsentType(error),
                unsentBody(error),
                id));
    }

    /** Waits for a locked database. Otherwise what a step had made is lost, or a row is left as RETRYING for good. */
    private static void untilWritten(Runnable write) {
        while (true) {
            try {
                write.run();
                return;
            } catch (DataAccessException e) {
                log.warn("Could not save how a step ended, so CKA tries again: {}", e.getMessage());
                try {
                    Thread.sleep(2_000);
                } catch (InterruptedException stopping) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** For startup: whatever was being done again when CKA stopped. */
    public void failInterrupted(String error) {
        jdbc.update("UPDATE failed_event SET state = 'FAILED', error = ? WHERE state = 'RETRYING'", error);
    }

    /** Those waiting for a person or being done again, newest first. One that cannot be read is in every list. */
    public List<FailedEvent> open(String pipelineId) {
        return select("(f.pipeline_id = ? OR f.pipeline_id IS NULL) AND f.state IN ('FAILED', 'RETRYING')", pipelineId);
    }

    /** How many each subscriber has in {@link #open}, over every pipeline. One with none is left out. */
    public Map<String, Long> countOpen() {
        return jdbc
                .query(
                        "SELECT subscriber, count(*) FROM failed_event WHERE state IN ('FAILED', 'RETRYING')"
                                + " GROUP BY subscriber",
                        (row, _) -> Map.entry(row.getString(1), row.getLong(2)))
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public Optional<FailedEvent> find(String pipelineId, long id) {
        return select("(f.pipeline_id = ? OR f.pipeline_id IS NULL) AND f.id = ?", pipelineId, id).stream()
                .findFirst();
    }

    Optional<FailedEvent> find(String subscriber, String messageId) {
        return select("f.subscriber = ? AND f.message_id = ?", subscriber, messageId).stream()
                .findFirst();
    }

    /** What the step was given. Empty if it cannot be read, or is no longer kept. */
    public Optional<PipelineEvent> event(long id) {
        return read(id, "type", "body");
    }

    /** What the step had made and could not hand on. */
    public Optional<PipelineEvent> unsent(long id) {
        return read(id, "unsent_type", "unsent_body");
    }

    private Optional<PipelineEvent> read(long id, String type, String body) {
        return jdbc
                .query(
                        "SELECT " + type + ", " + body + " FROM failed_event WHERE id = ?",
                        (row, _) -> read(row.getString(1), row.getBytes(2)),
                        id)
                .stream()
                .flatMap(Optional::stream)
                .findFirst();
    }

    private static Optional<PipelineEvent> read(String type, byte[] body) {
        if (type == null || body == null || !TYPES.containsKey(type)) {
            return Optional.empty();
        }
        try {
            return Optional.of((PipelineEvent) JSON.readValue(body, TYPES.get(type)));
        } catch (RuntimeException e) {
            return Optional.empty(); // Written by a version whose events looked different.
        }
    }

    private List<FailedEvent> select(String where, Object... values) {
        return jdbc.query(
                "SELECT f.*, COALESCE(f.title, m.title) AS meeting, COALESCE(f.source_id, m.source_id) AS source"
                        + " FROM failed_event f"
                        + " LEFT JOIN meeting m ON m.chain_id = f.chain_id WHERE " + where + " ORDER BY f.id DESC",
                FailedEvents::toFailedEvent,
                values);
    }

    private static FailedEvent toFailedEvent(ResultSet row, int n) throws SQLException {
        var chainId = row.getString("chain_id");
        return new FailedEvent(
                row.getLong("id"),
                chainId == null ? null : UUID.fromString(chainId),
                row.getString("source"),
                row.getString("meeting"),
                row.getString("subscriber"),
                row.getString("error"),
                row.getBoolean("decision_failed"),
                Instant.ofEpochMilli(row.getLong("failed_at")),
                FailedEvent.State.valueOf(row.getString("state")));
    }

    private static Optional<CapturedContent> content(PipelineEvent event) {
        return switch (event) {
            case ContentCaptured e -> Optional.of(e.content());
            case ContentSummarised e -> Optional.of(e.content());
            case KnowledgeStored e -> Optional.of(e.knowledge().content());
            default -> Optional.empty();
        };
    }

    private static String unsentType(Throwable error) {
        return error instanceof EventBus.HandoverException e
                ? e.event().getClass().getSimpleName()
                : null;
    }

    private static byte[] unsentBody(Throwable error) {
        return error instanceof EventBus.HandoverException e ? JSON.writeValueAsBytes(e.event()) : null;
    }

    private static String reason(Throwable error) {
        return Objects.requireNonNullElse(error.getMessage(), error.toString());
    }

    private long now() {
        return Instant.now(clock).toEpochMilli();
    }
}
