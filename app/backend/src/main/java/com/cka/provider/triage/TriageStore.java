package com.cka.provider.triage;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Decider;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.Provenance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

/**
 * The present state of every meeting and of what CKA proposed about it, for people to see and decide
 * on (T15). What happened, and in which order, is the audit chain's job.
 *
 * <p>An event may arrive twice or late, and a meeting cut off by a restart is judged again, perhaps with
 * another answer (T27). So the row that is already there wins, except that an applied action
 * replaces a proposal or a failure nobody has decided on: the comment is on the ticket. So does anything
 * about another tracker's ticket of the same number: nobody can accept or retry the old one now. A person's
 * decision is only ever moved on by {@link #finish}, {@link #retry} and {@link #dismiss}, and of two
 * clicks on one action each of them, like {@link #decide}, lets one succeed.
 */
@Component
@RequiredArgsConstructor
public class TriageStore {

    private final JdbcOperations jdbc;
    private final Clock clock;

    public void addMeeting(String pipelineId, UUID chainId, CapturedContent content) {
        jdbc.update(
                "INSERT INTO meeting (chain_id, pipeline_id, source_id, title, content_type, source_uri)"
                        + " VALUES (?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT DO NOTHING",
                chainId.toString(),
                pipelineId,
                content.sourceId(),
                content.title(),
                content.contentType(),
                content.sourceUri());
    }

    /** The meeting's note is written. Adds the meeting too, in case this arrives first. */
    public void addNote(String pipelineId, UUID chainId, Knowledge knowledge) {
        addMeeting(pipelineId, chainId, knowledge.content());
        // The latest, because a repeated step writes a second note and announces that one.
        jdbc.update(
                "UPDATE meeting SET page_store = ?, page_id = ?, page_location = ? WHERE chain_id = ?",
                knowledge.page().store(),
                knowledge.page().id(),
                knowledge.page().location(),
                chainId.toString());
    }

    /** @param error what went wrong, or {@code null} unless it failed */
    public void addAction(String pipelineId, UUID chainId, Action action, ActionState state, String error) {
        // About another tracker's ticket of this number, so nobody can accept or retry it now. Not edited: a page
        // that still shows it would accept the new one, which nobody has read.
        jdbc.update(
                "DELETE FROM action WHERE chain_id = ? AND work_item_id = ? AND type = ? AND tracker <> ?"
                        + " AND decided_by IS NULL AND state IN ('PENDING', 'FAILED')",
                chainId.toString(),
                action.workItemId(),
                action.type().name(),
                action.tracker());
        jdbc.update(
                """
                INSERT INTO action (pipeline_id, chain_id, work_item_id, type, excerpt, confidence, threshold,
                    provider, model, created_at, state, error, tracker)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (chain_id, work_item_id, type) DO UPDATE SET
                    state = excluded.state, error = NULL, excerpt = excluded.excerpt,
                    confidence = excluded.confidence, threshold = excluded.threshold,
                    provider = excluded.provider, model = excluded.model, tracker = excluded.tracker
                WHERE excluded.state = 'APPLIED' AND action.state IN ('PENDING', 'FAILED')
                    AND action.decided_by IS NULL""",
                pipelineId,
                chainId.toString(),
                action.workItemId(),
                action.type().name(),
                action.excerpt(),
                action.confidence(),
                action.threshold(),
                action.decidedBy().provider(),
                action.decidedBy().model(),
                now(),
                state.name(),
                error,
                action.tracker());
    }

    /**
     * One found again was found in the tracker CKA uses now, so it can be linked there.
     *
     * @param threshold the mention floor its confidence was compared with
     */
    public void addUnmatched(String pipelineId, UUID chainId, Mention mention, double threshold) {
        jdbc.update(
                """
                INSERT INTO unmatched_mention (pipeline_id, chain_id, excerpt, confidence, threshold, provider,
                    model, found_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (chain_id, excerpt) DO UPDATE SET found_at = excluded.found_at WHERE state = 'OPEN'""",
                pipelineId,
                chainId.toString(),
                mention.excerpt(),
                mention.confidence(),
                threshold,
                mention.scoredBy().provider(),
                mention.scoredBy().model(),
                now());
    }

    /**
     * Records a decision, if the action still waits for one.
     *
     * @param inBulk whether one click decided this and others. T23 learns from single decisions only
     * @return whether this call decided it. If not, somebody already had, or there is no such action
     */
    public boolean decide(String pipelineId, long actionId, boolean accept, Decider by, boolean inBulk) {
        return jdbc.update(
                        """
                        UPDATE action SET state = ?, decided_by = ?, decided_by_assistant = ?, decided_at = ?,
                            decided_in_bulk = ?
                        WHERE pipeline_id = ? AND id = ? AND state = 'PENDING'""",
                        (accept ? ActionState.ACCEPTED : ActionState.REJECTED).name(),
                        by.inWords(),
                        by.isAssistant(),
                        now(),
                        inBulk ? 1 : 0,
                        pipelineId,
                        actionId)
                > 0;
    }

    /**
     * Records what a person said an unmatched mention was, if nobody has yet.
     *
     * @param workItemId the ticket it is linked to, or {@code null} to dismiss it
     * @return whether this call decided it
     */
    public boolean resolve(String pipelineId, long mentionId, String workItemId, Decider by) {
        return jdbc.update(
                        """
                        UPDATE unmatched_mention SET state = ?, work_item_id = ?, decided_by = ?,
                            decided_by_assistant = ?, decided_at = ?
                        WHERE pipeline_id = ? AND id = ? AND state = 'OPEN'""",
                        workItemId == null ? "DISMISSED" : "LINKED",
                        workItemId,
                        by.inWords(),
                        by.isAssistant(),
                        now(),
                        pipelineId,
                        mentionId)
                > 0;
    }

    /**
     * Adds the comment a person asked for by linking a mention: already accepted, so it was never a proposal.
     *
     * @return whether it was added. If not, this meeting already has a comment for that ticket, in any state
     */
    public boolean addLinked(
            String pipelineId, UnmatchedMention mention, String workItemId, Decider by, String tracker) {
        return jdbc.update(
                        """
                        INSERT INTO action (pipeline_id, chain_id, work_item_id, type, excerpt, confidence, threshold,
                            provider, model, created_at, state, decided_by, decided_by_assistant, decided_at,
                            decided_in_bulk, tracker)
                        VALUES (?, ?, ?, 'COMMENT', ?, ?, ?, ?, ?, ?, 'ACCEPTED', ?, ?, ?, 0, ?)
                        ON CONFLICT (chain_id, work_item_id, type) DO NOTHING""",
                        pipelineId,
                        mention.chainId().toString(),
                        workItemId,
                        mention.excerpt(),
                        mention.confidence(),
                        mention.threshold(),
                        mention.scoredBy().provider(),
                        mention.scoredBy().model(),
                        now(),
                        by.inWords(),
                        by.isAssistant(),
                        now(),
                        tracker)
                > 0;
    }

    /** Which tracker an action's ticket is in, or empty if it was recorded before CKA kept that. */
    public Optional<String> tracker(long actionId) {
        return jdbc.queryForList("SELECT tracker FROM action WHERE id = ?", String.class, actionId).stream()
                .filter(Objects::nonNull)
                .findFirst();
    }

    /**
     * Records how an accepted action went. Nothing happens to one that was not waiting for that.
     *
     * @param error what went wrong, or {@code null} if it was applied
     * @return whether it was waiting for that
     */
    public boolean finish(String pipelineId, long actionId, String error) {
        return jdbc.update(
                        "UPDATE action SET state = ?, error = ? WHERE pipeline_id = ? AND id = ? AND state = 'ACCEPTED'",
                        (error == null ? ActionState.APPLIED : ActionState.FAILED).name(),
                        error,
                        pipelineId,
                        actionId)
                > 0;
    }

    /**
     * Puts a failed action back to {@code ACCEPTED}, to be carried out again. Who decided on it stays as it
     * was: a retry is not a second approval.
     *
     * @return whether this call did. If not, it had not failed, or somebody already had
     */
    public boolean retry(String pipelineId, long actionId) {
        return jdbc.update("""
                        UPDATE action SET state = 'ACCEPTED', error = NULL
                        WHERE pipeline_id = ? AND id = ? AND state = 'FAILED'""", pipelineId, actionId) > 0;
    }

    /** Gives a failed action up, keeping its error. @return as for {@link #retry} */
    public boolean dismiss(String pipelineId, long actionId) {
        return jdbc.update(
                        "UPDATE action SET state = 'DISMISSED' WHERE pipeline_id = ? AND id = ? AND state = 'FAILED'",
                        pipelineId,
                        actionId)
                > 0;
    }

    /**
     * Whether somebody rejected this action on this meeting, or gave it up after it failed. A meeting captured
     * again has a new chain. Its source ID is new too if it has no date and somebody moved its files, so one with the same
     * title counts as well: better to ask about another meeting than to post what somebody refused. An
     * approval in this chain is the later answer, also if carrying it out failed.
     */
    public boolean turnedDown(String pipelineId, UUID chainId, CapturedContent meeting, Action action) {
        return jdbc.queryForObject(
                """
                SELECT EXISTS (SELECT 1 FROM action a LEFT JOIN meeting m ON m.chain_id = a.chain_id
                    WHERE a.pipeline_id = ? AND a.work_item_id = ? AND a.type = ?
                        AND a.state IN ('REJECTED', 'DISMISSED')
                        AND (a.chain_id = ? OR m.source_id = ? OR m.title = ?)
                        AND NOT EXISTS (SELECT 1 FROM action own
                            WHERE own.chain_id = ? AND own.work_item_id = a.work_item_id AND own.type = a.type
                                AND (own.state IN ('ACCEPTED', 'APPLIED')
                                    OR (own.state = 'FAILED' AND own.decided_by IS NOT NULL))))""",
                Boolean.class,
                pipelineId,
                action.workItemId(),
                action.type().name(),
                chainId.toString(),
                meeting.sourceId(),
                meeting.title(),
                chainId.toString());
    }

    /** What a comment says about a meeting besides its title: which one it was, and where its notes are. */
    public record Noted(String sourceId, String pageLocation) {}

    /** Empty if its notes are not written, or CKA could not record that. */
    public Optional<Noted> noted(UUID chainId) {
        return jdbc
                .query(
                        "SELECT source_id, page_location FROM meeting WHERE chain_id = ? AND page_location IS NOT NULL",
                        (row, n) -> new Noted(row.getString("source_id"), row.getString("page_location")),
                        chainId.toString())
                .stream()
                .findFirst();
    }

    /**
     * Where a meeting's note is, and what it must be about.
     *
     * @param store {@code null} for a note written before T24
     */
    public record Page(UUID chainId, String store, String id, String title) {}

    /**
     * The meetings whose note was written, newest first. One is left out if a later one was written in its
     * place: before T24 a note's ID was its file name, which a deleted note leaves free for the next.
     */
    public List<Page> pages(String pipelineId) {
        return jdbc.query(
                """
                SELECT m.chain_id, m.page_store, m.page_id, m.title FROM meeting m
                WHERE m.pipeline_id = ? AND m.page_id IS NOT NULL
                    AND NOT EXISTS (SELECT 1 FROM meeting later
                        WHERE later.page_id = m.page_id AND later.page_store IS m.page_store
                            AND later.chain_id > m.chain_id)
                ORDER BY m.chain_id DESC""",
                (row, n) -> new Page(
                        UUID.fromString(row.getString("chain_id")),
                        row.getString("page_store"),
                        row.getString("page_id"),
                        row.getString("title")),
                pipelineId);
    }

    /** Empty if there is no such meeting, or {@link #pages} leaves it out. */
    public Optional<Page> page(String pipelineId, UUID chainId) {
        return pages(pipelineId).stream()
                .filter(page -> page.chainId().equals(chainId))
                .findFirst();
    }

    /**
     * Newest first. A meeting captured again has a new chain, so an attempt that never got its note is
     * left out once there is a later one: it would look stuck for ever. One from before T24 is known only by
     * its title.
     */
    public List<TriagedMeeting> meetings(String pipelineId, int limit) {
        return jdbc.query(
                """
                SELECT m.*,
                    (SELECT COUNT(*) FROM action a WHERE a.chain_id = m.chain_id AND a.state = 'PENDING') AS pending,
                    (SELECT COUNT(*) FROM action a WHERE a.chain_id = m.chain_id AND a.state = 'APPLIED') AS applied,
                    (SELECT COUNT(*) FROM action a WHERE a.chain_id = m.chain_id AND a.state = 'FAILED') AS failed,
                    (SELECT COUNT(*) FROM action a WHERE a.chain_id = m.chain_id AND a.state = 'REJECTED') AS rejected,
                    (SELECT COUNT(*) FROM unmatched_mention u WHERE u.chain_id = m.chain_id AND u.state = 'OPEN')
                        AS unmatched
                FROM meeting m WHERE m.pipeline_id = ?
                    AND (m.page_id IS NOT NULL OR NOT EXISTS (SELECT 1 FROM meeting later
                        WHERE later.pipeline_id = m.pipeline_id AND m.source_id IN (later.source_id, later.title)
                            AND later.chain_id > m.chain_id))
                ORDER BY m.chain_id DESC LIMIT ?""",
                (row, n) -> {
                    var chainId = UUID.fromString(row.getString("chain_id"));
                    return new TriagedMeeting(
                            chainId,
                            row.getString("title"),
                            row.getString("content_type"),
                            row.getString("source_uri"),
                            Instant.ofEpochMilli(ChainId.capturedAtEpochMilli(chainId)),
                            row.getString("page_id") == null
                                    ? TriagedMeeting.State.SUMMARISING
                                    : TriagedMeeting.State.STORED,
                            new TriagedMeeting.Counts(
                                    row.getInt("pending"),
                                    row.getInt("applied"),
                                    row.getInt("failed"),
                                    row.getInt("rejected")),
                            row.getInt("unmatched"));
                },
                pipelineId,
                limit);
    }

    /**
     * Newest first.
     *
     * @param state only these, or {@code null} for all
     */
    public List<TriagedAction> actions(String pipelineId, ActionState state, int limit) {
        var wanted = state == null ? null : state.name();
        return jdbc.query("""
                SELECT a.*, m.title FROM action a LEFT JOIN meeting m ON m.chain_id = a.chain_id
                WHERE a.pipeline_id = ? AND (? IS NULL OR a.state = ?) ORDER BY a.id DESC LIMIT ?""", TriageStore::toAction, pipelineId, wanted, wanted, limit);
    }

    public Optional<TriagedAction> action(String pipelineId, long actionId) {
        return jdbc.query("""
                        SELECT a.*, m.title FROM action a LEFT JOIN meeting m ON m.chain_id = a.chain_id
                        WHERE a.pipeline_id = ? AND a.id = ?""", TriageStore::toAction, pipelineId, actionId).stream()
                .findFirst();
    }

    /** This meeting's comment on a ticket, whatever its state. */
    public Optional<TriagedAction> comment(String pipelineId, UUID chainId, String workItemId) {
        return jdbc.query("""
                        SELECT a.*, m.title FROM action a LEFT JOIN meeting m ON m.chain_id = a.chain_id
                        WHERE a.pipeline_id = ? AND a.chain_id = ? AND a.work_item_id = ? AND a.type = 'COMMENT'""", TriageStore::toAction, pipelineId, chainId.toString(), workItemId).stream()
                .findFirst();
    }

    private static TriagedAction toAction(ResultSet row, int n) throws SQLException {
        var decidedBy = row.getString("decided_by");
        var state = ActionState.valueOf(row.getString("state"));
        return new TriagedAction(
                row.getLong("id"),
                UUID.fromString(row.getString("chain_id")),
                row.getString("title"),
                ActionType.valueOf(row.getString("type")),
                row.getString("work_item_id"),
                row.getString("excerpt"),
                row.getDouble("confidence"),
                row.getDouble("threshold"),
                row.getString("provider"),
                row.getString("model"),
                Instant.ofEpochMilli(row.getLong("created_at")),
                state,
                row.getString("error"),
                decidedBy,
                decidedBy == null ? null : Instant.ofEpochMilli(row.getLong("decided_at")),
                state == ActionState.FAILED ? "No other provider is set up for this repository" : null);
    }

    /** The open ones first, so that the limit never hides one behind those dealt with; then newest first. */
    public List<UnmatchedMention> unmatched(String pipelineId, int limit) {
        return jdbc.query("""
                SELECT u.*, m.title FROM unmatched_mention u LEFT JOIN meeting m ON m.chain_id = u.chain_id
                WHERE u.pipeline_id = ? ORDER BY u.state = 'OPEN' DESC, u.id DESC LIMIT ?""", TriageStore::toMention, pipelineId, limit);
    }

    public Optional<UnmatchedMention> mention(String pipelineId, long mentionId) {
        return jdbc.query("""
                        SELECT u.*, m.title FROM unmatched_mention u LEFT JOIN meeting m ON m.chain_id = u.chain_id
                        WHERE u.pipeline_id = ? AND u.id = ?""", TriageStore::toMention, pipelineId, mentionId).stream()
                .findFirst();
    }

    private static UnmatchedMention toMention(ResultSet row, int n) throws SQLException {
        return new UnmatchedMention(
                row.getLong("id"),
                UUID.fromString(row.getString("chain_id")),
                row.getString("title"),
                row.getString("excerpt"),
                row.getDouble("confidence"),
                Instant.ofEpochMilli(row.getLong("found_at")),
                row.getString("state"),
                row.getString("work_item_id"),
                row.getString("decided_by"),
                new Provenance(row.getString("provider"), row.getString("model")),
                row.getDouble("threshold"));
    }

    private long now() {
        return clock.millis();
    }
}
