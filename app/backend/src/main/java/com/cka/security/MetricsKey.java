package com.cka.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

/** The key Prometheus sends to read the metrics (T27). It opens nothing else. Blank means there is none. */
@Component
class MetricsKey implements AuthorizationManager<RequestAuthorizationContext> {

    private final byte[] expected;

    MetricsKey(@Value("${cka.metrics.key}") String key) {
        if (!key.isBlank() && !key.matches("[A-Za-z0-9_-]{32,72}")) {
            throw new IllegalStateException(
                    "The metrics key, cka.metrics.key, must be 32 to 72 letters, digits, hyphens or underscores");
        }
        expected = key.isBlank() ? null : ("Bearer " + key).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public AuthorizationDecision authorize(
            Supplier<? extends Authentication> caller, RequestAuthorizationContext context) {
        var sent = context.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        return new AuthorizationDecision(expected != null
                && sent != null
                && MessageDigest.isEqual(expected, sent.getBytes(StandardCharsets.UTF_8)));
    }
}
