package com.cka.core.event;

import com.cka.core.Action;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * An action awaiting a human's accept or reject in triage. Terminal in the pipeline (PRD 7.1).
 *
 * @param heldBack why a trial stopped CKA from doing it by itself, or {@code null} if none did (T28)
 */
@Builder
public record ActionProposed(
        @NonNull String pipelineId,
        @NonNull UUID chainId,
        @NonNull Action action,
        @Nullable String heldBack) implements PipelineEvent {}
