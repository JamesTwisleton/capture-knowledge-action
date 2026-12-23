package com.cka.provider.decision.questions;

import com.cka.core.Provenance;
import java.time.Duration;
import java.util.Map;
import lombok.Builder;
import lombok.NonNull;

/**
 * What a model answered, and what it took.
 *
 * @param probabilities the probability that the answer is yes, by question id
 * @param answeredBy    the vendor, and the exact model the response named
 * @param inputTokens   tokens sent, over every attempt that was answered; {@code null} if one did not say
 * @param outputTokens  tokens received, on the same terms
 * @param latency       from the first request to the last response, waits between retries included
 * @param retries       requests repeated. An LLM's counts corrections only, so do not compare it with Jev's
 */
@Builder
public record Answers(
        @NonNull Map<String, Double> probabilities,
        @NonNull Provenance answeredBy,
        Integer inputTokens,
        Integer outputTokens,
        @NonNull Duration latency,
        int retries) {}
