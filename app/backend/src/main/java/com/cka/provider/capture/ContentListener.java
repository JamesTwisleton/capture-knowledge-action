package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.Provider;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Listens for new content from a capture provider. How it listens is the implementation's
 * business: a folder watcher polls on an interval (T09), a webhook receiver would be called.
 * Either way it hands each new item to the consumer it was given, once.
 */
public interface ContentListener extends Provider {

    /** Starts listening; {@code onContent} is called once for each new item found. Can follow {@link #stop}. */
    void listen(Consumer<CapturedContent> onContent);

    /** Stops listening (T25). An item being handed on is finished, and no other is begun. */
    void stop();

    /**
     * The meetings already there to be captured, by title, whether or not CKA has captured them. Throws if that
     * cannot be found out.
     */
    Set<String> ready();
}
