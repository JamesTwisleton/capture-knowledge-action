package com.cka.provider.triage;

import com.cka.core.Provenance;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.UUID;

/**
 * Talk that may be about a ticket CKA was not shown, as the API shows it:
 * {@code unmatched-mentions.json} is the contract.
 *
 * @param state      OPEN, until a person makes it LINKED or DISMISSED
 * @param workItemId the ticket a person linked it to
 * @param inTrial    whether its meeting was in a trial (T28), so that linking it posts nothing
 * @param threshold  the mention floor its confidence was compared with
 */
public record UnmatchedMention(
        long id,
        UUID chainId,
        String meetingTitle,
        String excerpt,
        double confidence,
        Instant foundAt,
        String state,
        String workItemId,
        String decidedBy,
        boolean inTrial,
        @JsonIgnore Provenance scoredBy,
        @JsonIgnore double threshold) {

    public static final String OPEN = "OPEN";
}
