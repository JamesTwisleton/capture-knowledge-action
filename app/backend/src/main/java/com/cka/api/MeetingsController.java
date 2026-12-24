package com.cka.api;

import com.cka.config.PipelineConfiguration;
import com.cka.core.ActionType;
import com.cka.core.AuditEntry;
import com.cka.core.AuditStep;
import com.cka.core.Provenance;
import com.cka.pipeline.Meetings;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.triage.TriageStore;
import com.cka.provider.triage.TriagedMeeting;
import com.cka.provider.triage.UnmatchedMention;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What CKA did with each meeting. A meeting is named by its chain ID, and never by a path.
 *
 * <p>Titles, passages and notes are what people said or typed, so they are untrusted: whatever shows
 * them must treat them as text.
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
class MeetingsController {

    private static final int MOST_ROWS = 200;
    private static final int TRUST_WINDOW_DAYS = 30;

    private final TriageStore triage;
    private final Meetings meetings;
    private final ObjectProvider<AuditStore> audit;
    private final Clock clock;

    @GetMapping("/meetings")
    List<TriagedMeeting> meetings(@RequestParam(defaultValue = "50") int limit) {
        // Below 1 is not harmless: SQLite takes a negative limit as none.
        return triage.meetings(PipelineConfiguration.PIPELINE_ID, Math.clamp(limit, 1, MOST_ROWS));
    }

    @GetMapping("/meetings/{chainId}/note")
    Meetings.Note note(@PathVariable UUID chainId) {
        return meetings.note(chainId);
    }

    @GetMapping("/meetings/{chainId}/chain")
    List<Step> chain(@PathVariable UUID chainId) {
        return meetings.history(chainId).stream().map(Step::of).toList();
    }

    @GetMapping("/unmatched-mentions")
    List<UnmatchedMention> unmatched() {
        return triage.unmatched(PipelineConfiguration.PIPELINE_ID, MOST_ROWS);
    }

    /** Closes only: a comment needs no approval, so what people decide on one says nothing about trust. */
    @GetMapping("/trust")
    List<Trust> trust() {
        var since = clock.instant().minus(Duration.ofDays(TRUST_WINDOW_DAYS));
        var store = audit.getIfAvailable();
        var decisions = store == null
                ? List.<AuditEntry>of()
                : store.decisions(PipelineConfiguration.PIPELINE_ID, ActionType.CLOSE, since);
        var accepted = decisions.stream()
                .filter(decision -> decision.step() == AuditStep.ACTION_ACCEPTED)
                .count();
        return List.of(new Trust(ActionType.CLOSE, TRUST_WINDOW_DAYS, accepted, decisions.size() - accepted));
    }

    record Trust(ActionType type, int windowDays, long accepted, long rejected) {}

    /** One audit entry, without its pipeline. A field that does not apply to the step is {@code null}. */
    record Step(
            AuditStep step,
            Instant recordedAt,
            String detail,
            ActionType actionType,
            String provider,
            String model,
            Double confidence,
            Double threshold,
            String decidedBy,
            Integer promptVersion) {

        static Step of(AuditEntry entry) {
            var by = Optional.ofNullable(entry.producedBy());
            return new Step(
                    entry.step(),
                    entry.recordedAt(),
                    entry.detail(),
                    entry.actionType(),
                    by.map(Provenance::provider).orElse(null),
                    by.map(Provenance::model).orElse(null),
                    entry.confidence(),
                    entry.threshold(),
                    entry.decider().inWords(),
                    entry.promptVersion());
        }
    }
}
