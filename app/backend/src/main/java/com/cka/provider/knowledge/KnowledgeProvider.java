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
     * pipeline, which is what {@link #storedTitles} goes by.
     */
    PageReference store(String pipelineId, CapturedContent content, Summary summary);

    /**
     * A page this store wrote, as Markdown and without its properties.
     *
     * @param pageId {@link PageReference#id}, as {@link #store} returned it
     * @param title  the meeting the page must be about. Its name may have been given to another
     *               meeting's page since
     * @return empty if that page is not there any more
     */
    Optional<String> read(String pipelineId, String pageId, String title);

    /**
     * The titles this store currently holds a page for in one pipeline.
     *
     * <p>Exists so that deleting a page is a way of asking for it again: something has to be
     * able to notice the deletion, and only the store knows what it still has. Titles rather
     * than page references because the title is what survives a provider's own naming — a vault
     * renames a clashing note and a wiki would slugify it, and neither changes what the meeting
     * was called.
     */
    StoredTitles storedTitles(String pipelineId);

    /**
     * @param complete false if some pages could not be read, so a missing title may be on one of
     *                 them and must not be taken for a deleted page
     */
    record StoredTitles(Set<String> titles, boolean complete) {}
}
