package com.cka.config;

import com.cka.provider.ProviderChecks;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.eventbus.RabbitEventBus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.TimeGauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What an operator needs that nothing else measures (T27): what waits, what has failed, and when each
 * connection and the backup last worked. {@code docs/metrics.md} lists every metric.
 *
 * <p>Times are given as moments, which is Prometheus' convention: a check that stops running then looks older
 * and older. One that has never succeeded is 0, so that an alert on its age goes off.
 */
@Slf4j
@Component
class OperatorMetrics implements MeterBinder {

    private static final long REFRESH_SECONDS = 15;

    private final ProviderChecks checks;
    private final ObjectProvider<RabbitEventBus> bus;
    private final FailedEvents failed;

    private final File backupMarker;

    // Not asked when the metrics are read: a broker that hangs would then hide every other metric too.
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().factory());

    /** @param backupMarker what {@code backup.sh} touches after a backup that it has checked */
    OperatorMetrics(
            ProviderChecks checks,
            ObjectProvider<RabbitEventBus> bus,
            FailedEvents failed,
            @Value("${cka.backup.marker}") File backupMarker) {
        this.checks = checks;
        this.bus = bus;
        this.failed = failed;
        this.backupMarker = backupMarker;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (var check : checks.latest()) {
            if (check.state() == ProviderChecks.State.OFF) {
                continue;
            }
            var name = check.capability();
            Gauge.builder("cka.connection.up", checks, all -> all.isUp(name) ? 1 : 0)
                    .description("Whether the last check of this connection succeeded")
                    .tag("connection", name)
                    .register(registry);
            TimeGauge.builder(
                            "cka.connection.last.success.timestamp",
                            checks,
                            TimeUnit.MILLISECONDS,
                            all -> all.lastSuccess(name).toEpochMilli())
                    .description("When a check of this connection last succeeded. 0 if never since CKA started")
                    .tag("connection", name)
                    .register(registry);
        }
        TimeGauge.builder("cka.backup.last.success.timestamp", backupMarker, TimeUnit.MILLISECONDS, File::lastModified)
                .description("When a backup last succeeded. 0 if never")
                .register(registry);

        var waiting = MultiGauge.builder("cka.events.waiting")
                .description("Events in each step's queue, not counting the one being handled")
                .register(registry);
        var failures = MultiGauge.builder("cka.events.failed")
                .description("Events each step could not handle, until a person retries or dismisses them")
                .register(registry);
        timer.scheduleWithFixedDelay(() -> refresh(waiting, failures), 0, REFRESH_SECONDS, TimeUnit.SECONDS);
    }

    void refresh(MultiGauge waiting, MultiGauge failures) {
        var queues = count(
                () -> bus.stream().findFirst().map(RabbitEventBus::waiting).orElse(Map.of()));
        waiting.register(rows(queues), true);
        failures.register(
                rows(count(() -> {
                    // 0 for a step with none, so that "no failures" and "could not count" look different.
                    var open = new TreeMap<String, Long>();
                    queues.keySet().forEach(step -> open.put(step, 0L));
                    open.putAll(failed.countOpen());
                    return open;
                })),
                true);
    }

    /** Empty if there is no answer, which removes the numbers: an old one would look like a current one. */
    private static Map<String, Long> count(Supplier<Map<String, Long>> source) {
        try {
            return source.get();
        } catch (Throwable e) { // An Error too, or the timer would stop.
            log.debug("Could not count events", e);
            return Map.of();
        }
    }

    private static List<MultiGauge.Row<?>> rows(Map<String, Long> counts) {
        return counts.entrySet().stream()
                .<MultiGauge.Row<?>>map(count -> MultiGauge.Row.of(Tags.of("step", count.getKey()), count.getValue()))
                .toList();
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}
