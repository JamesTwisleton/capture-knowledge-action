package com.cka.provider.workitem;

import com.cka.core.WorkItem;
import com.cka.provider.Provider;
import java.util.List;

/**
 * Queries and acts on work items in a tracker (PRD 7.2). Each operation is its own method so
 * that a team can override how one is done without replacing the provider (PRD 10).
 */
public interface WorkItemProvider extends Provider {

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
     * @return whether this call closed it
     */
    boolean close(String workItemId);
}
