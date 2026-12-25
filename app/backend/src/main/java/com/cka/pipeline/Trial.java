package com.cka.pipeline;

import com.cka.core.Decider;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.triage.TrialStore;
import com.cka.provider.workitem.TrialGate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.support.TransactionOperations;

/** What people do in a trial (T28): switch it, and say what a meeting discussed before they see what CKA found. */
@RequiredArgsConstructor
public class Trial {

    private final String pipelineId;
    private final TrialStore store;
    private final TrialGate gate;

    /** {@code null} when none is configured, and then nothing can be switched. */
    private final AuditTrail audit;

    private final TransactionOperations transaction;

    /** For an administrator who is signed in, never for an assistant. */
    public void switchTo(boolean on, String person) {
        if (audit == null) {
            throw new Refused(
                    Refused.Why.NOT_CONFIGURED, "Trial mode cannot be switched while CKA_PROVIDER_AUDIT is none");
        }
        gate.whileNothingIsSent(() -> transaction.executeWithoutResult(_ -> {
            if (store.set(on, person)) {
                audit.trialSwitched(pipelineId, on, Decider.human(person));
            }
        }));
    }

    /** @return the meeting, now with what CKA would have done */
    public TrialStore.Meeting list(UUID chainId, List<String> tickets, String person) {
        if (store.meeting(pipelineId, chainId).isEmpty()) {
            throw new Refused(Refused.Why.UNKNOWN, "CKA did not judge a meeting " + chainId + " in a trial");
        }
        if (!store.list(chainId, tickets, person)) {
            throw new Refused(
                    Refused.Why.CONFLICT, "Somebody has already listed this meeting's tickets, and that cannot change");
        }
        return store.meeting(pipelineId, chainId).orElseThrow();
    }
}
