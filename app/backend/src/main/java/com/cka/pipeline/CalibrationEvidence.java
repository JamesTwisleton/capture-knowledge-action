package com.cka.pipeline;

import com.cka.core.Provenance;
import java.time.Instant;
import java.util.List;
import lombok.Builder;
import lombok.NonNull;

/**
 * What {@link Calibration} argues from: one pipeline's lines, and what people decided there.
 *
 * @param automatic at or above it, CKA comments without asking
 * @param floor     below it, a mention is ignored
 * @param current   the decision provider and model in use now
 * @param comments  accepted and rejected proposals to comment. Closings do not belong here
 * @param unmatched unmatched mentions that a person linked to a ticket or dismissed
 */
@Builder
record CalibrationEvidence(
        @NonNull Line automatic,
        @NonNull Line floor,
        @NonNull Provenance current,
        @NonNull List<Decision> comments,
        @NonNull List<Decision> unmatched) {

    /** @param movedAt when a person last changed it, or {@link Instant#EPOCH} if nobody has */
    record Line(double value, @NonNull Instant movedAt) {}

    /**
     * @param score    the confidence the person was shown, from 0 to 1
     * @param real     the person said the ticket was meant: accepted, or linked
     * @param heldBack the score reached the automatic line it was compared with, but CKA held it
     *                 back: the meeting had used up its automatic comments, or somebody had turned it
     *                 down before, so a person was asked
     * @param inBulk   one click decided several, as "accept all" does. Unmatched mentions are resolved
     *                 one at a time
     * @param decidedAt never later than the time suggestions are asked for, which nothing here checks
     * @param scoredBy the decision provider and model behind the score
     */
    @Builder(toBuilder = true)
    record Decision(
            double score,
            boolean real,
            boolean heldBack,
            boolean inBulk,
            @NonNull Instant decidedAt,
            @NonNull Provenance scoredBy) {

        Decision {
            // Written this way round so that NaN, which would never block a move, is refused too.
            if (!(score >= 0 && score <= 1)) {
                throw new IllegalArgumentException("a score must be from 0 to 1, but was " + score);
            }
        }
    }
}
