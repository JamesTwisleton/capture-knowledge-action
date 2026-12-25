package com.cka.pipeline;

import com.cka.core.AuditEntry;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.PipelineProviders;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import com.cka.provider.triage.TriageStore;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** What CKA holds about one pipeline's meetings, for the web API and for assistants. It changes nothing. */
@Slf4j
@RequiredArgsConstructor
public class Meetings {

    private final String pipelineId;
    private final TriageStore triage;
    private final PipelineProviders providers;

    /** {@code null} when none is configured, and then no meeting has a history. */
    private final AuditStore audit;

    private final CapturedItems captured;
    private final FailedSteps failed;

    /** A meeting's note, which holds its transcript if the store keeps them. */
    public Note note(UUID chainId) {
        var page =
                triage.page(pipelineId, chainId).orElseThrow(() -> unknown("There is no note for meeting " + chainId));
        var knowledge = Optional.ofNullable(providers.current(pipelineId).knowledge());
        try {
            if (page.store() != null
                    && knowledge
                            .filter(store -> store.storeId().equals(page.store()))
                            .isEmpty()) {
                throw unknown(
                        "The note is where CKA kept notes before its settings changed, and it no longer looks there");
            }
            return knowledge
                    .flatMap(store -> store.read(pipelineId, page.id(), page.title()))
                    .map(markdown -> new Note(page.title(), markdown))
                    .orElseThrow(() -> unknown("The note cannot be opened. It was probably moved, renamed or deleted"
                            // From before T24 nothing says which store a note is in.
                            + (page.store() == null ? ", or the settings for notes were changed" : "")));
        } catch (UncheckedIOException e) {
            log.warn("The notes cannot be reached: {}", e.getMessage());
            throw new Refused(Refused.Why.STORE_FAILED, "CKA cannot reach its notes now. Try again later");
        }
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

    /** Captured and with no note yet, except those that {@link FailedSteps} lists with the step that failed. */
    public List<UnstoredCapture> unstored() {
        var failing = failed.unfinishedMeetings();
        return captured.unstored().stream()
                .filter(meeting -> !failing.contains(meeting.sourceId()))
                .toList();
    }

    private static Refused unknown(String why) {
        return new Refused(Refused.Why.UNKNOWN, why);
    }

    public record Note(String title, String markdown) {}
}
