package com.cka.api;

import com.cka.demo.DemoReset;
import com.cka.provider.decision.DecisionFailedException;
import com.cka.provider.workitem.TrackerException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The demo's reset button (T19). The first press takes about a minute, and nothing answers before it is done. */
@RestController
@RequiredArgsConstructor
class DemoController {

    private final ObjectProvider<DemoReset> demo;

    @PostMapping("/api/demo/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@RequestBody Reset request) {
        var reset = demo.getIfAvailable();
        if (reset == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "CKA is not in demo mode");
        }
        try {
            reset.reset(request.repository());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage(), e);
        } catch (TrackerException | DecisionFailedException e) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Reset stopped, and no notes or history were deleted: " + e.getMessage() + ". Try again",
                    e);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "Reset stopped halfway. Try again: " + e.getMessage(), e);
        }
    }

    /** @param repository the one the person means, so that a reset meant for another CKA does nothing here */
    record Reset(String repository) {}
}
