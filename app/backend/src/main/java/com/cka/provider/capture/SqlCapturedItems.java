package com.cka.provider.capture;

import com.cka.core.PageReference;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
    public boolean alreadyCaptured(String sourceId) {
        var count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM captured_item WHERE pipeline_id = ? AND source_id = ?",
                Integer.class,
                pipelineId,
                sourceId);
        return count != null && count > 0;
    }

    /** The primary key decides between two polls that both read a meeting as new. */
    @Override
    public boolean remember(String sourceId, String title) {
        return jdbc.update(
                        "INSERT INTO captured_item (pipeline_id, source_id, title, captured_at) VALUES (?, ?, ?, ?)"
                                + " ON CONFLICT (pipeline_id, source_id) DO NOTHING",
                        pipelineId,
                        sourceId,
                        title,
                        clock.millis())
                > 0;
    }

    @Override
    public void skip(Map<String, String> titles) {
        titles.forEach((sourceId, title) -> jdbc.update(
                "INSERT INTO captured_item (pipeline_id, source_id, title, captured_at, skipped) VALUES (?, ?, ?, ?, 1)"
                        + " ON CONFLICT (pipeline_id, source_id) DO NOTHING",
                pipelineId,
                sourceId,
                title,
                clock.millis()));
    }

    @Override
    public boolean isSkipped(String sourceId) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM captured_item WHERE pipeline_id = ? AND source_id = ? AND skipped",
                        pipelineId,
                        sourceId)
                .isEmpty();
    }

    @Override
    public void include(Set<String> sourceIds) {
        sourceIds.forEach(sourceId -> jdbc.update(
                "DELETE FROM captured_item WHERE pipeline_id = ? AND source_id = ? AND skipped", pipelineId, sourceId));
    }

    @Override
    public void confirmStored(String sourceId, PageReference page) {
        jdbc.update(
                "UPDATE captured_item SET stored_at = COALESCE(stored_at, ?), page_store = ?, page_id = ?, skipped = 0"
                        + " WHERE pipeline_id = ? AND source_id = ?",
                clock.millis(),
                page.store(),
                page.id(),
                pipelineId,
                sourceId);
    }

    @Override
    public List<StoredCapture> stored() {
        return jdbc.query(
                "SELECT source_id, title, page_store, page_id FROM captured_item"
                        + " WHERE pipeline_id = ? AND page_store IS NOT NULL",
                (row, n) -> new StoredCapture(
                        row.getString("source_id"),
                        row.getString("title"),
                        row.getString("page_store"),
                        row.getString("page_id")),
                pipelineId);
    }

    @Override
    public List<UnstoredCapture> unstored() {
        return jdbc.query(
                "SELECT source_id, title, captured_at FROM captured_item WHERE pipeline_id = ? AND stored_at IS NULL"
                        + " AND NOT skipped",
                (row, n) -> new UnstoredCapture(
                        row.getString("source_id"),
                        row.getString("title"),
                        Instant.ofEpochMilli(row.getLong("captured_at"))),
                pipelineId);
    }

    @Override
    public boolean retry(String sourceId) {
        return jdbc.update(
                        "DELETE FROM captured_item WHERE pipeline_id = ? AND source_id = ? AND stored_at IS NULL"
                                + " AND NOT skipped",
                        pipelineId,
                        sourceId)
                > 0;
    }

    @Override
    public void forget(String sourceId) {
        jdbc.update("DELETE FROM captured_item WHERE pipeline_id = ? AND source_id = ?", pipelineId, sourceId);
    }
}
