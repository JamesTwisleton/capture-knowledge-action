package com.cka.provider.capture;

import com.cka.core.CapturedContent;
import com.cka.provider.Provider;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * A place {@link FolderWatcher} looks for meetings, and what it is in charge of (T24): which meetings are
 * there, what each is known by, and whether one is complete. When to look, and what was handed on already,
 * is the watcher's.
 */
public interface MeetingSource extends Provider {

    /** Every meeting there now, handed on before or not. Throws if the place cannot be reached. */
    List<Found> meetings();

    interface Found {

        /** The meeting's {@link CapturedContent#sourceId}. */
        String sourceId();

        /**
         * What CKA called this meeting before T24, or {@code null}. A meeting recorded under it was handed on
         * already.
         */
        default String sourceIdBefore() {
            return null;
        }

        String title();

        /** When the newest part of it was put there, or {@code null} if the place does not say. */
        default Instant newestPart() {
            return null;
        }

        /**
         * Empty while it is not complete: it is asked again at the next look. Throws if something could not
         * be read, which is not the same thing.
         */
        Optional<CapturedContent> read();

        /** Told once {@link #read}'s answer has been handed on, for a source that keeps something until then. */
        default void handedOn() {}
    }
}
