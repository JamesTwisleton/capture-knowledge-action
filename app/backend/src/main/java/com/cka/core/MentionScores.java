package com.cka.core;

import java.util.Map;
import lombok.Builder;
import lombok.NonNull;

/**
 * What the decision provider answered about one passage: a separate yes/no question per ticket,
 * so the scores do not share a total and two tickets in one passage can both be near 1.
 *
 * @param byWorkItemId how likely it is that the passage discusses each ticket, from 0 to 1
 * @param notListed    how likely it is that the passage refers to a ticket that was not listed
 * @param scoredBy     the decision provider and model that answered
 */
@Builder
public record MentionScores(
        @NonNull Map<String, Double> byWorkItemId,
        @NonNull Double notListed,
        @NonNull Provenance scoredBy) {

    public MentionScores {
        byWorkItemId = Map.copyOf(byWorkItemId);
        byWorkItemId.values().forEach(Probability::require);
        Probability.require(notListed);
    }
}
