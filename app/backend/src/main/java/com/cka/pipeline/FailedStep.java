package com.cka.pipeline;

import com.cka.provider.eventbus.FailedEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A step CKA could not finish, as the API shows it: {@code failed-steps.json} is the contract.
 *
 * @param step         {@code summarise}, {@code knowledge}, {@code action}, {@code audit} or {@code triage}
 * @param switchTo     the other provider that could do this step, or {@code null}
 * @param whyNotSwitch why there is none, or {@code null}
 */
public record FailedStep(
        long id,
        UUID chainId,
        String meetingTitle,
        String step,
        String error,
        Instant failedAt,
        FailedEvent.State state,
        String switchTo,
        String whyNotSwitch) {}
