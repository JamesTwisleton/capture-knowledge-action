package com.cka.pipeline;

import com.cka.core.AuditEntry;
import com.cka.core.Decider;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineProviders;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import com.cka.provider.triage.TriageStore;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.support.TransactionOperations;

/** What CKA holds about one pipeline's meetings, for the web API and for assistants. */
@RequiredArgsConstructor
public class Meetings {

    private final String pipelineId;
    private final TriageStore triage;
    private final PipelineProviders providers;

    /** {@code null} when none is configured, and then no meeting has a history. */
    private final AuditStore audit;

    /** {@code null} with {@link #audit}. */
    private final AuditTrail trail;

    private final CapturedItems captured;
    private final FailedSteps failed;
    private final TransactionOperations transaction;

    /** A meeting's note, which holds its transcript. */
    public Note note(UUID chainId) {
        var page =
                triage.page(pipelineId, chainId).orElseThrow(() -> unknown("There is no note for meeting " + chainId));
        return Optional.ofNullable(providers.current(pipelineId).knowledge())
                .flatMap(store -> store.read(pipelineId, page.id(), page.title()))
                .map(markdown -> new Note(page.title(), markdown))
                // An assistant is told the same as for a meeting CKA never had, since this read is not recorded.
                .orElseThrow(() -> new Refused(
                        Refused.Why.UNKNOWN,
                        "The note cannot be opened. It was probably moved, renamed or deleted",
                        "There is no note for meeting " + chainId));
    }

    /** What happened to a meeting, oldest first. */
    public List<AuditEntry> history(UUID chainId) {
        var steps = audit == null
                ? List.<AuditEntry>of()
                : audit.chain(chainId).stream()
                        .filter(entry -> entry.pipelineId().equals(pipelineId))
                        .toList();
        if (steps.isEmpty()) {
            throw unknown("Nothing is recorded for meeting " + chainId);
        }
        return steps;
    }

    /** Called before an assistant is answered: what cannot be recorded is not sent. All of them, or none. */
    public void readByAssistant(Collection<UUID> chainIds, String tool, Decider by) {
        if (chainIds.isEmpty()) {
            return;
        }
        if (trail == null) {
            throw new Refused(
                    Refused.Why.NOT_CONFIGURED,
                    "An assistant can read about no meeting while CKA_PROVIDER_AUDIT is none");
        }
        transaction.executeWithoutResult(
                _ -> chainIds.forEach(chainId -> trail.readByAssistant(pipelineId, chainId, tool, by)));
    }

    /** Captured with no note seen, except those that {@link FailedSteps} lists with the step that failed. */
    public List<UnstoredCapture> unstored() {
        var failing = failed.unfinishedMeetings();
        return captured.unstored().stream()
                .filter(meeting -> !failing.contains(meeting.title()))
                .toList();
    }

    private static Refused unknown(String why) {
        return new Refused(Refused.Why.UNKNOWN, why);
    }

    public record Note(String title, String markdown) {}
}
