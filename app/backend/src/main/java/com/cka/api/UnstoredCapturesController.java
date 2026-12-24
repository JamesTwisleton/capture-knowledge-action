package com.cka.api;

import com.cka.pipeline.FailedSteps;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.UnstoredCapture;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
@CrossOrigin(origins = "${cka.api.allowed-origin}")
@RequiredArgsConstructor
class UnstoredCapturesController {

    private final CapturedItems captured;
    private final FailedSteps failed;

    @GetMapping
    List<UnstoredCapture> list() {
        var failing = failed.unfinishedMeetings();
        return captured.unstored().stream()
                .filter(meeting -> !failing.contains(meeting.title()))
                .toList();
    }

    /**
     * The title in the body rather than the path: a meeting's name is a person's free text, and
     * a slash in it would be read as another path segment, or refused by Tomcat when encoded.
     */
    @PostMapping("/retry")
    ResponseEntity<Void> retry(@RequestBody Retry request) {
        return !failed.unfinishedMeetings().contains(request.title()) && captured.retry(request.title())
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    record Retry(String title) {}
}
