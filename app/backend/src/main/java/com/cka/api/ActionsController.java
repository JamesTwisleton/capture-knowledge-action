package com.cka.api;

import com.cka.pipeline.TriageService;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriagedAction;
import java.security.Principal;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** What CKA proposed and did, and a person's answer to it. */
@RestController
@RequestMapping("/api/actions")
@RequiredArgsConstructor
class ActionsController {

    private final TriageService triage;

    @GetMapping
    List<TriagedAction> list(
            @RequestParam(required = false) ActionState state, @RequestParam(defaultValue = "100") int limit) {
        if (limit < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be at least 1");
        }
        return triage.actions(state, limit);
    }

    @PostMapping("/accept")
    List<TriagedAction> accept(@RequestBody Decision request, Principal person) {
        return triage.accept(request.checkedIds(), person.getName());
    }

    @PostMapping("/reject")
    List<TriagedAction> reject(@RequestBody Decision request, Principal person) {
        return triage.reject(request.checkedIds(), person.getName());
    }

    @PostMapping(path = "/{id}/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
    TriagedAction retry(@PathVariable long id, Principal person) {
        return triage.retry(id, person.getName());
    }

    @PostMapping(path = "/{id}/dismiss", consumes = MediaType.APPLICATION_JSON_VALUE)
    TriagedAction dismiss(@PathVariable long id, Principal person) {
        return triage.dismissFailed(id, person.getName());
    }

    /** @param ids the ones the person saw, so that a proposal that came later is never swept in */
    record Decision(List<Long> ids) {

        List<Long> checkedIds() {
            if (ids == null || ids.isEmpty() || ids.stream().anyMatch(Objects::isNull)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids must name at least one action");
            }
            return ids;
        }
    }
}
