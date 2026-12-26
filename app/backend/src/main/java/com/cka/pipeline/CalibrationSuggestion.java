package com.cka.pipeline;

import java.time.Duration;
import lombok.Builder;
import lombok.NonNull;

/**
 * Something for a person to agree to. Nothing here changes a setting (PRD 9.2).
 *
 * @param from       the line now, or {@code null} for {@link Kind#CHANGE_MODEL}
 * @param to         where it would move, or {@code null} for {@link Kind#CHANGE_MODEL}
 * @param supporting how many of the decisions argue for this
 * @param decisions  how many decisions it was judged on
 * @param window     how far back they go
 */
@Builder
record CalibrationSuggestion(
        @NonNull Kind kind,
        Double from,
        Double to,
        int supporting,
        int decisions,
        @NonNull Duration window) {

    enum Kind {
        /** Comment without asking from a lower score. */
        LOWER_THRESHOLD,
        /** Ignore more low scores. Nobody sees them again, and the banner has to say so. */
        RAISE_FLOOR,
        /** Real tickets are being missed, so try another decision provider or model. */
        CHANGE_MODEL
    }
}
