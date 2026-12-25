package com.cka.provider.knowledge;

import com.cka.core.CapturedContent;
import com.cka.core.PageReference;
import com.cka.core.Summary;
import com.cka.provider.Provider;
import java.util.Optional;
import java.util.Set;

/** Stores, links and indexes knowledge (PRD 7.2). */
public interface KnowledgeProvider extends Provider {

    /**
     * Writes one page for the content and its summary, and says where it went. The page records its
     * pipeline, and an ID that is still its own after a person moves or renames it.
     */
    PageReference store(String pipelineId, CapturedContent content, Summary summary);

    /**
     * A page this store wrote, as Markdown and without its properties.
     *
     * @param pageId {@link PageReference#id}, as {@link #store} returned it
     * @param title  the meeting's. A page from before T24 has only its file name for an ID, which may have
     *               been given to another meeting's page since
     * @return empty if that page is not there any more, or cannot be opened. Throws if the whole store cannot be reached
     */
    Optional<String> read(String pipelineId, String pageId, String title);

    /**
     * Which product this is, and which folder or space of it: what {@link #store} puts in
     * {@link PageReference#store}. Another product, or another folder, has never held those pages, so not
     * finding one there says nothing. Throws if that cannot be told now.
     */
    String storeId();

    /** Whether somebody who deletes a page there is asking for its meeting again. */
    default boolean deletingAsksAgain() {
        return true;
    }

    /**
     * Those of these pages that somebody has deleted.
     *
     * <p>Only those known to be: a page that may be behind something unreadable is left out. Throws if the
     * store cannot be reached.
     *
     * @param pageIds of pages in this store, by {@link #storeId}
     */
    Set<String> deleted(String pipelineId, Set<String> pageIds);
}
