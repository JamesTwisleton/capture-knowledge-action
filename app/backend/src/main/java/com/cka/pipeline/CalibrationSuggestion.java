package com.cka.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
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
public record CalibrationSuggestion(
        @NonNull Kind kind,
        Double from,
        Double to,
        int supporting,
        int decisions,
        @JsonIgnore @NonNull Duration window) {

    @JsonProperty
    long windowDays() {
        return window.toDays();
    }

    /** How weak the evidence is, for the screen to show beside the suggestion. */
    @JsonProperty
    String caution() {
        return switch (kind) {
            case LOWER_THRESHOLD ->
                "Every decision counted here agreed, but that can be luck, and each new decision is another chance "
                        + "for a lucky run. In simulations with 36 decisions, up to 6 teams in 10 were told within a "
                        + "year to lower a line that should have stayed; with fewer, luck wins more often. Nobody "
                        + "reviews automatic comments, so CKA cannot tell you later if this was wrong.";
            case RAISE_FLOOR ->
                "Every decision counted here agreed, but that can be luck, and each new decision is another chance "
                        + "for a lucky run. Nobody will see mentions below the new floor, so if this is wrong, real "
                        + "tickets are missed without a sign.";
            case CHANGE_MODEL ->
                "This says that tickets are being missed, not that another model would find them. It can also be luck: "
                        + "in simulations where only half of these mentions were real tickets, up to 2 teams in 3 still "
                        + "saw this within a year.";
        };
    }

    enum Kind {
        /** Comment without asking from a lower score. */
        LOWER_THRESHOLD,
        /** Ignore more low scores. Nobody sees them again, and the banner has to say so. */
        RAISE_FLOOR,
        /** Real tickets are being missed, so try another decision provider or model. */
        CHANGE_MODEL
    }
}
