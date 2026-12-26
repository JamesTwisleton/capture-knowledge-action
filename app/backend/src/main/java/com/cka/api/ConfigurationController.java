package com.cka.api;

import com.cka.config.ConfigurationProposals;
import com.cka.config.ConfigurationProposals.InUse;
import com.cka.config.ConfigurationProposals.Proposal;
import com.cka.core.Decider;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The settings in use, the changes proposed to them, and a person's answer (T25). */
@RestController
@RequestMapping("/api/configuration")
@RequiredArgsConstructor
class ConfigurationController {

    private static final int SHOWN = 100;

    private final ConfigurationProposals proposals;

    @GetMapping
    InUse inUse() {
        return proposals.inUse();
    }

    @GetMapping("/proposals")
    List<Proposal> newest() {
        return proposals.newest(SHOWN);
    }

    @GetMapping("/proposals/{id}")
    Proposal find(@PathVariable long id) {
        return proposals.find(id);
    }

    @PostMapping("/proposals")
    Proposal propose(@RequestBody Request request, Principal person) {
        if (request.changes() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "changes must name each setting and its value");
        }
        return proposals.propose(request.changes(), Decider.human(person.getName()));
    }

    /** Answers at once, with the proposal in CHECKING. Ask for it again to see how that went. */
    @PostMapping(path = "/proposals/{id}/approve", consumes = MediaType.APPLICATION_JSON_VALUE)
    Proposal approve(@PathVariable long id, @RequestBody Approval approval, Principal person) {
        return proposals.approve(id, person.getName(), approval.includeOlder() == null ? 0 : approval.includeOlder());
    }

    /** What the page offers to include. Apart from the proposal, because it asks the folder. */
    @GetMapping("/proposals/{id}/older-recordings")
    OlderRecordings olderRecordings(@PathVariable long id) {
        return new OlderRecordings(proposals.olderRecordings(id));
    }

    @PostMapping(path = "/proposals/{id}/discard", consumes = MediaType.APPLICATION_JSON_VALUE)
    Proposal discard(@PathVariable long id, Principal person) {
        return proposals.discard(id, Decider.human(person.getName()));
    }

    /**
     * @param includeOlder how many older recordings the person was shown and wants captured. None if left out, and
     *                     refused if there are more by now
     */
    record Approval(Integer includeOlder) {}

    record OlderRecordings(int count) {}

    record Request(Map<String, String> changes) {}
}
