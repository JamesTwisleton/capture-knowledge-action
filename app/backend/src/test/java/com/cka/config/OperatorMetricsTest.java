package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cka.provider.ProviderChecks;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.eventbus.RabbitEventBus;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.File;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("What waits and what has failed is counted, and a count that cannot be made is not guessed")
class OperatorMetricsTest {

    private final RabbitEventBus bus = mock(RabbitEventBus.class);
    private final FailedEvents failed = mock(FailedEvents.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MultiGauge waiting = MultiGauge.builder("waiting").register(registry);
    private final MultiGauge failures = MultiGauge.builder("failed").register(registry);
    private OperatorMetrics metrics;

    @BeforeEach
    void twoStepsOneFailing() {
        ObjectProvider<RabbitEventBus> onlyBus = mock();
        when(onlyBus.stream()).thenAnswer(_ -> Stream.of(bus));
        metrics = new OperatorMetrics(mock(ProviderChecks.class), onlyBus, failed, new File("none"));
        when(bus.waiting()).thenReturn(Map.of("summarise", 3L, "action", 0L));
        when(failed.countOpen()).thenReturn(Map.of("action", 2L));

        metrics.refresh(waiting, failures);
    }

    @Test
    @DisplayName("Each step has both numbers, 0 included")
    void everyStepIsCounted() {
        assertThat(numbers("waiting")).isEqualTo(Map.of("summarise", 3.0, "action", 0.0));
        assertThat(numbers("failed")).isEqualTo(Map.of("summarise", 0.0, "action", 2.0));
    }

    @Test
    @DisplayName("With the broker away, what waits is gone, not frozen, and what failed is still counted")
    void theBrokerIsAway() {
        when(bus.waiting()).thenThrow(new AmqpConnectException(null));

        metrics.refresh(waiting, failures);

        assertThat(numbers("waiting")).isEmpty();
        assertThat(numbers("failed")).isEqualTo(Map.of("action", 2.0));
    }

    @Test
    @DisplayName("With the database away, no failures are claimed rather than 0")
    void theDatabaseIsAway() {
        when(failed.countOpen()).thenThrow(new IllegalStateException("locked"));

        metrics.refresh(waiting, failures);

        assertThat(numbers("failed")).isEmpty();
    }

    @Test
    @DisplayName("Both are published under their names as soon as CKA starts")
    void theyArePublished() {
        metrics.bindTo(registry);

        try {
            await().until(() -> numbers("cka.events.failed").equals(Map.of("summarise", 0.0, "action", 2.0)));
            assertThat(numbers("cka.events.waiting")).isEqualTo(Map.of("summarise", 3.0, "action", 0.0));
        } finally {
            metrics.stop();
        }
    }

    private Map<String, Double> numbers(String name) {
        return registry.find(name).gauges().stream()
                .collect(Collectors.toMap(gauge -> gauge.getId().getTag("step"), gauge -> gauge.value()));
    }
}
