package com.cka.provider.triage;

import java.time.Instant;
import java.util.UUID;

/** One meeting as the API shows it: {@code meetings.json} is the contract. */
public record TriagedMeeting(
        UUID chainId,
        String title,
        String contentType,
        String sourceUri,
        Instant capturedAt,
        State state,
        Counts actions,
        int unmatched) {

    public enum State {
        /** Captured, and its note is not written yet. */
        SUMMARISING,
        STORED
    }

    /** An action that is being applied, was accepted in a trial, or whose failure was dismissed, is in none of these. */
    public record Counts(int pending, int applied, int failed, int rejected) {}
}
