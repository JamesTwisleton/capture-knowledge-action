package com.cka.provider.triage;

import java.time.Instant;
import java.util.UUID;

/**
 * One chain of a deleted meeting. It has one for each time it was captured, as far as CKA knew.
 *
 * @param cameBackAs the meeting's title if CKA holds it again, for example from a restored backup, and
 *                   otherwise {@code null}: the title is not kept.
 *                   A note that came back goes unnoticed while the vault cannot be read
 */
public record DeletedMeeting(UUID chainId, String deletedBy, Instant deletedAt, String cameBackAs) {}
