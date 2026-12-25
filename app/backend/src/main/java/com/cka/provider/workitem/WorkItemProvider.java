package com.cka.provider.workitem;

import com.cka.core.WorkItem;
import com.cka.provider.Provider;
import java.util.List;

/**
 * Queries and acts on work items in a tracker (PRD 7.2). Each operation is its own method so
 * that a team can override how one is done without replacing the provider (PRD 10).
 */
public interface WorkItemProvider extends Provider {

    /** Ends the message of a failure after which the change may still have been made. */
    String MAY_BE_DONE = "may have been done, so check the ticket";

    /**
     * Which tracker this is, for a person to read: {@code github acme/shop}. A ticket number means the same
     * ticket for two providers that say the same here, and only for those.
     */
    String tracker();

    /**
     * The work items mention detection classifies against (PRD 7.5), and the closed ones, which are
     * known but not scored.
     */
    List<WorkItem> candidatePool();

    /**
     * Comments on an item, formatted as the tracker needs, and does nothing if the item already
     * has a comment about the same meeting. Otherwise it fails if the item has been closed.
     */
    void comment(String workItemId, MeetingComment comment);

    /**
     * Closes an item, and leaves one that is already closed alone.
     *
     * @param retry whether this was tried before. Then it fails on an item somebody has reopened, because
     *              the first try may have closed it and that person disagreed
     * @return whether this call closed it
     */
    boolean close(String workItemId, boolean retry);

    /** Comments on a closed item to say why, and does nothing if it already has the comment about this close. */
    void sayWhyClosed(String workItemId, CloseReason reason);
}
