package com.cka.provider.decision;

/** The decision provider is what failed, so another one may do better (T17). */
public class DecisionFailedException extends RuntimeException {

    public DecisionFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
