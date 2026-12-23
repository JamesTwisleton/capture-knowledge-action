package com.cka.provider.triage;

/** Where an action has got to. T17 adds DISMISSED. */
public enum ActionState {
    /** Waits for a person. */
    PENDING,
    /** A person said yes, and it has not been done yet. */
    ACCEPTED,
    APPLIED,
    FAILED,
    REJECTED
}
