package com.cka.provider.triage;

import java.time.Instant;
import java.util.UUID;

/**
 * Talk that may be about a ticket CKA was not shown, as the API shows it:
 * {@code unmatched-mentions.json} is the contract.
 *
 * @param state      OPEN until T23 lets a person link or dismiss it
 * @param workItemId the ticket a person linked it to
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
        String decidedBy) {}
