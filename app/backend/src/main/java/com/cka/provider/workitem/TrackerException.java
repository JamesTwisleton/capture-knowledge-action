package com.cka.provider.workitem;

/**
 * A tracker refused a request, or could not be reached. The message says what was being attempted
 * and what the tracker answered, and never holds a credential.
 */
public class TrackerException extends RuntimeException {

    private final Integer status;

    TrackerException(String message) {
        this(message, null, null);
    }

    TrackerException(String message, Integer status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** The tracker's HTTP status, or {@code null} if there was no usable answer. */
    public Integer status() {
        return status;
    }
}
