package com.cka.provider.workitem;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;

/**
 * What CKA says on a work item that a meeting discussed. Each tracker has its own way of writing
 * it, so this holds the facts and the provider does the formatting.
 *
 * @param chainId      the capture that led to it
 * @param meeting      the meeting's title, which is also what identifies the meeting
 * @param capturedAt   when CKA captured the meeting; nothing in the core records when it was held
 * @param pageLocation where its notes are
 * @param excerpt      what was said, or {@code null}; {@link CommentPolicy} decides
 */
@Builder(toBuilder = true)
public record MeetingComment(
        @NonNull UUID chainId,
        @NonNull String meeting,
        @NonNull Instant capturedAt,
        @NonNull String pageLocation,
        String excerpt) {

    /** What identifies the meeting in a tracker. A title can hold anything, so it is not used as it is. */
    String meetingHash() {
        return hash(meeting);
    }

    static String hash(String meeting) {
        try {
            var sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(meeting.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
