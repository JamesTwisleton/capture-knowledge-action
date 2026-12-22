package com.cka.evals;

import com.cka.core.WorkItem;
import java.util.List;
import java.util.Map;

/** Anything that can be measured: a string match, an LLM, Jev. It sees what production would send. */
interface Contender {

    /** What the report calls it, for example "Ticket numbers, no AI (baseline)". */
    String name();

    /** The model and prompt version, or whatever else would change the answers. */
    String version();

    /** Whether its scores claim to be probabilities. If not, the report does not judge them as such. */
    boolean calibrated();

    /** Scores every ticket, whatever the passage says: a missing score is an error, not a zero. */
    Scores score(String passage, List<WorkItem> tickets);

    /**
     * @param tickets   by ticket id, how likely it is that the passage discusses it, from 0 to 1
     * @param unlisted  how likely it is that it refers to a ticket that is not in the list
     * @param costInUsd what this one answer cost
     */
    record Scores(Map<String, Double> tickets, double unlisted, double costInUsd) {}
}
