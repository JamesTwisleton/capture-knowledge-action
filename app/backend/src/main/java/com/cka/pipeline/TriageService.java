package com.cka.pipeline;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.Decider;
import com.cka.core.Provenance;
import com.cka.core.WorkItem;
import com.cka.core.event.ActionProposed;
import com.cka.provider.PipelineProviders;
import com.cka.provider.PipelineSettings;
import com.cka.provider.ProviderSet;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.triage.UnmatchedMention;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

/**
 * What a person does with a proposal, a failure or an unmatched mention, and the only place that carries out
 * what they agreed to (T15, T23).
 *
 * <p>The decision and its audit entry are saved together, before the tracker is called and outside
 * that call. So of two clicks one decides, and if CKA stops halfway the action is still
 * {@code ACCEPTED} when it starts again. {@link #failInterrupted} then says so, and tries nothing:
 * the change may have arrived.
 *
 * <p>Each method takes the name of a person who is signed in, or a {@link Decider}, which can be an
 * assistant. What an assistant may not do is refused here, whichever tool asks (T18, 1A).
 */
@Slf4j
@RequiredArgsConstructor
public class TriageService {

    /** In the failure of a close after which the ticket was closed, by CKA or somebody else. A retry reads it. */
    private static final String NOT_EXPLAINED = "The comment saying why was not confirmed";

    private static final String NO_NOTES = "CKA has no record of where this meeting's notes are";

    static final String INTERRUPTED = "CKA stopped before this finished. It " + WorkItemProvider.MAY_BE_DONE;

    private final String pipelineId;
    private final TriageStore triage;

    /** {@code null} when no {@link AuditStore} is configured, and then nothing can be decided. */
    private final AuditTrail audit;

    private final PipelineProviders providers;

    /**
     * Whether an action recorded then is about a ticket in the tracker used now, for one that does not say
     * which tracker it is about.
     */
    private final BiPredicate<PipelineSettings, Instant> sameTracker;

    private final TransactionOperations transaction;

    /** Newest first. @param state only these, or {@code null} for all */
    public List<TriagedAction> actions(ActionState state, int limit) {
        return triage.actions(pipelineId, state, limit);
    }

    /**
     * Accepts these and carries them out, each one before the next is accepted. So if CKA stops, those
     * it had not reached still wait. One that somebody had already decided is left alone.
     *
     * @return these actions as they now stand
     */
    public List<TriagedAction> accept(List<Long> ids, String person) {
        return accept(ids, Decider.human(person));
    }

    public List<TriagedAction> accept(List<Long> ids, Decider by) {
        var using = providers.current(pipelineId);
        var tracker = requireTracker(using);
        var actions = named(ids, true);
        actions.forEach(action -> requireAPersonUnlessComment(action, by));
        actions.stream()
                .filter(action -> action.state() == ActionState.PENDING)
                .forEach(action -> requireSameTracker(action, using));
        for (var action : actions) {
            if (decide(action, true, by, actions.size() > 1)) {
                carryOut(action, using);
            }
        }
        return asTheyNowStand(actions);
    }

    /** As {@link #accept}, and nothing is done to any ticket. */
    public List<TriagedAction> reject(List<Long> ids, String person) {
        return reject(ids, Decider.human(person));
    }

    public List<TriagedAction> reject(List<Long> ids, Decider by) {
        var actions = named(ids, false);
        actions.forEach(action -> decide(action, false, by, actions.size() > 1));
        return asTheyNowStand(actions);
    }

    /**
     * Links an unmatched mention to the ticket it meant, and posts the comment there that CKA would have
     * posted had it known. Whatever goes wrong with that shows on the comment, as for any accepted one.
     *
     * <p>A meeting gets one comment on a ticket. If one is posted, or being posted, linking adds none.
     *
     * @return the mention as it now stands, unchanged if somebody had already resolved it
     */
    public UnmatchedMention link(long mentionId, String workItemId, String person) {
        return link(mentionId, workItemId, Decider.human(person));
    }

    public UnmatchedMention link(long mentionId, String workItemId, Decider by) {
        var using = providers.current(pipelineId);
        var tracker = requireTracker(using);
        requireAudit();
        var mention = findMention(mentionId);
        if (!mention.state().equals(UnmatchedMention.OPEN)) {
            return mention;
        }
        // By when it was found, because a mention does not say which tracker CKA looked in.
        if (!sameTracker.test(using.settings(), mention.foundAt())) {
            nameOf(tracker); // A misspelt one is another reason.
            throw new Refused(
                    Refused.Why.CONFLICT,
                    "This was said about a ticket in the tracker CKA used before its settings changed. Change them"
                            + " back, or dismiss this",
                    "This was said about a ticket in the tracker CKA used before. Tell the user, who decides what"
                            + " becomes of it");
        }
        // A mention is linked once, so what is known to stop the comment is looked for before anything is saved.
        if (triage.noted(mention.chainId()).isEmpty()) {
            throw new Refused(Refused.Why.CONFLICT, NO_NOTES);
        }
        requireOpenTicket(workItemId, tracker);
        var comment = transaction.execute(_ -> saveLink(mention, workItemId, by, using));
        if (comment != null) {
            carryOut(comment, using);
        }
        return findMention(mentionId);
    }

    /** Says an unmatched mention meant no ticket. @return as for {@link #link} */
    public UnmatchedMention dismiss(long mentionId, String person) {
        return dismiss(mentionId, Decider.human(person));
    }

    public UnmatchedMention dismiss(long mentionId, Decider by) {
        requireAudit();
        var mention = findMention(mentionId);
        transaction.executeWithoutResult(_ -> {
            if (triage.resolve(pipelineId, mentionId, null, by)) {
                audit.mentionDismissed(pipelineId, mention, by);
            }
        });
        return findMention(mentionId);
    }

    /**
     * Has a failed action tried again, the way it was tried the first time. That is safe when the first try
     * may have arrived: a comment is looked for before it is posted, and a ticket that is closed, or that
     * somebody has reopened, is left alone.
     *
     * @return the action as it now stands, unchanged if it had not failed or somebody was quicker
     */
    public TriagedAction retry(long id, String person) {
        return retry(id, Decider.human(person));
    }

    public TriagedAction retry(long id, Decider by) {
        var using = providers.current(pipelineId);
        var tracker = requireTracker(using);
        requireAudit();
        var failed = transaction.execute(_ -> {
            var action = find(id);
            requireAPersonUnlessComment(action, by);
            if (action.state() == ActionState.FAILED) {
                requireSameTracker(action, using);
            }
            if (!triage.retry(pipelineId, id)) {
                return null;
            }
            audit.retried(proposal(action), by);
            return action;
        });
        if (failed != null) {
            carryOut(failed, using);
        }
        return find(id);
    }

    /** Gives a failed action up: nothing tries it again. @return as for {@link #retry} */
    public TriagedAction dismissFailed(long id, String person) {
        return dismissFailed(id, Decider.human(person));
    }

    public TriagedAction dismissFailed(long id, Decider by) {
        requireAudit();
        transaction.executeWithoutResult(_ -> {
            var failed = find(id);
            if (triage.dismiss(pipelineId, id)) {
                audit.dismissed(proposal(failed), failed.error(), by);
            }
        });
        return find(id);
    }

    /**
     * For startup, before a request can arrive: an action still {@code ACCEPTED} then was being
     * carried out when CKA stopped.
     */
    public void failInterrupted() {
        for (var action : triage.actions(pipelineId, ActionState.ACCEPTED, Integer.MAX_VALUE)) {
            log.warn("{} on {} was interrupted [chain {}]", action.type(), action.workItemId(), action.chainId());
            finishOrLeave(action, INTERRUPTED, null);
        }
    }

    /** The actions a request names, or a refusal before anything is decided. */
    private List<TriagedAction> named(List<Long> ids, boolean accept) {
        requireAudit();
        var named = ids.stream().distinct().map(this::find).toList();
        if (accept && named.size() > 1 && named.stream().anyMatch(action -> action.type() != ActionType.COMMENT)) {
            throw new Refused(
                    Refused.Why.NOT_TOGETHER, "Only comments can be accepted together. Accept a close by itself");
        }
        return named;
    }

    /** Whatever else CKA learns to do to a ticket needs a person too, until somebody decides otherwise. */
    private static void requireAPersonUnlessComment(TriagedAction action, Decider by) {
        if (by.isAssistant() && action.type() != ActionType.COMMENT) {
            throw new Refused(
                    Refused.Why.NEEDS_A_PERSON,
                    "An assistant may only have comments carried out. This is a " + action.type() + " on "
                            + action.workItemId() + ", which a person has to decide in CKA");
        }
    }

    /** @param using what carries out the whole request, whatever is configured meanwhile */
    private static WorkItemProvider requireTracker(ProviderSet using) {
        var tracker = using.workItems();
        if (tracker == null) {
            throw new Refused(
                    Refused.Why.NOT_CONFIGURED,
                    "Nothing can be accepted, linked or retried while CKA_PROVIDER_WORKITEM is none");
        }
        return tracker;
    }

    private void requireSameTracker(TriagedAction action, ProviderSet using) {
        if (!isIn(using, action)) {
            throw new Refused(
                    Refused.Why.CONFLICT,
                    "Ticket " + action.workItemId() + " is in the tracker CKA used before its settings changed. "
                            + "Change them back, or "
                            + (action.state() == ActionState.FAILED ? "dismiss" : "reject") + " this",
                    "Ticket " + action.workItemId() + " is in the tracker CKA used before. Tell the user, who decides "
                            + "what becomes of this");
        }
    }

    private boolean isIn(ProviderSet using, TriagedAction action) {
        var recorded = triage.tracker(action.id());
        if (recorded.isEmpty()) {
            return sameTracker.test(using.settings(), action.createdAt());
        }
        return recorded.get().equals(nameOf(using.workItems()));
    }

    private static String nameOf(WorkItemProvider tracker) {
        try {
            return tracker.tracker();
        } catch (IllegalStateException e) { // Its name is misspelt in the settings, and this says so.
            throw new Refused(Refused.Why.NOT_CONFIGURED, reason(e));
        }
    }

    private void requireAudit() {
        if (audit == null) {
            throw new Refused(Refused.Why.NOT_CONFIGURED, "Nothing can be decided while CKA_PROVIDER_AUDIT is none");
        }
    }

    /** Only the configured tracker's own list counts. */
    private void requireOpenTicket(String workItemId, WorkItemProvider tracker) {
        List<WorkItem> tickets;
        try {
            tickets = tracker.candidatePool();
        } catch (RuntimeException e) {
            throw new Refused(
                    Refused.Why.TRACKER_FAILED,
                    "Could not look for the ticket: " + reason(e),
                    "Could not look for the ticket");
        }
        var ticket = tickets.stream()
                .filter(item -> item.id().equals(workItemId))
                .findFirst()
                .orElseThrow(() -> new Refused(Refused.Why.UNKNOWN, "There is no ticket " + workItemId));
        if (ticket.closed()) {
            throw new Refused(Refused.Why.CONFLICT, "Ticket " + workItemId + " has been closed");
        }
    }

    /**
     * The link, its audit entry and the comment it asks for, together.
     *
     * @return the comment to post, or {@code null} if there is nothing to post
     */
    private TriagedAction saveLink(UnmatchedMention mention, String workItemId, Decider by, ProviderSet using) {
        if (!triage.resolve(pipelineId, mention.id(), workItemId, by)) {
            return null;
        }
        audit.mentionLinked(pipelineId, mention, workItemId, by);
        var added = triage.addLinked(
                pipelineId, mention, workItemId, by, using.workItems().tracker());
        var comment = triage.comment(pipelineId, mention.chainId(), workItemId).orElseThrow();
        if (!isIn(using, comment)) {
            // Thrown inside the transaction, so the mention stays open.
            throw new Refused(
                    Refused.Why.CONFLICT,
                    "This meeting already has a comment on ticket " + workItemId
                            + " of the tracker CKA used before, and"
                            + " CKA cannot tell the two apart. Comment on the ticket yourself and dismiss this",
                    "This meeting already has a comment on ticket " + workItemId
                            + " of the tracker CKA used before, so CKA cannot link this. Tell the user, who decides"
                            + " what becomes of it");
        }
        return switch (comment.state()) {
            case ACCEPTED -> added ? comment : null;
            case APPLIED -> null;
            // Thrown inside the transaction, so the mention stays open.
            case PENDING ->
                throw new Refused(
                        Refused.Why.CONFLICT,
                        "This meeting's comment on " + workItemId + " is waiting for a decision. Decide that first",
                        "This meeting's comment on " + workItemId
                                + " is waiting for a decision. Ask the user about that one first");
            case REJECTED ->
                throw new Refused(
                        Refused.Why.CONFLICT,
                        "This meeting's comment on " + workItemId + " was rejected by " + comment.decidedBy(),
                        "This meeting's comment on " + workItemId + " was rejected");
            case DISMISSED ->
                throw new Refused(
                        Refused.Why.CONFLICT,
                        "This meeting's comment on " + workItemId + " was dismissed after it failed");
            case FAILED ->
                throw new Refused(
                        Refused.Why.CONFLICT,
                        "This meeting's comment on " + workItemId + " was not confirmed: " + comment.error()
                                + ". Retry that first",
                        "This meeting's comment on " + workItemId
                                + " was not confirmed. Ask the user whether to retry it");
        };
    }

    /** Saves the decision and its audit entry together. Returns whether this call was the one that decided. */
    private boolean decide(TriagedAction action, boolean accept, Decider by, boolean inBulk) {
        return transaction.execute(_ -> {
            var decided = triage.decide(pipelineId, action.id(), accept, by, inBulk);
            if (decided && accept) {
                audit.accepted(proposal(action), by);
            } else if (decided) {
                audit.rejected(proposal(action), by);
            }
            return decided;
        });
    }

    private List<TriagedAction> asTheyNowStand(List<TriagedAction> actions) {
        return actions.stream().map(action -> find(action.id())).toList();
    }

    /** @param action as it was before this try, so {@code FAILED} and with its error if this is a retry */
    private void carryOut(TriagedAction action, ProviderSet using) {
        String error = null;
        String note = null;
        try {
            switch (action.type()) {
                case COMMENT -> comment(action, using);
                case CLOSE -> note = close(action, using);
            }
        } catch (RuntimeException e) {
            log.warn("Could not apply {} on {} [chain {}]", action.type(), action.workItemId(), action.chainId(), e);
            error = stillUncertain(action.error(), reason(e));
        }
        finishOrLeave(action, error, note);
    }

    /**
     * Closes, then says why if that is turned on. When only the saying fails, the action fails, so that a
     * retry can finish it: that finds the ticket closed, leaves it alone, and looks for the comment first.
     *
     * @return what the audit trail should add, or {@code null}
     */
    private String close(TriagedAction action, ProviderSet using) {
        var ticket = action.workItemId();
        // Read again, for who approved it, and first: a failure after closing would read as a close that failed.
        var why = MeetingRules.from(using.settings()).comments().closeReason(find(action.id()));
        var before = action.error() == null ? "" : action.error();
        var closed = using.workItems().close(ticket, action.state() == ActionState.FAILED);
        var mayBeOurs = before.contains(NOT_EXPLAINED) || before.contains(WorkItemProvider.MAY_BE_DONE);
        var note = closed
                ? null
                : mayBeOurs ? "it was already closed, perhaps by an earlier try" : "it was already closed";
        // One that CKA cannot have closed was closed for somebody else's reason.
        if (why.isEmpty() || !closed && !mayBeOurs) {
            return note;
        }
        try {
            using.workItems().sayWhyClosed(ticket, why.get());
        } catch (RuntimeException e) {
            throw new IllegalStateException("Ticket " + ticket + " is closed. " + NOT_EXPLAINED + ": " + reason(e), e);
        }
        return (note == null ? "" : note + ", and ") + "the ticket says why";
    }

    /** Keeps what an earlier try left behind, because this failure does not show whether that arrived. */
    private static String stillUncertain(String before, String error) {
        if (before == null) {
            return error;
        }
        if (before.contains(NOT_EXPLAINED) && !error.contains(NOT_EXPLAINED)) {
            error += ". An earlier try found or left it closed. " + NOT_EXPLAINED;
        }
        return !before.contains(WorkItemProvider.MAY_BE_DONE) || error.contains(WorkItemProvider.MAY_BE_DONE)
                ? error
                : error + ". An earlier try " + WorkItemProvider.MAY_BE_DONE;
    }

    /** One that cannot be saved stays {@code ACCEPTED}, and the next start tries to save that it failed. */
    private void finishOrLeave(TriagedAction action, String error, String note) {
        try {
            finish(action, error, note);
        } catch (RuntimeException e) {
            log.error(
                    "Could not save how {} on {} went [chain {}]",
                    action.type(),
                    action.workItemId(),
                    action.chainId(),
                    e);
        }
    }

    private void comment(TriagedAction action, ProviderSet using) {
        var notes = triage.noted(action.chainId());
        if (notes.isEmpty()) {
            throw new IllegalStateException(NO_NOTES);
        }
        using.workItems()
                .comment(
                        action.workItemId(),
                        MeetingRules.from(using.settings())
                                .comments()
                                .comment(
                                        action.chainId(),
                                        notes.get().sourceId(),
                                        action.meetingTitle(),
                                        notes.get().pageLocation(),
                                        action.excerpt()));
    }

    /** How it went and its audit entry, together. */
    private void finish(TriagedAction action, String error, String note) {
        transaction.executeWithoutResult(_ -> {
            if (!triage.finish(pipelineId, action.id(), error) || audit == null) {
                return;
            }
            if (error == null) {
                audit.applied(proposal(action), note);
            } else {
                audit.failed(proposal(action), error);
            }
        });
    }

    /** One action, whatever its state. */
    public TriagedAction find(long id) {
        return triage.action(pipelineId, id)
                .orElseThrow(() -> new Refused(Refused.Why.UNKNOWN, "There is no action " + id));
    }

    private UnmatchedMention findMention(long id) {
        return triage.mention(pipelineId, id)
                .orElseThrow(() -> new Refused(Refused.Why.UNKNOWN, "There is no unmatched mention " + id));
    }

    private static String reason(RuntimeException e) {
        return Objects.requireNonNullElse(e.getMessage(), e.toString());
    }

    /** The proposal as it was announced, which is what the audit trail describes. */
    private ActionProposed proposal(TriagedAction action) {
        return ActionProposed.builder()
                .pipelineId(pipelineId)
                .chainId(action.chainId())
                .action(Action.builder()
                        .type(action.type())
                        .workItemId(action.workItemId())
                        .excerpt(action.excerpt())
                        .confidence(action.confidence())
                        .threshold(action.threshold())
                        .decidedBy(Provenance.builder()
                                .provider(action.provider())
                                .model(action.model())
                                .build())
                        .build())
                .build();
    }

    /** A request that changed nothing, with a reason a person can read. */
    public static class Refused extends RuntimeException {

        public enum Why {
            UNKNOWN,
            NOT_TOGETHER,
            NEEDS_A_PERSON,
            CONFLICT,
            NOT_CONFIGURED,
            TRACKER_FAILED,
            INVALID
        }

        private final Why why;
        private final String forAssistants;

        /** @param message without an error's words, a name, or a task for a person: an assistant is sent it too */
        Refused(Why why, String message) {
            this(why, message, message);
        }

        Refused(Why why, String message, String forAssistants) {
            super(message);
            this.why = why;
            this.forAssistants = forAssistants;
        }

        public String forAssistants() {
            return forAssistants;
        }

        public Why why() {
            return why;
        }
    }
}
