package com.cka.provider.workitem;

/**
 * GitHub refused a request, or could not be reached. The message says what was being attempted
 * and what GitHub answered, and never holds the token.
 */
public class GitHubException extends RuntimeException {

    private final Integer status;

    GitHubException(String message, Integer status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** GitHub's HTTP status, or {@code null} if there was no usable answer. */
    public Integer status() {
        return status;
    }
}
