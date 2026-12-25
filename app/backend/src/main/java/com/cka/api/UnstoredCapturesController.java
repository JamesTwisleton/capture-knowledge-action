package com.cka.api;

import com.cka.config.PipelineConfiguration;
import com.cka.pipeline.FailedSteps;
import com.cka.pipeline.Meetings;
import com.cka.provider.PipelineProviders;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Meetings that were captured and never stored, and a way to ask for one again.
 *
 * <p>Nothing retries these by itself. A timer would either recapture every meeting each hour
 * while the LLM is switched off, paying for nothing, or give up and lose them; a person knows
 * which of those they are in, so the list is shown to them and the retry is theirs.
 *
 * <p>One whose summary or note failed is in {@code /api/failed-steps} instead, where a retry does only what
 * is missing. Offered in both places, it could be summarised twice. Dismissed there, it is listed here.
 *
 * <p>A meeting is listed from the moment it is captured, so one still waiting its turn is here
 * too, and retrying that one pays for it twice.
 */
@RestController
@RequestMapping("/api/captures/unstored")
@RequiredArgsConstructor
class UnstoredCapturesController {

    private final Meetings meetings;
    private final CapturedItems captured;
    private final FailedSteps failed;
    private final PipelineProviders providers;

    @GetMapping
    List<UnstoredCapture> list() {
        return meetings.unstored();
    }

    /**
     * The ID in the body rather than the path: it can hold a meeting's name, and a slash in that
     * would be read as another path segment, or refused by Tomcat when encoded.
     */
    @PostMapping("/retry")
    ResponseEntity<Void> retry(@RequestBody Retry request) {
        if (failed.unfinishedMeetings().contains(request.sourceId())
                || captured.unstored().stream()
                        .noneMatch(meeting -> meeting.sourceId().equals(request.sourceId()))) {
            return ResponseEntity.notFound().build();
        }
        if (!canFind(request.sourceId())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "CKA cannot find this meeting's recording in the folder it watches now, so it cannot capture it again");
        }
        return captured.retry(request.sourceId())
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    /** A retry forgets the meeting, so it would be lost if nothing could find it again (T25). */
    private boolean canFind(String sourceId) {
        try {
            return providers
                    .current(PipelineConfiguration.PIPELINE_ID)
                    .watcher()
                    .filter(watcher -> watcher.has(sourceId))
                    .isPresent();
        } catch (RuntimeException e) {
            return false;
        }
    }

    record Retry(String sourceId) {}
}
