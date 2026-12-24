package com.cka.provider.triage;

import java.time.Instant;
import java.util.UUID;

/**
 * One time that a deleted meeting had been captured.
 *
 * @param cameBackAs the meeting's title if CKA holds it again, for example from a restored backup, and
 *                   otherwise {@code null}: the title is not kept
 */
public record DeletedMeeting(UUID chainId, String deletedBy, Instant deletedAt, String cameBackAs) {}
