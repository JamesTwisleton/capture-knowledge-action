package com.cka.provider.capture;

import java.util.List;
import java.util.Set;

/**
 * What has already been handed on, so a recording is captured once and not once per poll.
 *
 * <p>{@code capture/AGENTS.md} makes "exactly once" the listener's own job, and the reason is
 * concrete: a re-delivered recording starts a second action decision chain, pays for a second
 * summary, and comments on every work item again. It outlives the process, because DevTools
 * restarts the backend on every class change.
 *
 * <p>Each instance belongs to one pipeline, and sees only that pipeline's meetings.
 *
 * <p>An interface rather than a repository used directly, because the watcher should not know
 * whether this is a table, a file or a set — and because a test wants a trivial one.
 */
public interface CapturedItems {

    /** Whether this meeting has been handed on before, or is not to be. */
    boolean alreadyCaptured(String title);

    /**
     * Claims a meeting: records it as handed on, and says whether this call is the one that did.
     *
     * <p>Called before the meeting is handed on, so that a record that cannot be written costs
     * nothing — claimed afterwards, every poll handed the same meeting on and paid for it again.
     * The answer matters because two polls can overlap across a DevTools restart and both read a
     * title as new; only the one told {@code true} may hand it on.
     */
    boolean remember(String title);

    /**
     * Records meetings as already dealt with, so that none is captured (T25): they were in the folder before CKA
     * began to watch it. One that was captured stays as it is. A skipped meeting is in none of the lists below.
     */
    void skip(Set<String> titles);

    /** Undoes {@link #skip}, so that the next poll captures them. One that was captured stays as it is. */
    void include(Set<String> titles);

    /** Everything remembered, so something else can work out what is no longer wanted. */
    Set<String> allTitles();

    /**
     * Records that this meeting's note has been seen in the knowledge store. Kept apart from
     * {@link #remember} because the two happen at different times — a meeting is remembered when
     * it is handed on, and its note exists only once summarising has finished — and a note that
     * has not been written yet must not read as one that was deleted. Doing nothing for a title
     * that is not remembered, or already confirmed, is correct for the same reason as
     * {@link #forget}.
     */
    void confirmStored(String title);

    /** The remembered meetings whose note has been seen in the store at least once. */
    Set<String> confirmedStored();

    /** The remembered meetings whose note has never been seen in the store. */
    List<UnstoredCapture> unstored();

    /**
     * Forgets a meeting whose note has never been seen, so the next poll captures it again — a
     * person's way out of {@link #unstored}. Returns whether there was one to forget. A meeting
     * whose note <em>has</em> been seen is left alone: retrying it would write a second note,
     * and deleting the first already asks for it again.
     */
    boolean retry(String title);

    /**
     * Drops one, so the next poll treats the meeting as new again. Doing nothing for a title
     * that was never remembered is correct rather than an error: the caller is expressing what
     * should be true afterwards, not asserting what was true before.
     */
    void forget(String title);
}
