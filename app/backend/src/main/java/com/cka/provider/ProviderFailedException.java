package com.cka.provider;

/** A step failed, and the step knows which kind of provider was the reason. */
public class ProviderFailedException extends RuntimeException {

    /** The word in {@code cka.provider.<capability>}. */
    private final String capability;

    public ProviderFailedException(String capability, String message, Throwable cause) {
        super(message, cause);
        this.capability = capability;
    }

    public String capability() {
        return capability;
    }
}
