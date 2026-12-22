package com.cka.provider.decision.questions;

import com.cka.core.Provenance;
import java.time.Duration;
import java.util.Map;
import lombok.Builder;
import lombok.NonNull;

/**
 * What a model answered, and what it took. The evals compare providers on every field.
 *
 * @param probabilities the probability that the answer is yes, by question id
 * @param answeredBy    the vendor, and the exact model the response named
 * @param inputTokens   tokens sent, over every attempt; {@code null} if any attempt did not say
 * @param outputTokens  tokens received, on the same terms
 * @param latency       from the first request to the last response, waits between retries included
 * @param retries       requests made beyond the ones needed; each implementation says which it sees
 */
@Builder
public record Answers(
        @NonNull Map<String, Double> probabilities,
        @NonNull Provenance answeredBy,
        Integer inputTokens,
        Integer outputTokens,
        @NonNull Duration latency,
        int retries) {}
