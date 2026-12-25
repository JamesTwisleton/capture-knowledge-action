package com.cka.provider.eventbus;

import java.time.Instant;
import java.util.UUID;

/**
 * A step CKA could not finish for one event.
 *
 * @param chainId        {@code null} if the event cannot be read
 * @param sourceId       which meeting, by {@code CapturedContent.sourceId}, or {@code null} if nothing says it
 * @param title          the meeting's, or {@code null} if nothing says it
 * @param subscriber     whose step it was: the name it subscribed with
 * @param decisionFailed whether the decision provider is what failed, so that another one may do better
 */
public record FailedEvent(
        long id,
        UUID chainId,
        String sourceId,
        String title,
        String subscriber,
        String error,
        boolean decisionFailed,
        Instant failedAt,
        State state) {

    public enum State {
        FAILED,
        /** Being done again, because a person asked for it or RabbitMQ gave it out again. */
        RETRYING,
        DONE,
        DISMISSED
    }
}
