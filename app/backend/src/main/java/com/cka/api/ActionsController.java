package com.cka.api;

import com.cka.pipeline.TriageService;
import com.cka.pipeline.TriageService.Refused;
import com.cka.provider.triage.ActionState;
import com.cka.provider.triage.TriagedAction;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** What CKA proposed and did, and a person's answer to it. */
@RestController
@RequestMapping("/api/actions")
@CrossOrigin(origins = "${cka.api.allowed-origin}")
class ActionsController {

    private final TriageService triage;
    private final String userName;

    ActionsController(TriageService triage, @Value("${cka.user-name}") String userName) {
        this.triage = triage;
        this.userName = userName;
    }

    @GetMapping
    List<TriagedAction> list(
            @RequestParam(required = false) ActionState state, @RequestParam(defaultValue = "100") int limit) {
        if (limit < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be at least 1");
        }
        return triage.actions(state, limit);
    }

    @PostMapping("/accept")
    List<TriagedAction> accept(@RequestBody Decision request) {
        return triage.accept(request.checkedIds(), person());
    }

    @PostMapping("/reject")
    List<TriagedAction> reject(@RequestBody Decision request) {
        return triage.reject(request.checkedIds(), person());
    }

    /**
     * Whose name goes on a decision, never taken from the request. One name per installation until
     * T26's sign-in: then this and the setting go, and both methods above take a {@code Principal}.
     */
    private String person() {
        if (userName.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Set CKA_USER_NAME in app/.env and run docker compose up -d, so that the decision has a name on it");
        }
        return userName.strip();
    }

    @ExceptionHandler
    ProblemDetail refused(Refused refused) {
        var status = switch (refused.why()) {
            case UNKNOWN -> HttpStatus.NOT_FOUND;
            case NOT_TOGETHER -> HttpStatus.BAD_REQUEST;
            case NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ProblemDetail.forStatusAndDetail(status, refused.getMessage());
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
