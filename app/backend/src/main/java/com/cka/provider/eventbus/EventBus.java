package com.cka.provider.eventbus;

import com.cka.core.event.PipelineEvent;
import com.cka.provider.Provider;
import java.util.function.Consumer;

/**
 * Publish and subscribe, deliberately simple (PRD 8.1). Every handoff in the pipeline goes
 * through here: no stage, and no provider, calls the next one directly.
 *
 * <p>Delivery and ordering guarantees beyond the basics stay out of this interface. Don't add
 * acknowledgements or partitions to it to suit one broker: every implementation then has to
 * honour them, the in-memory one used by tests included.
 */
public interface EventBus extends Provider {

    /**
     * Returns once the event is safely handed over. An event nobody subscribes to is discarded.
     *
     * @throws UnconfirmedException if the event may have been delivered, so publishing it again may
     *     repeat work. Any other exception means it was not sent.
     */
    void publish(PipelineEvent event);

    /**
     * Calls {@code handler} with every published event that is an instance of {@code type}.
     * Subscribing to {@link PipelineEvent} itself receives every event.
     *
     * @param name how the subscriber is found again after a restart, so that it misses nothing
     *     published meanwhile. Unique, and permanent once released.
     */
    <E extends PipelineEvent> void subscribe(String name, Class<E> type, Consumer<? super E> handler);

    /**
     * Publishes what a step has made. If that fails, the exception carries it, so that a retry can hand it
     * on instead of making it again: a summary is paid for, and a note is a file.
     */
    static void handOver(EventBus bus, PipelineEvent made) {
        try {
            bus.publish(made);
        } catch (RuntimeException e) {
            throw new HandoverException(made, e);
        }
    }

    class HandoverException extends RuntimeException {

        private final transient PipelineEvent event;

        HandoverException(PipelineEvent event, RuntimeException cause) {
            super("Could not hand on what was made: " + cause.getMessage(), cause);
            this.event = event;
        }

        PipelineEvent event() {
            return event;
        }
    }

    class UnconfirmedException extends RuntimeException {
        public UnconfirmedException(String message) {
            super(message);
        }
    }
}
