package com.cka.provider.capture;

import java.time.Instant;

/**
 * A meeting that was handed on and whose note has not been written: the
 * LLM was off, summarising or storing failed, or it is still waiting to be handled. Which of
 * those is not recorded, because nothing upstream reports it; how long ago is, and is what lets
 * a person tell one still being summarised from one that never will be.
 *
 * @param sourceId which meeting it is, because two can have one title
 */
public record UnstoredCapture(String sourceId, String title, Instant capturedAt) {}
