package com.cka.provider.decision;

import com.cka.core.MentionScores;
import com.cka.core.RequestedChange;
import com.cka.core.WorkItem;
import com.cka.provider.Provider;
import java.util.List;
import java.util.Optional;

/**
 * Calibrated classification and scoring (PRD 8.1): Jev, or an LLM-backed fallback in the
 * same shape. It answers questions and decides nothing; the gates are {@code ActionStage}'s.
 */
public interface DecisionProvider extends Provider {

    /**
     * Asks, about one passage, a yes/no question per open candidate ("this passage discusses this
     * ticket") and one more: "this passage refers to a ticket that is not listed". Closed
     * candidates count as listed. Every open candidate gets a score, and nothing else does;
     * {@code ActionStage} rejects any other answer.
     */
    MentionScores scoreMentions(String passage, List<WorkItem> candidatePool);

    /**
     * Whether this sentence asks for a change to this work item, and which. Empty if it asks for
     * none, or for one CKA cannot make. The trigger phrase and the item's id have already been
     * found in the sentence.
     */
    Optional<RequestedChange> requestedChange(String sentence, WorkItem item);
}
