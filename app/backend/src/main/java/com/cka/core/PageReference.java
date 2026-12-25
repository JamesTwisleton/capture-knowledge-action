package com.cka.core;

import lombok.Builder;
import lombok.NonNull;

/**
 * Where the knowledge provider stored something, so it can be linked to and opened again.
 *
 * @param store    which product and which folder or space it is in, so that no other is asked about it.
 *                 {@code null} for a page written before T24
 * @param id       the knowledge provider's own identifier for the page. It survives a move and a rename
 * @param location how to open it, for example a file or web URL
 */
@Builder
public record PageReference(
        String store, @NonNull String id, @NonNull String location) {}
