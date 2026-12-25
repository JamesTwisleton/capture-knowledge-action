package com.cka.provider.knowledge;

import java.io.IOException;
import java.io.UncheckedIOException;

/** Confluence refused, or did not answer. An {@link UncheckedIOException}, as from any store out of reach. */
class ConfluenceException extends UncheckedIOException {

    /** {@code null} if there was no answer. */
    private final Integer status;

    ConfluenceException(String message, Integer status) {
        super(message, new IOException(message));
        this.status = status;
    }

    Integer status() {
        return status;
    }

    boolean isStatus(int status) {
        return this.status != null && this.status == status;
    }
}
