package com.cka.provider.triage;

/** Where an action has got to. */
public enum ActionState {
    /** Waits for a person. */
    PENDING,
    /** A person accepted or retried it, and it has not been done yet. */
    ACCEPTED,
    APPLIED,
    FAILED,
    REJECTED,
    /** It failed, and a person said to stop trying. */
    DISMISSED
}
