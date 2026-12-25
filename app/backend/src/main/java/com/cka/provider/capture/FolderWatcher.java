package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.ProviderHealth;
import com.cka.provider.eventbus.EventBus;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

/**
 * The folder watcher (T09): looks at a {@link MeetingSource} on an interval and hands on each new
 * meeting it finds complete, exactly once.
 *
 * <p>Polling rather than push notifications, because a push subscription needs a publicly
 * reachable webhook and the MVP runs on somebody's laptop (PRD 7.2).
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "cka.provider", name = "capture", havingValue = "google-drive")
public class FolderWatcher implements ContentListener {

    private final MeetingSource source;

    /** How long after one poll finishes before the next begins. */
    private final Duration interval;

    /**
     * The interval arrives as a {@link Duration} rather than a number of seconds because Boot
     * converts "30s" for free, which keeps the unit in the value instead of in the property's
     * name, and lets a test ask for 20ms without the production path carrying a unit it never
     * uses.
     */
    public FolderWatcher(
            MeetingSource source, CapturedItems captured, @Value("${cka.capture.poll-interval}") Duration interval) {
        this.source = source;
        this.captured = captured;
        this.interval = interval;
    }

    /**
     * One thread, named so a stack trace or a thread dump says which timer it is. Created here
     * rather than injected, because a shared pool would make this watcher's pace depend on what
     * else was queued on it.
     */
    private final ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "cka-folder-watcher");
        thread.setDaemon(true);
        return thread;
    });

    /** What has already been handed on, outliving this process — see {@link CapturedItems}. */
    private final CapturedItems captured;

    private volatile PollingStatus status = new PollingStatus(0, 0, null);

    /**
     * Starts looking, and keeps looking until {@link #stop()}. One thread, because a second one
     * would mean two polls walking the same folder and racing to hand on the same meeting —
     * the capture record would stop them publishing twice but only by luck of ordering, and the
     * folder gains nothing from being read twice at once.
     *
     * <p>{@code scheduleWithFixedDelay}, not {@code scheduleAtFixedRate}: the delay is measured
     * from the end of the previous poll, so a slow folder spaces its own polls out instead of
     * queueing up a backlog the executor then runs back to back.
     */
    @Override
    public void listen(Consumer<CapturedContent> onContent) {
        polling.scheduleWithFixedDelay(() -> pollOnce(onContent), 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        log.info("Watching the recordings folder every {}s", interval.toSeconds());
    }

    /**
     * Stops looking. Called by Spring on shutdown, and by a test that does not want a thread
     * outliving it.
     */
    @PreDestroy
    public void stop() {
        polling.shutdownNow();
        try {
            // Briefly, for a poll already in flight, so the next context's watcher does not
            // start while this one is still handing a meeting on. A Drive read is not
            // interruptible, so this can expire first; the capture record lets only one of them
            // hand on any one meeting.
            polling.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public ProviderHealth checkHealth() {
        return source.checkHealth();
    }

    /** The meetings with a file in the folder now, whether or not they have been handed on. */
    public Set<String> titles() {
        return source.meetings().stream().map(MeetingSource.Found::title).collect(Collectors.toSet());
    }

    /** What this watcher has been doing, for the activity log (T16). */
    public PollingStatus status() {
        return status;
    }

    /**
     * One look at the folder. Hands on every meeting that is complete and has not been handed on
     * before.
     *
     * <p>Nothing thrown. A poll runs on a timer with nothing above it to catch anything, and a
     * folder being briefly unreachable is ordinary rather than exceptional — so a failed look is
     * logged and the next one still happens. The alternative is a timer that dies the first time
     * a network blips and a pipeline that goes quiet without saying so.
     */
    void pollOnce(Consumer<CapturedContent> onContent) {
        List<MeetingSource.Found> meetings;
        try {
            meetings = source.meetings();
        } catch (Exception e) {
            // Nothing to iterate, so the poll is over.
            log.warn("Could not read the recordings folder; will try again next poll: {}", reasonFor(e));
            status = new PollingStatus(status.polls() + 1, status.captured(), Instant.now());
            return;
        }

        var found = 0;
        for (var meeting : meetings) {
            // Per meeting, not around the loop. The consumer is the bus and a publish can fail;
            // one failure must not skip every meeting after it, which — since the failing one
            // keeps its place at the front of every subsequent poll — would stop the folder
            // making progress at all rather than lose one recording.
            //
            // The capture record is read inside it too, because that is a database query: one
            // thrown out of this method cancels the timer, and the watcher stops for good
            // without saying so.
            try {
                if (alreadyCaptured(meeting)) {
                    continue;
                }
                var content = meeting.read();
                // One that is not complete is not remembered, so the next poll tries again.
                if (content.isPresent() && handOn(content.get(), onContent)) {
                    meeting.handedOn();
                    found++;
                }
            } catch (Exception e) {
                log.warn("Could not hand on \"{}\"; will try again next poll: {}", meeting.title(), reasonFor(e));
            }
        }
        status = new PollingStatus(status.polls() + 1, status.captured() + found, Instant.now());
    }

    private boolean alreadyCaptured(MeetingSource.Found meeting) {
        return captured.alreadyCaptured(meeting.sourceId())
                || meeting.sourceIdBefore() != null && captured.alreadyCaptured(meeting.sourceIdBefore());
    }

    /**
     * Claims the meeting, then hands it on. A failed hand-off gives the claim back, so the next
     * poll tries again. A crash between the two, or a hand-off that may have worked, leaves the
     * claim, and the meeting on the unstored list for a person to retry, rather than summarised
     * and paid for again on every poll.
     */
    private boolean handOn(CapturedContent content, Consumer<CapturedContent> onContent) {
        if (!captured.remember(content.sourceId(), content.title())) {
            return false;
        }
        try {
            onContent.accept(content);
        } catch (EventBus.UnconfirmedException e) {
            log.warn(
                    "\"{}\" may not have been handed on; if no note appears, retry it: {}",
                    content.title(),
                    e.getMessage());
        } catch (RuntimeException e) {
            captured.forget(content.sourceId());
            throw e;
        }
        return true;
    }

    /** The root cause: a wrapper such as "Could not list the folder" hides an expired token. */
    private String reasonFor(Exception e) {
        return NestedExceptionUtils.getMostSpecificCause(e).getMessage();
    }
}
