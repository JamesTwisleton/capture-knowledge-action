package com.cka.provider.triage;

import com.cka.core.ActionType;
import java.time.Instant;
import java.util.UUID;

/**
 * One action as the API shows it: {@code actions.json} is the contract.
 *
 * @param meetingTitle {@code null} for a meeting captured before CKA kept a list of them
 * @param error        what went wrong, when it failed
 * @param decidedBy    who decided, or {@code null} if nobody has or CKA acted by itself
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
        Instant decidedAt) {}
