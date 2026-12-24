package com.cka.api;

import com.cka.pipeline.FailedStep;
import com.cka.pipeline.FailedSteps;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The steps CKA could not finish, and a person's answer to each. */
@RestController
@RequestMapping("/api/failed-steps")
@CrossOrigin(origins = "${cka.api.allowed-origin}")
@RequiredArgsConstructor
class FailedStepsController {

    private final FailedSteps failed;
    private final DecidingPerson person;

    @GetMapping
    List<FailedStep> list() {
        return failed.open();
    }

    @PostMapping(path = "/{id}/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
    FailedStep retry(@PathVariable long id) {
        return failed.retry(id, person.name());
    }

    @PostMapping(path = "/{id}/switch", consumes = MediaType.APPLICATION_JSON_VALUE)
    FailedStep switchProvider(@PathVariable long id) {
        return failed.switchProvider(id, person.name());
    }

    @PostMapping(path = "/{id}/dismiss", consumes = MediaType.APPLICATION_JSON_VALUE)
    FailedStep dismiss(@PathVariable long id) {
        return failed.dismiss(id, person.name());
    }
}
