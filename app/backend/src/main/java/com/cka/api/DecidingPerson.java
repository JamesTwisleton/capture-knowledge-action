package com.cka.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Whose name goes on a decision, never taken from the request. One name per installation until T26's
 * sign-in: then this and the setting go, and the methods that use it take a {@code Principal}.
 */
@Component
class DecidingPerson {

    private final String userName;

    DecidingPerson(@Value("${cka.user-name}") String userName) {
        this.userName = userName.strip();
    }

    String name() {
        if (userName.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Set CKA_USER_NAME in app/.env and run docker compose up -d, so that the decision has a name on it");
        }
        return userName;
    }
}
