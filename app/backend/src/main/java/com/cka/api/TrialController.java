package com.cka.api;

import com.cka.config.PipelineConfiguration;
import com.cka.pipeline.Trial;
import com.cka.provider.triage.TrialStore;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The trial (T28). */
@RestController
@RequestMapping("/api/trial")
@RequiredArgsConstructor
class TrialController {

    private final Trial trial;
    private final TrialStore store;

    @GetMapping
    State state() {
        return new State(store.mode(), store.meetings(PipelineConfiguration.PIPELINE_ID));
    }

    @PutMapping
    State change(@RequestBody Switch request, Principal person) {
        if (request.on() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "on must be true or false");
        }
        trial.switchTo(request.on(), person.getName());
        return state();
    }

    @PostMapping("/meetings/{chainId}/tickets")
    TrialStore.Meeting list(@PathVariable UUID chainId, @RequestBody Tickets request, Principal person) {
        return trial.list(chainId, request.checked(), person.getName());
    }

    record State(TrialStore.Mode mode, List<TrialStore.Meeting> meetings) {}

    record Switch(Boolean on) {}

    /** @param tickets empty if no ticket was discussed */
    record Tickets(List<String> tickets) {

        /** People write #142, and CKA stores 142. Refuses a word, because the list can never be corrected. */
        List<String> checked() {
            if (tickets == null
                    || !tickets.stream().allMatch(ticket -> ticket != null && ticket.matches("\\s*#?[\\w-]*\\d\\s*"))) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "tickets must be a list of ticket numbers, which can be empty");
            }
            return tickets.stream()
                    .map(ticket -> ticket.strip().replaceFirst("^#", ""))
                    .distinct()
                    .toList();
        }
    }
}
