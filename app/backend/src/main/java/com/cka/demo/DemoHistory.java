package com.cka.demo;

import static com.cka.config.PipelineConfiguration.PIPELINE_ID;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.CapturedContent;
import com.cka.core.Decider;
import com.cka.core.Knowledge;
import com.cka.core.Mention;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.event.ActionProposed;
import com.cka.pipeline.AuditTrail;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.SqlCapturedItems;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * A fortnight of invented decisions, enough for CKA to suggest something (T23). They are written the way
 * real ones are, and say everywhere that they are demo data.
 */
@RequiredArgsConstructor
final class DemoHistory {

    /** Who decided, on every screen that says who did. */
    private static final Decider PERSON = Decider.human("Demo data");

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.UK);

    private final JdbcOperations jdbc;
    private final AuditStore audit;
    private final KnowledgeProvider vault;

    /** Suggestions count only the decisions on what the provider in use now has scored. */
    private final Provenance scoredBy;

    void seed(Instant now) {
        for (var meeting : meetings()) {
            seed(meeting, now.minus(Duration.ofDays(meeting.daysAgo())));
        }
    }

    static List<Meeting> meetings() {
        try (var json = DemoHistory.class.getResourceAsStream("/demo/history.json")) {
            return List.of(JsonMapper.shared().readValue(json, Meeting[].class));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void seed(Meeting meeting, Instant at) {
        // A version 7 ID says when its chain began, which is the date a meeting is shown with.
        var chain = new UUID(at.toEpochMilli() << 16 | 0x7000, UUID.randomUUID().getLeastSignificantBits());
        var clock = Clock.fixed(at, ZoneOffset.UTC);
        var triage = new TriageStore(jdbc, clock);
        // It listens to nothing, so it needs no bus.
        var trail = new AuditTrail(audit, null, clock);

        audit.record(AuditEntry.builder()
                .pipelineId(PIPELINE_ID)
                .chainId(chain)
                .step(AuditStep.CONTENT_CAPTURED)
                .recordedAt(at)
                .detail("Demo data, written by the demo's reset. There was no such meeting")
                .decider(Decider.system())
                .build());
        var note = note(meeting, at);
        // Without this, deleting the note in Obsidian would do nothing.
        var captured = new SqlCapturedItems(PIPELINE_ID, jdbc, clock);
        captured.remember(note.content().sourceId(), note.content().title());
        captured.confirmStored(note.content().sourceId(), note.page());
        triage.addNote(PIPELINE_ID, chain, note);
        for (var comment : meeting.comments()) {
            var action = Action.builder()
                    .type(ActionType.COMMENT)
                    .workItemId(String.valueOf(comment.ticket()))
                    .excerpt(comment.said())
                    .confidence(comment.confidence())
                    .threshold(0.9)
                    .decidedBy(scoredBy)
                    .build();
            triage.addAction(PIPELINE_ID, chain, action, ActionState.PENDING, null);
            var id = triage.comment(PIPELINE_ID, chain, action.workItemId())
                    .orElseThrow()
                    .id();
            triage.decide(PIPELINE_ID, id, comment.accepted(), PERSON, false);
            var proposal = new ActionProposed(PIPELINE_ID, chain, action);
            if (comment.accepted()) {
                triage.finish(PIPELINE_ID, id, null);
                trail.accepted(proposal, PERSON);
            } else {
                trail.rejected(proposal, PERSON);
            }
        }
        for (var talk : meeting.unmatched()) {
            triage.addUnmatched(
                    PIPELINE_ID,
                    chain,
                    Mention.builder()
                            .excerpt(talk.said())
                            .confidence(talk.confidence())
                            .scoredBy(scoredBy)
                            .build(),
                    0.5);
            // Open ones come first, and every other one has been dealt with.
            var mention = triage.unmatched(PIPELINE_ID, 1).getFirst();
            var ticket = talk.ticket() == null ? null : String.valueOf(talk.ticket());
            triage.resolve(PIPELINE_ID, mention.id(), ticket, PERSON);
            if (ticket == null) {
                trail.mentionDismissed(PIPELINE_ID, mention, PERSON);
            } else {
                trail.mentionLinked(PIPELINE_ID, mention, ticket, PERSON);
            }
        }
    }

    private Knowledge note(Meeting meeting, Instant at) {
        var content = CapturedContent.builder()
                .title("Demo data: " + meeting.meeting() + ", " + DAY.format(at.atOffset(ZoneOffset.UTC)))
                .contentType("Demo data")
                .sourceUri("https://example.com/demo-data")
                .transcript(Stream.concat(
                                meeting.comments().stream().map(Comment::said),
                                meeting.unmatched().stream().map(Unmatched::said))
                        .collect(Collectors.joining(".\n\n", "", ".")))
                .build();
        var summary = Summary.builder()
                .text("The demo's reset wrote this note. There was no such meeting.")
                .producedBy(new Provenance("demo", "reset"))
                .promptVersion(1)
                .build();
        return Knowledge.builder()
                .page(vault.store(PIPELINE_ID, content, summary))
                .content(content)
                .summary(summary)
                .build();
    }

    record Meeting(String meeting, int daysAgo, List<Comment> comments, List<Unmatched> unmatched) {}

    record Comment(int ticket, double confidence, boolean accepted, String said) {}

    /** @param ticket the one it was linked to, or {@code null} if it was dismissed */
    record Unmatched(Integer ticket, double confidence, String said) {}
}
