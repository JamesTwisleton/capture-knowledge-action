package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.Provider;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Listens for new content from a capture provider. How it listens is the implementation's
 * business: a folder watcher polls on an interval (T09), a webhook receiver would be called.
 * Either way it hands each new item to the consumer it was given, once.
 */
public interface ContentListener extends Provider {

    /**
     * Starts listening; {@code onContent} is called once for each new item found. This and {@link #stop} do nothing by
     * themselves, so that CKA starts, with capture off, when the setting names a listener it does not have.
     */
    default void listen(Consumer<CapturedContent> onContent) {}

    /** Stops listening (T25). An item being handed on is finished, and no other is begun. */
    default void stop() {}

    /**
     * The titles, by source ID, of the meetings that are there already and that CKA has not captured. Those it skipped
     * count. Throws if that cannot be found out.
     */
    Map<String, String> notCaptured();
}
