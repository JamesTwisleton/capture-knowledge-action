package com.cka.api;

import com.cka.pipeline.TriageService;
import com.cka.provider.triage.UnmatchedMention;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * A person's answer to talk that may be about a ticket CKA could not name. JSON only, although
 * dismissing says nothing in its body: a form on another website can post anything else unasked.
 */
@RestController
@RequestMapping(path = "/api/unmatched-mentions/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
@CrossOrigin(origins = "${cka.api.allowed-origin}")
@RequiredArgsConstructor
class UnmatchedMentionsController {

    private final TriageService triage;
    private final DecidingPerson person;

    @PostMapping("/link")
    UnmatchedMention link(@PathVariable long id, @RequestBody Link request) {
        if (request.workItemId() == null || request.workItemId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "workItemId must name a ticket");
        }
        return triage.link(id, request.workItemId(), person.name());
    }

    @PostMapping("/dismiss")
    UnmatchedMention dismiss(@PathVariable long id) {
        return triage.dismiss(id, person.name());
    }

    record Link(String workItemId) {}
}
