package com.cka.provider;

import com.cka.config.PipelineConfiguration;
import com.cka.provider.audit.AuditStore;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.eventbus.EventBus;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Checks the providers the page shows on a timer and remembers the answers, so that asking for them never waits
 * for a provider and never costs anything, however often the page asks.
 */
@Component
public class ProviderChecks {

    private static final Duration LIMIT = Duration.ofSeconds(5);
    private static final Duration INTERVAL = Duration.ofSeconds(60);

    /** Every minute would be 1,440 paid calls a day for each such provider, with nobody looking. */
    private static final Duration PAID_INTERVAL = Duration.ofHours(1);

    /** Also the wait after a start, or every restart of a development server would pay for a check. */
    private static final Duration SHORTEST_PAID_INTERVAL = Duration.ofMinutes(5);

    public enum State {
        UP,
        DOWN,
        OFF
    }

    /** @param checkedAt {@code null} if it never was */
    public record Status(String capability, State state, String detail, Instant checkedAt) {}

    /** Asked before each use, because the providers can change while CKA runs (T25). */
    private Supplier<Map<String, Provider>> now = Map::of;

    private final Map<String, Provider> providers = new LinkedHashMap<>();
    private final Clock clock;
    private final Instant startedAt;
    private final Duration limit;
    private final ScheduledExecutorService timer;
    private final Executor worker;
    private final Map<String, Status> latest = new LinkedHashMap<>();
    private final Map<String, Instant> lastSuccess = new HashMap<>();
    private final Set<String> running = new HashSet<>();

    @Autowired
    ProviderChecks(
            ObjectProvider<ContentListener> capture,
            PipelineProviders pipelines,
            ObjectProvider<EventBus> eventBus,
            ObjectProvider<AuditStore> audit,
            Clock clock) {
        this(
                clock,
                LIMIT,
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().daemon().factory()),
                // Not virtual: a hung disk would block the few real threads those share, this timer's too.
                task -> Thread.ofPlatform().daemon().start(task));
        add("capture", capture.getIfAvailable());
        follow(pipelines);
        add("eventbus", eventBus.getIfAvailable());
        add("audit", audit.getIfAvailable());
    }

    /** @param worker what runs a check, so that a test can run one while it waits */
    ProviderChecks(Clock clock, Duration limit, ScheduledExecutorService timer, Executor worker) {
        this.timer = timer;
        this.worker = worker;
        this.clock = clock;
        this.startedAt = clock.instant();
        this.limit = limit;
    }

    /** Checks whichever providers the pipeline has now. */
    final void follow(PipelineProviders pipelines) {
        now = () -> {
            var chosen = pipelines.current(PipelineConfiguration.PIPELINE_ID);
            var four = new LinkedHashMap<String, Provider>();
            four.put("knowledge", chosen.knowledge());
            four.put("llm", chosen.llm());
            four.put("decision", chosen.decision());
            four.put("workitem", chosen.workItems());
            return four;
        };
        now.get().forEach(this::add);
    }

    /** Also replaces: what the old one answered, or still will, says nothing about this one. */
    final void add(String capability, Provider provider) {
        running.remove(capability);
        latest.put(
                capability,
                provider == null
                        ? new Status(capability, State.OFF, "Not configured", null)
                        : new Status(capability, State.DOWN, "Not checked yet", null));
        if (provider == null) {
            providers.remove(capability);
        } else {
            providers.put(capability, provider);
        }
    }

    private void replaceChanged() {
        now.get().forEach((capability, provider) -> {
            if (provider != providers.get(capability)) {
                add(capability, provider);
            }
        });
    }

    /** What each provider last answered. */
    public synchronized List<Status> latest() {
        replaceChanged();
        return List.copyOf(latest.values());
    }

    public synchronized boolean isUp(String capability) {
        return latest.get(capability).state() == State.UP;
    }

    /** @return {@link Instant#EPOCH} if no check has succeeded since CKA started */
    public synchronized Instant lastSuccess(String capability) {
        return lastSuccess.getOrDefault(capability, Instant.EPOCH);
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        timer.scheduleWithFixedDelay(this::checkDue, 0, INTERVAL.toSeconds(), TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }

    synchronized void checkDue() {
        replaceChanged();
        providers.forEach((capability, provider) -> {
            // One that is still running is left to finish, so a hanging provider gets one call, not many.
            if (isDue(provider, latest.get(capability)) && running.add(capability)) {
                worker.execute(() -> finish(capability, provider, check(provider)));
                timer.schedule(() -> giveUp(capability, provider), limit.toMillis(), TimeUnit.MILLISECONDS);
            }
        });
    }

    private boolean isDue(Provider provider, Status last) {
        if (!provider.checkIsPaid()) {
            return true;
        }
        var since = last.checkedAt() == null ? startedAt : last.checkedAt();
        var wait = last.state() == State.UP ? PAID_INTERVAL : SHORTEST_PAID_INTERVAL;
        return !clock.instant().isBefore(since.plus(wait));
    }

    private static ProviderHealth check(Provider provider) {
        try {
            return Objects.requireNonNull(provider.checkHealth());
        } catch (Throwable e) { // An Error too, or this provider would never be checked again.
            return ProviderHealth.down("The check failed", e);
        }
    }

    /** A late answer still counts: the provider is slow, and its next check may be an hour away. */
    private synchronized void finish(String capability, Provider asked, ProviderHealth health) {
        if (asked != providers.get(capability)) {
            return;
        }
        running.remove(capability);
        remember(capability, health);
    }

    private synchronized void giveUp(String capability, Provider asked) {
        if (asked == providers.get(capability) && running.contains(capability)) {
            remember(capability, ProviderHealth.down("No answer in " + limit.toSeconds() + " seconds"));
        }
    }

    private void remember(String capability, ProviderHealth health) {
        if (health.up()) {
            lastSuccess.put(capability, clock.instant());
        }
        latest.put(
                capability,
                new Status(capability, health.up() ? State.UP : State.DOWN, health.detail(), clock.instant()));
    }
}
