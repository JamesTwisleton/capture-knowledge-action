package com.cka.provider.workitem;

import java.time.Instant;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;

/**
 * Why CKA closed a work item, as facts for the provider to format. {@link CommentPolicy} decides what it holds.
 *
 * @param chainId    the capture that led to it, which is also what identifies this close
 * @param meeting    the meeting's title, or {@code null} if CKA could not store the meeting
 * @param capturedAt when CKA captured the meeting
 * @param confidence how sure the decision provider was that closing was asked for, from 0 to 1
 * @param approvedBy the name of the person who approved it, or {@code null}
 * @param excerpt    what was said, or {@code null}
 */
@Builder
public record CloseReason(
        @NonNull UUID chainId,
        String meeting,
        @NonNull Instant capturedAt,
        double confidence,
        String approvedBy,
        String excerpt) {}
