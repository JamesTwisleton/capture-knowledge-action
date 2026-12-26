package com.cka.pipeline;

import com.cka.core.Action;
import com.cka.core.Mention;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TrialStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

/**
 * Keeps what the pipeline announces where the screens can show it (T15). {@link TriageStore} says why
 * the same event may arrive twice.
 */
@Slf4j
@RequiredArgsConstructor
public class TriageRecorder {

    private final TriageStore triage;
    private final CapturedItems captured;
    private final TrialStore trial;
    private final EventBus bus;

    public void start() {
        bus.subscribe("triage", PipelineEvent.class, this::record);
    }

    /**
     * Has no event, for the reason {@link AuditTrail#mentionUnmatched} has none. The Action stage calls
     * this before it posts anything, so a failure here is logged and costs the meeting nothing else.
     */
    public void mentionUnmatched(PipelineEvent about, Mention mention, double floor) {
        try {
            triage.addUnmatched(about.pipelineId(), about.chainId(), mention, floor);
        } catch (RuntimeException e) {
            log.warn("Could not list an unmatched mention [chain {}]", about.chainId(), e);
        }
    }

    /** Whether a person's "no" stands in the way. Throws if that cannot be read, so that nothing is posted. */
    public boolean turnedDown(KnowledgeStored stored, Action action) {
        return triage.turnedDown(
                stored.pipelineId(), stored.chainId(), stored.knowledge().content(), action);
    }

    /**
     * Why nothing may be posted about this meeting, or {@code null} if it may. Puts it in the trial that is on.
     */
    public @Nullable String whyHeldBack(KnowledgeStored stored) {
        triage.addMeeting(
                stored.pipelineId(), stored.chainId(), stored.knowledge().content());
        var mode = trial.mode();
        if (mode.on()) {
            joinTrial(stored);
            return mode.why();
        }
        return trial.covers(stored.pipelineId(), stored.chainId()) ? "The meeting was in a trial" : null;
    }

    public void joinTrial(KnowledgeStored stored) {
        trial.add(stored.pipelineId(), stored.chainId());
    }

    /** Everything CKA found in this meeting has been announced, so a trial can show it. */
    public void judged(KnowledgeStored stored) {
        trial.judged(stored.pipelineId(), stored.chainId());
    }

    private void record(PipelineEvent event) {
        var pipeline = event.pipelineId();
        var chain = event.chainId();
        switch (event) {
            case ContentCaptured e -> triage.addMeeting(pipeline, chain, e.content());
            case ContentSummarised _ -> {} // The note comes next, and is what a person can open.
            case KnowledgeStored e -> {
                triage.addNote(pipeline, chain, e.knowledge());
                captured.confirmStored(
                        e.knowledge().content().sourceId(), e.knowledge().page());
            }
            case ActionProposed e -> triage.addProposal(pipeline, chain, e.action(), e.heldBack() != null);
            case ActionApplied e -> triage.addAction(pipeline, chain, e.action(), ActionState.APPLIED, null);
            case ActionFailed e -> triage.addAction(pipeline, chain, e.action(), ActionState.FAILED, e.error());
        }
    }
}
