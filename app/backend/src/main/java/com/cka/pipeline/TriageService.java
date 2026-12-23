package com.cka.pipeline;

import com.cka.core.Action;
import com.cka.core.ActionType;
import com.cka.core.Provenance;
import com.cka.core.event.ActionProposed;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedAction;
import com.cka.provider.workitem.CommentPolicy;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

/**
 * What a person does with a proposal, and the only place that carries out one they accepted (T15).
 *
 * <p>The decision and its audit entry are saved together, before the tracker is called and outside
 * that call. So of two clicks one decides, and if CKA stops halfway the action is still
 * {@code ACCEPTED} when it starts again. {@link #failInterrupted} then says so, and tries nothing:
 * the change may have arrived.
 */
@Slf4j
@RequiredArgsConstructor
public class TriageService {

    static final String INTERRUPTED = "CKA stopped before this finished. It may have been done, so check the ticket";

    private final String pipelineId;
    private final TriageStore triage;

    /** {@code null} when no {@link AuditStore} is configured, and then nothing can be decided. */
    private final AuditTrail audit;

    /** {@code null} when no tracker is configured, and then nothing can be accepted. */
    private final WorkItemProvider workItems;

    private final CommentPolicy comments;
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
        if (workItems == null) {
            throw new Refused(
                    Refused.Why.NOT_CONFIGURED, "Nothing can be accepted: no provider (cka.provider.workitem)");
        }
        var actions = named(ids, true);
        for (var action : actions) {
            if (decide(action, true, person, actions.size() > 1)) {
                carryOut(action);
            }
        }
        return asTheyNowStand(actions);
    }

    /** As {@link #accept}, and nothing is done to any ticket. */
    public List<TriagedAction> reject(List<Long> ids, String person) {
        var actions = named(ids, false);
        actions.forEach(action -> decide(action, false, person, actions.size() > 1));
        return asTheyNowStand(actions);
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
        if (audit == null) {
            throw new Refused(Refused.Why.NOT_CONFIGURED, "Nothing can be decided: no provider (cka.provider.audit)");
        }
        var named = ids.stream().distinct().map(this::find).toList();
        if (accept && named.size() > 1 && named.stream().anyMatch(action -> action.type() != ActionType.COMMENT)) {
            throw new Refused(
                    Refused.Why.NOT_TOGETHER, "Only comments can be accepted together. Accept a close by itself");
        }
        return named;
    }

    /** Saves the decision and its audit entry together. Returns whether this call was the one that decided. */
    private boolean decide(TriagedAction action, boolean accept, String person, boolean inBulk) {
        return transaction.execute(_ -> {
            var decided = triage.decide(pipelineId, action.id(), accept, person, inBulk);
            if (decided && accept) {
                audit.accepted(proposal(action), person);
            } else if (decided) {
                audit.rejected(proposal(action), person);
            }
            return decided;
        });
    }

    private List<TriagedAction> asTheyNowStand(List<TriagedAction> actions) {
        return actions.stream().map(action -> find(action.id())).toList();
    }

    private void carryOut(TriagedAction action) {
        String error = null;
        String note = null;
        try {
            switch (action.type()) {
                case COMMENT -> comment(action);
                case CLOSE -> note = workItems.close(action.workItemId()) ? null : "it was already closed";
            }
        } catch (RuntimeException e) {
            log.warn("Could not apply {} on {} [chain {}]", action.type(), action.workItemId(), action.chainId(), e);
            error = Objects.requireNonNullElse(e.getMessage(), e.toString());
        }
        finishOrLeave(action, error, note);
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

    private void comment(TriagedAction action) {
        var notes = triage.pageLocation(action.chainId());
        if (notes.isEmpty()) {
            throw new IllegalStateException("CKA has no record of where this meeting's notes are");
        }
        workItems.comment(
                action.workItemId(),
                comments.comment(action.chainId(), action.meetingTitle(), notes.get(), action.excerpt()));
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

    private TriagedAction find(long id) {
        return triage.action(pipelineId, id)
                .orElseThrow(() -> new Refused(Refused.Why.UNKNOWN, "There is no action " + id));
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
            NOT_CONFIGURED
        }

        private final Why why;

        Refused(Why why, String message) {
            super(message);
            this.why = why;
        }

        public Why why() {
            return why;
        }
    }
}
