package com.cka.config;

import com.cka.core.event.PipelineEvent;
import com.cka.provider.ProviderHealth;
import com.cka.provider.eventbus.EventBus;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;

/** The same bus, except that every step on it is timed and every event counted (T27). */
@RequiredArgsConstructor
class MeasuredEventBus implements EventBus {

    private final EventBus real;
    private final ObservationRegistry observations;

    @Override
    public void publish(PipelineEvent event) {
        real.publish(event);
        Metrics.counter("cka.events.published", "event", event.getClass().getSimpleName())
                .increment();
    }

    @Override
    public <E extends PipelineEvent> void subscribe(String name, Class<E> type, Consumer<? super E> handler) {
        real.subscribe(name, type, event -> measure(name, () -> handler.accept(event)));
    }

    /** Gives {@code cka.step}, how long each took and what stopped it, and {@code cka.step.active}, those running. */
    void measure(String step, Runnable work) {
        Observation.createNotStarted("cka.step", observations)
                .lowCardinalityKeyValue("step", step)
                .observe(work);
    }

    @Override
    public ProviderHealth checkHealth() {
        return real.checkHealth();
    }
}
