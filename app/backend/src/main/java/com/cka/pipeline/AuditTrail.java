package com.cka.pipeline;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.ChainId;
import com.cka.core.Decider;
import com.cka.core.Mention;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.decision.SqlThresholds;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.eventbus.FailedEvent;
import com.cka.provider.triage.UnmatchedMention;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;

/**
 * The audit service (PRD 9.1): the one thing that writes the action decision chain, and the only
 * place that decides how a step is phrased and what it carries.
 *
 * <p>Most of the chain arrives as events, so it is a sink on the bus — nothing waits for it, and
 * no stage knows it is there. Some steps have no event, because no stage is waiting on them:
 * {@link AuditStep} says which. Those are the methods below, and a caller reaches for one
 * instead of building an entry, passing the event or the mention it is handling so that the entry lands
 * in the right chain and pipeline: that is T14's answer to the question T10 left open. Writing the
 * store directly was fine while an entry was three fields; now that it is wider, two writers
 * would be two vocabularies, and the one that forgot the action type would silently cost the
 * trust ramp its data (PRD 9.2).
 *
 * <p>Note what is <em>not</em> here. An action CKA applied by itself is {@link
 * AuditStep#ACTION_APPLIED} with the system as its decider; a human's accept is its own entry
 * before it. The chain holds both, in order, rather than one entry trying to say both things.
 */
@RequiredArgsConstructor
public class AuditTrail {

    private static final String FROM = " from ";

    private final AuditStore audit;
    private final EventBus bus;

    /** Injected rather than {@code Instant.now()} so a test can pin the chain to one instant. */
    private final Clock clock;

    public void start() {
        bus.subscribe("audit", PipelineEvent.class, event -> audit.record(entryFor(event)));
    }

    /**
     * A mention that matched no candidate in the pool: recorded, never proposed, never dropped
     * (PRD 9.1). It carries no action type, because there is no action.
     */
    public void mentionUnmatched(PipelineEvent about, Mention mention, double floor) {
        audit.record(entry(about, AuditStep.MENTION_UNMATCHED)
                .detail("May refer to a ticket that is not listed: \"" + mention.excerpt() + "\"")
                .producedBy(mention.scoredBy())
                .confidence(mention.confidence())
                .threshold(floor)
                .build());
    }

    /**
     * The tickets that scored below the mention floor, in one entry for the meeting. The closest
     * one is named so that a floor set too high can be traced to a case.
     */
    public void mentionsIgnored(PipelineEvent about, int count, Mention closest, double floor) {
        audit.record(entry(about, AuditStep.MENTIONS_IGNORED)
                .detail("Ignored " + count + " below the mention floor; the closest was " + closest.workItemId())
                .producedBy(closest.scoredBy())
                .confidence(closest.confidence())
                .threshold(floor)
                .build());
    }

    /** Judging a meeting failed, so nothing was proposed or posted, and the chain says why. */
    public void judgingFailed(PipelineEvent about, String error) {
        audit.record(entry(about, AuditStep.JUDGING_FAILED)
                .detail("Could not judge the meeting: " + error)
                .build());
    }

    /** Somebody used the trigger phrase about this ticket, and nothing was proposed. */
    public void requestNotProposed(PipelineEvent about, String workItemId, String why) {
        audit.record(entry(about, AuditStep.REQUEST_NOT_PROPOSED)
                .detail("A request about " + workItemId + " was not proposed: " + why)
                .build());
    }

    /** More comments passed the threshold than one meeting may post, so the rest were proposed. */
    public void commentsHeldBack(PipelineEvent about, int heldBack, int limit) {
        audit.record(entry(about, AuditStep.COMMENTS_HELD_BACK)
                .detail("Comments held back for a person: " + heldBack + ". A meeting can post at most " + limit
                        + " automatically")
                .build());
    }

    /** Somebody accepting a proposal in triage, which is the final approval (PRD 9.1). */
    public void accepted(ActionProposed proposal, Decider by) {
        audit.record(decision(proposal, AuditStep.ACTION_ACCEPTED, "Accepted", by));
    }

    /** Somebody rejecting one. Recorded as fully as an accept: the trust ramp counts both. */
    public void rejected(ActionProposed proposal, Decider by) {
        audit.record(decision(proposal, AuditStep.ACTION_REJECTED, "Rejected", by));
    }

    /**
     * CKA carried out what a person accepted. Written directly and not from an {@link ActionApplied},
     * so that it is saved with the action's new state, or not at all.
     *
     * @param note anything worth adding, or {@code null}
     */
    public void applied(ActionProposed accepted, String note) {
        audit.record(about(accepted, AuditStep.ACTION_APPLIED, accepted.action())
                .detail(describe("Applied", accepted.action()) + (note == null ? "" : ": " + note))
                .build());
    }

    /** As {@link #applied}, when it could not be carried out. */
    public void failed(ActionProposed accepted, String error) {
        audit.record(about(accepted, AuditStep.ACTION_FAILED, accepted.action())
                .detail(describe("Failed", accepted.action()) + ": " + error)
                .build());
    }

    /** Somebody had a failed action tried again. */
    public void retried(ActionProposed failed, Decider by) {
        audit.record(decision(failed, AuditStep.ACTION_RETRIED, "Retried", by));
    }

    /** Somebody gave a failed action up. @param error the failure they gave up on, which may say it was done */
    public void dismissed(ActionProposed failed, String error, Decider by) {
        audit.record(about(failed, AuditStep.ACTION_DISMISSED, failed.action())
                .detail(describe("Dismissed", failed.action()) + ", which had failed: " + error)
                .decider(by)
                .build());
    }

    /** Somebody had a failed step tried again. @param provider the one it was sent to instead, or {@code null} */
    public void stepRetried(PipelineEvent given, String step, String provider, Decider by) {
        audit.record(entry(given, AuditStep.STEP_RETRIED)
                .detail("Retried " + inWords(step) + (provider == null ? "" : ", with " + provider + " instead"))
                .decider(by)
                .build());
    }

    /** Somebody gave a failed step up. */
    public void stepDismissed(String pipelineId, FailedEvent step, Decider by) {
        audit.record(entry(pipelineId, step.chainId(), AuditStep.STEP_DISMISSED)
                .detail("Gave up " + inWords(step.subscriber()) + ", which had failed: " + step.error())
                .decider(by)
                .build());
    }

    /** An administrator deleted this meeting: its steps stay, without what was said. Once, however often it is done. */
    public void meetingDeleted(String pipelineId, UUID chainId, String human) {
        audit.rewriteDetails(chainId, AuditTrail::withoutWords);
        if (audit.chain(chainId).stream().noneMatch(entry -> entry.step() == AuditStep.MEETING_DELETED)) {
            audit.record(entry(pipelineId, chainId, AuditStep.MEETING_DELETED)
                    .detail("Deleted the meeting's words from the notes and the database")
                    .decider(Decider.human(human))
                    .build());
        }
    }

    /**
     * What somebody said, and an error, which can repeat it, come last and after a colon. No default, so that a
     * new step does not compile until somebody has decided.
     */
    private static String withoutWords(AuditEntry entry) {
        return switch (entry.step()) {
            case CONTENT_CAPTURED -> "Captured a meeting";
            case KNOWLEDGE_STORED -> "Stored its note";
            // Written two ways, and the older one had no colon.
            case MENTION_UNMATCHED -> "May refer to a ticket that is not listed: removed";
            case MENTION_LINKED,
                    MENTION_DISMISSED,
                    JUDGING_FAILED,
                    STEP_DISMISSED,
                    REQUEST_NOT_PROPOSED,
                    ACTION_APPLIED,
                    ACTION_DISMISSED,
                    ACTION_FAILED -> entry.detail().replaceFirst("(?s): .*", ": removed");
            case CONTENT_SUMMARISED,
                    MENTIONS_IGNORED,
                    STEP_RETRIED,
                    COMMENTS_HELD_BACK,
                    ACTION_PROPOSED,
                    ACTION_ACCEPTED,
                    ACTION_REJECTED,
                    ACTION_RETRIED,
                    THRESHOLD_CHANGED,
                    MEETING_DELETED -> entry.detail();
        };
    }

    /** How the entry about capturing a meeting begins. */
    static String captured(String title) {
        return "Captured \"" + title + "\"" + FROM;
    }

    /** The title in such an entry, unless its meeting was deleted. */
    static Optional<String> titleIn(String detail) {
        var end = detail.lastIndexOf("\"" + FROM);
        return end < 0 ? Optional.empty() : Optional.of(detail.substring("Captured \"".length(), end));
    }

    /** The tickets this meeting put a comment on, or may have: one that failed can have arrived. */
    List<String> commentedOn(UUID chainId) {
        return audit.chain(chainId).stream()
                .filter(entry -> entry.actionType() == ActionType.COMMENT)
                .filter(entry -> entry.step() == AuditStep.ACTION_APPLIED || entry.step() == AuditStep.ACTION_FAILED)
                .map(entry -> entry.detail().replaceFirst("(?s)^.*? on ", "").replaceFirst("(?s): .*", ""))
                .toList();
    }

    private static String inWords(String step) {
        return switch (step) {
            case "summarise" -> "summarising the meeting";
            case "knowledge" -> "writing the note";
            case "action" -> "judging the meeting";
            case "audit" -> "recording a step of the meeting";
            case "triage" -> "listing what CKA did with the meeting";
            default -> step;
        };
    }

    /** Somebody said which ticket an unmatched mention meant. It has no action type: that is the comment's. */
    public void mentionLinked(String pipelineId, UnmatchedMention mention, String workItemId, Decider by) {
        audit.record(verdict(pipelineId, mention, AuditStep.MENTION_LINKED, by)
                .detail("Linked to " + workItemId + ": \"" + mention.excerpt() + "\"")
                .build());
    }

    /** Somebody said an unmatched mention meant no ticket. */
    public void mentionDismissed(String pipelineId, UnmatchedMention mention, Decider by) {
        audit.record(verdict(pipelineId, mention, AuditStep.MENTION_DISMISSED, by)
                .detail("Dismissed as no ticket: \"" + mention.excerpt() + "\"")
                .build());
    }

    /** @param suggested what CKA was suggesting, if it was this very move */
    public void thresholdChanged(
            String pipelineId,
            SqlThresholds.Line line,
            double from,
            double to,
            Optional<CalibrationSuggestion> suggested,
            String human) {
        audit.record(entry(pipelineId, ChainId.next(), AuditStep.THRESHOLD_CHANGED)
                .decider(Decider.human(human))
                .detail("Moved the "
                        + switch (line) {
                            case MENTION -> "line for automatic comments";
                            case MENTION_FLOOR -> "mention floor";
                        }
                        + " from " + from + " to " + to
                        + suggested
                                .map(s -> ". CKA suggested it, from %d decisions in %d days"
                                        .formatted(s.decisions(), s.windowDays()))
                                .orElse(". CKA had not suggested it"))
                .build());
    }

    private AuditEntry.AuditEntryBuilder verdict(
            String pipelineId, UnmatchedMention mention, AuditStep step, Decider by) {
        return entry(pipelineId, mention.chainId(), step)
                .producedBy(mention.scoredBy())
                .confidence(mention.confidence())
                .threshold(mention.threshold())
                .decider(by);
    }

    private AuditEntry entryFor(PipelineEvent event) {
        return switch (event) {
            case ContentCaptured e ->
                entry(e, AuditStep.CONTENT_CAPTURED)
                        .detail(captured(e.content().title()) + e.content().sourceUri())
                        .build();
            case ContentSummarised e ->
                entry(e, AuditStep.CONTENT_SUMMARISED)
                        .detail("Summarised by " + e.summary().producedBy().provider() + "/"
                                + e.summary().producedBy().model())
                        .producedBy(e.summary().producedBy())
                        // The prompt version belongs on this step and nowhere else in the chain:
                        // it is the summary's own fact, and an action several steps later reads
                        // it from here rather than carrying a copy (PRD 7.8).
                        .promptVersion(e.summary().promptVersion())
                        .build();
            case KnowledgeStored e ->
                entry(e, AuditStep.KNOWLEDGE_STORED)
                        .detail("Stored at " + e.knowledge().page().location())
                        .build();
            case ActionProposed e ->
                about(e, AuditStep.ACTION_PROPOSED, e.action())
                        .detail(describe("Proposed", e.action()))
                        .build();
            case ActionApplied e ->
                about(e, AuditStep.ACTION_APPLIED, e.action())
                        .detail(describe("Applied", e.action()))
                        .build();
            case ActionFailed e ->
                about(e, AuditStep.ACTION_FAILED, e.action())
                        .detail(describe("Failed", e.action()) + ": " + e.error())
                        .build();
        };
    }

    /**
     * What every entry shares: its pipeline and chain, its step, the moment it happened, and the
     * system as its decider. The steps a human decides override that last one; each caller adds
     * the detail.
     */
    private AuditEntry.AuditEntryBuilder entry(PipelineEvent event, AuditStep step) {
        return entry(event.pipelineId(), event.chainId(), step);
    }

    private AuditEntry.AuditEntryBuilder entry(String pipelineId, UUID chainId, AuditStep step) {
        return AuditEntry.builder()
                .pipelineId(pipelineId)
                .chainId(chainId)
                .step(step)
                .recordedAt(clock.instant())
                .decider(Decider.system());
    }

    /** An entry about an action, carrying what the PRD names together: type, confidence, scorer. */
    private AuditEntry.AuditEntryBuilder about(PipelineEvent event, AuditStep step, Action action) {
        return entry(event, step)
                .actionType(action.type())
                .producedBy(action.decidedBy())
                .confidence(action.confidence())
                .threshold(action.threshold());
    }

    /**
     * A human's accept or reject. It keeps the confidence and the provenance of the action they
     * judged, which is what makes the history answerable: "we proposed this at 0.81 and they said
     * no" is the data the trust ramp and the J5 suggestion are built on.
     */
    private AuditEntry decision(ActionProposed proposal, AuditStep step, String verb, Decider by) {
        return about(proposal, step, proposal.action())
                .detail(describe(verb, proposal.action()))
                .decider(by)
                .build();
    }

    private static String describe(String verb, Action action) {
        return verb + " " + action.type() + " on " + action.workItemId();
    }
}
