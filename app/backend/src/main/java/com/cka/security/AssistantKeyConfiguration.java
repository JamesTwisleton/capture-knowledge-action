package com.cka.security;

import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.springaicommunity.mcp.security.server.apikey.ApiKeyImpl;
import org.springaicommunity.mcp.security.server.apikey.authentication.ApiKeyAuthenticationToken;
import org.springaicommunity.mcp.security.server.apikey.memory.ApiKeyEntityImpl;
import org.springaicommunity.mcp.security.server.apikey.memory.InMemoryApiKeyEntityRepository;
import org.springaicommunity.mcp.security.server.config.McpApiKeyConfigurer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationConverter;

/**
 * What an assistant needs to call {@code /mcp} (T18): CKA's own key. The key opens nothing else, and
 * being signed in does not open {@code /mcp}. T26's PR 5 replaces it with each person's own sign-in.
 */
@Configuration
@ConditionalOnWebApplication
class AssistantKeyConfiguration {

    /** Long enough not to be guessed, and no longer than bcrypt reads. */
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{32,72}");

    /**
     * Whom an assistant with this key acts for, as its decisions will say: the laptop's own account, because
     * whoever made the key can read that password too.
     */
    private static final String OWNER = "local";

    private final InMemoryApiKeyEntityRepository<ApiKeyEntityImpl> keys = new InMemoryApiKeyEntityRepository<>();

    AssistantKeyConfiguration(@Value("${cka.mcp.assistant-key}") String key, Environment environment) {
        if (key.isBlank()) {
            return;
        }
        if (environment.acceptsProfiles(Profiles.of("production"))) {
            throw new IllegalStateException(
                    "The production profile does not allow an assistant key (cka.mcp.assistant-key):"
                            + " everybody who has it can read about every meeting and post comments, and CKA cannot"
                            + " tell which of them did.");
        }
        if (!KEY.matcher(key).matches()) {
            throw new IllegalStateException(
                    "The assistant key, cka.mcp.assistant-key, must be 32 to 72 letters, digits, hyphens or underscores");
        }
        keys.addApiKey(
                ApiKeyEntityImpl.builder().id(OWNER).name(OWNER).secret(key).build());
    }

    @Bean
    @Order(1)
    SecurityFilterChain assistantsNeedTheKey(HttpSecurity http, @Value("${cka.api.allowed-origin}") String frontEnd) {
        return http.securityMatcher("/mcp")
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                // Ignores the browser's session cookie, so there is nothing for a forged request to use.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(CsrfConfigurer::disable)
                .with(McpApiKeyConfigurer.mcpServerApiKey(), mcp -> {
                    mcp.apiKeyRepository(keys).authenticationConverter(bearerKey());
                    mcp.allowedOrigins(List.of(frontEnd));
                })
                .build();
    }

    /**
     * Replaces the library's own reading of the header, which accepts a key with more text after it
     * and fails with a 500 on one that ends in a dot. Anything but one well-formed key is no key.
     */
    private static AuthenticationConverter bearerKey() {
        return request -> {
            var headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
            return headers.size() == 1 ? sentKey(headers.getFirst()) : null;
        };
    }

    private static Authentication sentKey(String header) {
        var key = header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7) : "";
        return KEY.matcher(key).matches()
                ? ApiKeyAuthenticationToken.unauthenticated(ApiKeyImpl.from(OWNER + "." + key))
                : null;
    }
}
