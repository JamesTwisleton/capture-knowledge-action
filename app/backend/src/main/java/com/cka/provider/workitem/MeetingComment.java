package com.cka.provider.workitem;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * What CKA says on a work item that a meeting discussed. Each tracker has its own way of writing
 * it, so this holds the facts and the provider does the formatting.
 *
 * @param chainId      the capture that led to it
 * @param sourceId     which meeting, by {@code CapturedContent.sourceId}: it says whether a comment is about this one
 * @param meeting      the meeting's title, which another may share
 * @param capturedAt   when CKA captured the meeting; nothing in the core records when it was held
 * @param pageLocation where its notes are
 * @param excerpt      what was said, or {@code null}; {@link CommentPolicy} decides
 */
@Builder(toBuilder = true)
public record MeetingComment(
        @NonNull UUID chainId,
        @NonNull String sourceId,
        @NonNull String meeting,
        @NonNull Instant capturedAt,
        @NonNull String pageLocation,
        @Nullable String excerpt) {

    /** What identifies the meeting in a tracker. A source ID can hold anything, so it is not used as it is. */
    String meetingHash() {
        return hash(sourceId);
    }

    static String hash(String text) {
        try {
            var sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
