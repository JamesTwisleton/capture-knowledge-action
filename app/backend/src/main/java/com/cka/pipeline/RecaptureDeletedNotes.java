package com.cka.pipeline;

import com.cka.provider.PipelineProviders;
import com.cka.provider.capture.CapturedItems;
import com.cka.provider.capture.CapturedItems.StoredCapture;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;

/**
 * Deleting a note asks for the meeting again.
 *
 * <p>The vault is a folder of files whose whole point is that a person can open and edit it, so
 * deleting a note is the obvious way to say "do that one again" — and without this it is the one
 * edit that does nothing, because the capture record still says the meeting was handled. That
 * record and the vault would then disagree, with the invisible one winning.
 *
 * <p>Here rather than inside either provider. The capture record knows nothing about where a
 * note went and the vault knows nothing about what was captured; reconciling them is a policy
 * about the pipeline as a whole, which is what this package is for. Neither provider gains a
 * dependency on the other.
 *
 * <p><strong>One direction only.</strong> A note whose record is missing is left alone — that is
 * a note somebody wrote themselves, or one left behind by a capture record cleared some other
 * way, and deleting it would be CKA tidying away a person's file on a guess.
 */
@Slf4j
@RequiredArgsConstructor
public class RecaptureDeletedNotes {

    private final String pipelineId;
    private final CapturedItems captured;

    private final PipelineProviders providers;
    private final Duration interval;

    /** More missing at once than this is a moved vault, not a person. */
    private static final int DELETED_BY_HAND = 3;

    /** A note being saved or synced can be gone for a moment, so it has to be missing twice. */
    private Set<String> missingLastTime = Set.of();

    private final ScheduledExecutorService checking = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "cka-recapture-deleted");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * On its own schedule rather than inside the watcher's poll, so that neither has to know the
     * other exists and a slow vault scan cannot delay a poll.
     */
    public void start() {
        checking.scheduleWithFixedDelay(this::reconcileOnce, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        log.info("Deleting a note will capture its meeting again");
    }

    /**
     * Stops looking. Not {@code @PreDestroy}: this object is built with {@code new} by
     * {@code PipelineConfiguration} rather than being a bean, so Spring never calls it — the
     * caller ties it to the context's close instead. A thread outliving its context polls a
     * connection pool that has shut down, once an interval, forever, and Spring DevTools closes
     * a context on every class change.
     */
    public void stop() {
        checking.shutdownNow();
        try {
            // A reconcile in flight would otherwise go on forgetting rows while the next
            // context's watcher is already reading them.
            checking.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Forgets every captured meeting whose note was in the store and has been deleted.
     *
     * <p><strong>Was in this store</strong>, and that is the whole of it. A meeting is remembered the moment
     * it is handed on, and its note is written tens of seconds later: taking that for a deletion
     * once filled a vault with copies of one meeting, each paid for. And with another product or
     * folder, no note so far is where CKA now looks. So only the notes written to the store in use are asked
     * about, whichever that is now.
     *
     * <p>Nothing thrown, and nothing forgotten when the store cannot be read. The same goes for a store that
     * is missing more than a few notes, which is what a volume that did not mount looks like: the
     * folder is there, and empty. A count, not a share of all notes: a share shrinks as new notes
     * arrive, and the protection would end by itself.
     */
    void reconcileOnce() {
        try {
            var using = providers.current(pipelineId);
            if (using.capture() == null) {
                return; // Nothing would capture a forgotten meeting again.
            }
            var knowledge = using.knowledge();
            var everywhere = captured.stored();
            // Not asked before the first note, because until then the vault may not exist.
            var here = knowledge == null || everywhere.isEmpty() ? null : knowledge.storeId();
            var stored = everywhere.stream()
                    .filter(note -> note.store().equals(here))
                    .collect(Collectors.toMap(StoredCapture::pageId, Function.identity()));
            var missingBefore = missingLastTime;
            missingLastTime = Set.of();
            if (stored.isEmpty()) {
                return;
            }
            var missing = knowledge.deleted(pipelineId, stored.keySet());
            if (missing.size() > DELETED_BY_HAND) {
                log.warn(
                        "{} of {} notes are missing from the knowledge store, so none will be captured again. "
                                + "Check that it is the right folder and that it is mounted. If you deleted them, "
                                + "put back all but {} to have those captured again.",
                        missing.size(),
                        stored.size(),
                        DELETED_BY_HAND);
                return;
            }
            for (var page : missing) {
                if (!missingBefore.contains(page)) {
                    continue;
                }
                var meeting = stored.get(page);
                captured.forget(meeting.sourceId());
                log.info("The note about \"{}\" was deleted, so it will be captured again", meeting.title());
            }
            missingLastTime = Set.copyOf(missing);
        } catch (Exception e) {
            // The root cause, not the wrapper: "Failed to obtain JDBC Connection" says nothing
            // about why, and the sentence underneath it usually does.
            log.warn(
                    "Could not check the knowledge store for deleted notes: {}",
                    NestedExceptionUtils.getMostSpecificCause(e).getMessage());
        }
    }
}
