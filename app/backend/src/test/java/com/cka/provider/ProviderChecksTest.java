package com.cka.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.provider.ProviderChecks.State;
import com.cka.provider.ProviderChecks.Status;
import com.cka.provider.workitem.WorkItemProvider;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** All but one play the timer's ticks themselves, with {@link #tickAfter}. */
@DisplayName("Providers are checked in the background, and only as often as is worth paying for")
class ProviderChecksTest {

    private Instant now = Instant.parse("2026-12-22T10:05:00Z");
    private final Clock clock = new Clock() {
        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    };
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private ProviderChecks checks = checksRunBy(Runnable::run);

    @AfterEach
    void stop() {
        checks.stop();
    }

    @Test
    @DisplayName("A free check runs every time, and a paid one an hour after it passed")
    void aPaidCheckIsKeptForAnHour() {
        var free = new Counted(false, () -> ProviderHealth.up("fine"));
        var paid = new Counted(true, () -> ProviderHealth.up("fine"));
        checks.add("audit", free);
        checks.add("llm", paid);

        tickAfter(Duration.ofMinutes(5));
        tickAfter(Duration.ofMinutes(1));
        tickAfter(Duration.ofMinutes(58));
        assertThat(free.calls).hasValue(3);
        assertThat(paid.calls).hasValue(1);

        tickAfter(Duration.ofMinutes(1));
        assertThat(paid.calls).hasValue(2);
    }

    @Test
    @DisplayName("A paid check that failed is tried again after five minutes")
    void aFailedPaidCheckIsTriedSooner() {
        var paid = new Counted(true, () -> ProviderHealth.down("broken"));
        checks.add("llm", paid);

        tickAfter(Duration.ofMinutes(5));
        tickAfter(Duration.ofMinutes(4));
        assertThat(paid.calls).hasValue(1);

        tickAfter(Duration.ofMinutes(1));
        assertThat(paid.calls).hasValue(2);
    }

    @Test
    @DisplayName("A paid check waits five minutes after a start, so restarting often costs nothing")
    void aRestartIsNotPaidFor() {
        var paid = new Counted(true, () -> ProviderHealth.up("fine"));
        checks.add("llm", paid);

        tickAfter(Duration.ZERO);
        tickAfter(Duration.ofMinutes(4));
        assertThat(paid.calls).hasValue(0);
        assertThat(status("llm").detail()).isEqualTo("Not checked yet");

        tickAfter(Duration.ofMinutes(1));
        assertThat(paid.calls).hasValue(1);
    }

    @Test
    @DisplayName("One that hangs is shown as down, is not asked again meanwhile, and its late answer counts")
    void aHangingProviderIsAskedOnce() {
        var answer = new CountDownLatch(1);
        var started = new AtomicInteger();
        var hanging = new Counted(false, () -> {
            try {
                answer.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return ProviderHealth.up("at last");
        });
        checks = checksRunBy(task -> {
            started.incrementAndGet();
            Thread.ofVirtual().start(task);
        });
        checks.add("llm", hanging);
        checks.add("audit", new Counted(false, () -> ProviderHealth.up("fine")));

        checks.checkDue();
        await().untilAsserted(() -> assertThat(status("audit").state()).isEqualTo(State.UP));
        await().untilAsserted(() -> assertThat(status("llm").detail()).startsWith("No answer in"));
        assertThat(status("llm").state()).isEqualTo(State.DOWN);
        assertThat(started).hasValue(2);
        checks.checkDue();
        assertThat(started).as("only the other one is asked again").hasValue(3);

        answer.countDown();
        await().untilAsserted(() -> assertThat(status("llm")).isEqualTo(new Status("llm", State.UP, "at last", now)));
    }

    @Test
    @DisplayName("One that was checked in time is not called down when the limit passes")
    void theLimitDoesNotOverwriteAnAnswer() throws InterruptedException {
        checks.add("audit", new Counted(false, () -> ProviderHealth.up("fine")));

        checks.checkDue();
        Thread.sleep(400);

        assertThat(status("audit").state()).isEqualTo(State.UP);
    }

    @Test
    @DisplayName("Checks start at once and repeat every 60 seconds")
    void checksRepeatEveryMinute() {
        var minutes = mock(ScheduledExecutorService.class);

        new ProviderChecks(clock, Duration.ofSeconds(5), minutes, Runnable::run).start();

        verify(minutes).scheduleWithFixedDelay(any(), eq(0L), eq(60L), eq(TimeUnit.SECONDS));
    }

    @Test
    @DisplayName("Checks end with CKA, so a development restart leaves none running")
    void checksEndWithTheContext() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ProviderChecks.class, () -> checks);
            context.refresh();
            assertThat(timer.isShutdown()).isFalse();
        }

        assertThat(timer.isShutdown()).isTrue();
    }

    @Test
    @DisplayName("When one last worked is remembered while it is down, and is the epoch if it never has (T27)")
    void remembersTheLastSuccess() {
        var answers = new ArrayDeque<>(List.of(ProviderHealth.down("no"), ProviderHealth.up("yes")));
        checks.add("llm", new Counted(false, () -> answers.isEmpty() ? ProviderHealth.down("no") : answers.pop()));

        tickAfter(Duration.ofMinutes(1));
        assertThat(checks.lastSuccess("llm")).isEqualTo(Instant.EPOCH);
        tickAfter(Duration.ofMinutes(1));
        var worked = now;
        assertThat(checks.isUp("llm")).isTrue();
        tickAfter(Duration.ofMinutes(1));

        assertThat(checks.isUp("llm")).isFalse();
        assertThat(checks.lastSuccess("llm")).isEqualTo(worked);
    }

    @Test
    @DisplayName("One that fails with an Error is down, and is still checked again")
    void anErrorDoesNotEndTheChecks() {
        var broken = new Counted(false, () -> {
            throw new NoClassDefFoundError("gone");
        });
        checks.add("llm", broken);

        checks.checkDue();
        checks.checkDue();

        assertThat(status("llm").detail()).isEqualTo("The check failed: NoClassDefFoundError");
        assertThat(broken.calls).hasValue(2);
    }

    @Test
    @DisplayName("One that throws is down, and what the exception says is not passed on")
    void anExceptionIsNotQuoted() {
        checks.add("llm", new Counted(false, () -> {
            throw new IllegalStateException("bad key sk-secret");
        }));

        checks.checkDue();

        assertThat(status("llm"))
                .isEqualTo(new Status("llm", State.DOWN, "The check failed: IllegalStateException", now));
    }

    @Test
    @DisplayName("One that answers nothing is down")
    void noAnswerIsDown() {
        checks.add("llm", new Counted(false, () -> null));

        checks.checkDue();

        assertThat(status("llm").detail()).isEqualTo("The check failed: NullPointerException");
    }

    @Test
    @DisplayName("Before the first answer a provider is not checked yet, and one that is not configured is off")
    void beforeTheFirstAnswer() {
        checks.add("llm", new Counted(false, () -> ProviderHealth.up("fine")));
        checks.add("decision", null);

        assertThat(checks.latest())
                .containsExactly(
                        new Status("llm", State.DOWN, "Not checked yet", null),
                        new Status("decision", State.OFF, "Not configured", null));
    }

    @Test
    @DisplayName("After a change the new provider is shown, and not what the old one answered or still will (T25)")
    void aReplacedProvider() {
        var waiting = new ArrayList<Runnable>();
        var old = tracker("the old one");
        var using = new AtomicReference<>(new ProviderSet(null, null, null, null, old, null));
        checks = new ProviderChecks(clock, Duration.ofMillis(200), timer, waiting::add);
        checks.follow(_ -> using.get());
        checks.checkDue();
        waiting.removeFirst().run();
        assertThat(status("workitem").detail()).isEqualTo("the old one");
        checks.checkDue();
        var late = waiting.removeFirst();

        using.set(new ProviderSet(null, null, null, null, tracker("the new one"), null));
        assertThat(status("workitem").detail()).isEqualTo("Not checked yet");
        checks.checkDue();
        late.run();
        assertThat(status("workitem").detail()).isEqualTo("Not checked yet");
        waiting.removeFirst().run();
        assertThat(status("workitem").detail()).isEqualTo("the new one");

        using.set(new ProviderSet(null, null, null, null, null, null));
        assertThat(status("workitem").state()).isEqualTo(State.OFF);
        checks.checkDue();
        assertThat(waiting).isEmpty();
    }

    private static WorkItemProvider tracker(String answer) {
        var tracker = mock(WorkItemProvider.class);
        when(tracker.checkHealth()).thenReturn(ProviderHealth.up(answer));
        return tracker;
    }

    private ProviderChecks checksRunBy(Executor worker) {
        return new ProviderChecks(clock, Duration.ofMillis(200), timer, worker);
    }

    private Status status(String capability) {
        return checks.latest().stream()
                .filter(status -> status.capability().equals(capability))
                .findFirst()
                .orElseThrow();
    }

    private void tickAfter(Duration passed) {
        now = now.plus(passed);
        checks.checkDue();
    }

    private record Counted(boolean checkIsPaid, Supplier<ProviderHealth> answer, AtomicInteger calls)
            implements Provider {

        Counted(boolean paid, Supplier<ProviderHealth> answer) {
            this(paid, answer, new AtomicInteger());
        }

        @Override
        public ProviderHealth checkHealth() {
            calls.incrementAndGet();
            return answer.get();
        }
    }
}
