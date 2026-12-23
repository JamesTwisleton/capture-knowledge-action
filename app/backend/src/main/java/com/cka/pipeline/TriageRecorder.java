package com.cka.pipeline;

import com.cka.core.Mention;
import com.cka.core.event.ActionApplied;
import com.cka.core.event.ActionFailed;
import com.cka.core.event.ActionProposed;
import com.cka.core.event.ContentCaptured;
import com.cka.core.event.ContentSummarised;
import com.cka.core.event.KnowledgeStored;
import com.cka.core.event.PipelineEvent;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriageStore;
import lombok.RequiredArgsConstructor;

/**
 * Keeps what the pipeline announces where the screens can show it (T15). Like {@link AuditTrail} it is
 * a sink: no stage waits for it. {@link TriageStore} says why the same event may arrive twice.
 */
@RequiredArgsConstructor
public class TriageRecorder {

    private final TriageStore triage;
    private final EventBus bus;

    public void start() {
        bus.subscribe(PipelineEvent.class, this::record);
    }

    /** Has no event, for the reason {@link AuditTrail#mentionUnmatched} has none. */
    public void mentionUnmatched(PipelineEvent about, Mention mention) {
        triage.addUnmatched(about.pipelineId(), about.chainId(), mention);
    }

    private void record(PipelineEvent event) {
        var pipeline = event.pipelineId();
        var chain = event.chainId();
        switch (event) {
            case ContentCaptured e -> triage.addMeeting(pipeline, chain, e.content());
            case ContentSummarised _ -> {} // The note comes next, and is what a person can open.
            case KnowledgeStored e -> triage.addNote(pipeline, chain, e.knowledge());
            case ActionProposed e -> triage.addAction(pipeline, chain, e.action(), ActionState.PENDING, null);
            case ActionApplied e -> triage.addAction(pipeline, chain, e.action(), ActionState.APPLIED, null);
            case ActionFailed e -> triage.addAction(pipeline, chain, e.action(), ActionState.FAILED, e.error());
        }
    }
}
