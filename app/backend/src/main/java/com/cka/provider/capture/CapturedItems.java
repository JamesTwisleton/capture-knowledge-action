package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What has already been handed on, so a recording is captured once and not once per poll.
 *
 * <p>{@code capture/AGENTS.md} makes "exactly once" the listener's own job, and the reason is
 * concrete: a re-delivered recording starts a second action decision chain, pays for a second
 * summary, and comments on every work item again. It outlives the process, because DevTools
 * restarts the backend on every class change.
 *
 * <p>Each instance belongs to one pipeline, and sees only that pipeline's meetings. A meeting is known by
 * its {@link CapturedContent#sourceId}, never by its title, which another meeting may share.
 */
public interface CapturedItems {

    /** Whether this meeting has been handed on before, or is not to be. */
    boolean alreadyCaptured(String sourceId);

    /**
     * Claims a meeting: records it as handed on, and says whether this call is the one that did.
     *
     * <p>Called before the meeting is handed on, so that a record that cannot be written costs
     * nothing — claimed afterwards, every poll handed the same meeting on and paid for it again.
     * The answer matters because two polls can overlap across a DevTools restart and both read a
     * meeting as new; only the one told {@code true} may hand it on.
     */
    boolean remember(String sourceId, String title);

    /**
     * Records meetings as already dealt with, so that none is captured (T25): they were in the folder before CKA
     * began to watch it. One that was captured stays as it is. A skipped meeting is in none of the lists below.
     *
     * @param titles by source ID
     */
    void skip(Map<String, String> titles);

    boolean isSkipped(String sourceId);

    /** Undoes {@link #skip}, so that the next poll captures them. One that was captured stays as it is. */
    void include(Set<String> sourceIds);

    /** Records where this meeting's note was written. The latest counts. Does nothing for a meeting not remembered. */
    void confirmStored(String sourceId, PageReference page);

    /** The remembered meetings whose note was written, and where. Without those from before T24, which did not say. */
    List<StoredCapture> stored();

    /** The remembered meetings whose note has not been written. */
    List<UnstoredCapture> unstored();

    /**
     * Forgets a meeting whose note was never written, so the next poll captures it again — a
     * person's way out of {@link #unstored}. Returns whether there was one to forget. A meeting
     * whose note <em>was</em> written is left alone: retrying it would write a second note,
     * and deleting the first already asks for it again.
     */
    boolean retry(String sourceId);

    /**
     * Drops one, so the next poll treats the meeting as new again. Doing nothing for one
     * that was never remembered is correct rather than an error: the caller is expressing what
     * should be true afterwards, not asserting what was true before.
     */
    void forget(String sourceId);

    record StoredCapture(String sourceId, String title, String store, String pageId) {}
}
