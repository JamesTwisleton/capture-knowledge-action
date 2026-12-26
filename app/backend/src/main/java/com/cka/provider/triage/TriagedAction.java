package com.cka.provider.triage;

import com.cka.core.ActionType;
import java.time.Instant;
import java.util.UUID;

/**
 * One action as the API shows it: {@code actions.json} is the contract.
 *
 * @param meetingTitle {@code null} if the meeting itself could not be stored
 * @param error        what went wrong, when it failed
 * @param whyNotSwitch why no other provider can do a failed one instead, or {@code null} if it has not failed.
 *                     The ticket is in one tracker, so none ever can
 * @param decidedBy    who decided, in words, or {@code null} if nobody has or CKA acted by itself
 * @param inTrial      whether its meeting was in a trial (T28), so that nothing is ever done to the ticket
 */
public record TriagedAction(
        long id,
        UUID chainId,
        String meetingTitle,
        ActionType type,
        String workItemId,
        String excerpt,
        double confidence,
        double threshold,
        String provider,
        String model,
        Instant createdAt,
        ActionState state,
        String error,
        String decidedBy,
        Instant decidedAt,
        String whyNotSwitch,
        boolean inTrial) {}
