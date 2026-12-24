package com.cka.core;

import lombok.Builder;
import lombok.NonNull;

/**
 * A change somebody asked for in a sentence that passed the intent check (PRD 9.1).
 *
 * @param type       what was asked for; never a comment, which changes nothing
 * @param confidence the decision provider's confidence that this was asked for, from 0 to 1
 * @param scoredBy   the decision provider and model that judged it
 */
@Builder
public record RequestedChange(
        @NonNull ActionType type,
        @NonNull Double confidence,
        @NonNull Provenance scoredBy) {

    public RequestedChange {
        if (type == ActionType.COMMENT) {
            throw new IllegalArgumentException("a comment is not a change to a work item");
        }
        Probability.require(confidence);
    }
}
