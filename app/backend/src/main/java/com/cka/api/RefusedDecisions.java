package com.cka.api;

import com.cka.pipeline.TriageService.Refused;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** What a refused decision looks like, whichever endpoint it was sent to. */
@RestControllerAdvice
class RefusedDecisions {

    @ExceptionHandler
    ProblemDetail refused(Refused refused) {
        var status = switch (refused.why()) {
            case UNKNOWN -> HttpStatus.NOT_FOUND;
            case NOT_TOGETHER, INVALID -> HttpStatus.BAD_REQUEST;
            case NEEDS_A_PERSON -> HttpStatus.FORBIDDEN;
            case CONFLICT -> HttpStatus.CONFLICT;
            case NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
            case TRACKER_FAILED, STORE_FAILED -> HttpStatus.BAD_GATEWAY;
        };
        return ProblemDetail.forStatusAndDetail(status, refused.getMessage());
    }
}
