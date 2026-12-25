package com.cka.provider.capture;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * What has been captured, on the shared SQL layer from T10 — so it survives the restart that
 * Spring DevTools performs on every class change, which is what made an in-memory set useless.
 *
 * <p>Plain SQL rather than Spring Data JDBC, unlike the audit and prompt stores. Those map rows
 * to records a consumer reads back; this one answers one question and writes one row, and a
 * repository, an entity and an {@code @Id} to express that would be three files saying what two
 * statements say.
 *
 * <p>One of these for each pipeline, so nothing that uses it can reach another pipeline's meetings.
 */
@RequiredArgsConstructor
public class SqlCapturedItems implements CapturedItems {

    private final String pipelineId;
    private final JdbcOperations jdbc;
    private final Clock clock;

    @Override
    public void skip(Set<String> titles) {
        titles.forEach(title -> jdbc.update(
                "INSERT INTO captured_item (pipeline_id, title, captured_at, skipped) VALUES (?, ?, ?, 1)"
                        + " ON CONFLICT (pipeline_id, title) DO NOTHING",
                pipelineId,
                title,
                Instant.now(clock).toEpochMilli()));
    }

    @Override
    public void include(Set<String> titles) {
        titles.forEach(title -> jdbc.update(
                "DELETE FROM captured_item WHERE pipeline_id = ? AND title = ? AND skipped", pipelineId, title));
    }

    @Override
    public Set<String> allTitles() {
        return Set.copyOf(jdbc.queryForList(
                "SELECT title FROM captured_item WHERE pipeline_id = ? AND NOT skipped", String.class, pipelineId));
    }

    /** Only the first sighting is kept, so {@code stored_at} says when the note appeared. */
    @Override
    public void confirmStored(String title) {
        jdbc.update(
                "UPDATE captured_item SET stored_at = ? WHERE pipeline_id = ? AND title = ? AND stored_at IS NULL",
                Instant.now(clock).toEpochMilli(),
                pipelineId,
                title);
    }

    @Override
    public Set<String> confirmedStored() {
        return Set.copyOf(jdbc.queryForList(
                "SELECT title FROM captured_item WHERE pipeline_id = ? AND stored_at IS NOT NULL",
                String.class,
                pipelineId));
    }

    @Override
    public List<UnstoredCapture> unstored() {
        return jdbc.query(
                "SELECT title, captured_at FROM captured_item WHERE pipeline_id = ? AND stored_at IS NULL AND NOT skipped",
                (row, n) ->
                        new UnstoredCapture(row.getString("title"), Instant.ofEpochMilli(row.getLong("captured_at"))),
                pipelineId);
    }

    @Override
    public boolean retry(String title) {
        return jdbc.update(
                        "DELETE FROM captured_item WHERE pipeline_id = ? AND title = ? AND stored_at IS NULL AND NOT skipped",
                        pipelineId,
                        title)
                > 0;
    }

    @Override
    public void forget(String title) {
        jdbc.update("DELETE FROM captured_item WHERE pipeline_id = ? AND title = ?", pipelineId, title);
    }

    @Override
    public boolean alreadyCaptured(String title) {
        var count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM captured_item WHERE pipeline_id = ? AND title = ?",
                Integer.class,
                pipelineId,
                title);
        return count != null && count > 0;
    }

    /** The primary key decides between two polls that both read a title as new. */
    @Override
    public boolean remember(String title) {
        return jdbc.update(
                        "INSERT INTO captured_item (pipeline_id, title, captured_at) VALUES (?, ?, ?)"
                                + " ON CONFLICT (pipeline_id, title) DO NOTHING",
                        pipelineId,
                        title,
                        Instant.now(clock).toEpochMilli())
                > 0;
    }
}
