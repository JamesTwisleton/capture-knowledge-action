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
     */
    <E extends PipelineEvent> void subscribe(Class<E> type, Consumer<? super E> handler);

    /**
     * The same, for a subscriber that must not miss events while it is not running. {@code name}
     * is how it is found again after a restart, so it is unique, and permanent once released.
     */
    <E extends PipelineEvent> void subscribe(String name, Class<E> type, Consumer<? super E> handler);

    class UnconfirmedException extends RuntimeException {
        public UnconfirmedException(String message) {
            super(message);
        }
    }
}
