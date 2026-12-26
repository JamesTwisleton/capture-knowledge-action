package com.cka.provider.workitem;

import com.cka.provider.ProviderHealth;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Requests to one tracker over HTTP. Every one that fails or is refused is a {@link TrackerException}.
 * Nothing is retried here: that is a person's choice.
 */
final class TrackerHttp {

    /** Enough of an answer to act on, and not a proxy's whole error page. */
    private static final int MAX_REASON = 300;

    private final String tracker;
    private final String place;
    private final RestClient client;

    /**
     * @param tracker what messages call it, for example "GitHub"
     * @param place   the one repository or project it is used for
     * @param secrets what no message may repeat, in every form that is sent
     */
    TrackerHttp(String tracker, String place, Consumer<HttpHeaders> headers, String... secrets) {
        this.tracker = tracker;
        this.place = place;
        var longest = Arrays.stream(secrets).mapToInt(String::length).max().orElse(0);
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        http.setReadTimeout(Duration.ofSeconds(30));
        this.client = RestClient.builder()
                .requestFactory(http)
                .defaultHeaders(headers)
                // Not only 4xx and 5xx: a renamed repository answers 301, and a comment posted to
                // one would otherwise be lost and look posted.
                .defaultStatusHandler(status -> !status.is2xxSuccessful(), (request, response) -> {
                    // The reason is stored and shown, and the tracker, or a proxy before it, may repeat a
                    // secret. Reading that much more means one that is cut short is still recognised.
                    var answer = response.getBody().readNBytes(MAX_REASON + longest);
                    var text = new String(answer, StandardCharsets.UTF_8);
                    var reason = Arrays.stream(secrets).anyMatch(text::contains)
                            ? "(its answer repeated the token)"
                            : new String(answer, 0, Math.min(answer.length, MAX_REASON), StandardCharsets.UTF_8);
                    var status = response.getStatusCode().value();
                    throw new TrackerException(tracker + " answered " + status + ": " + reason, status, null);
                })
                .build();
    }

    /** For a setting. The value is not repeated, in case it is a key on the wrong line. */
    static void require(boolean valid, String variable, String expected) {
        if (!valid) {
            throw new IllegalStateException("Set " + variable + " in app/.env to " + expected
                    + ", or set CKA_PROVIDER_WORKITEM=none to start the stack without work items.");
        }
    }

    RestClient client() {
        return client;
    }

    /** One request that changes nothing, whose answer always has a body. */
    <T> ResponseEntity<T> read(String doing, Class<T> type, RestClient.RequestHeadersSpec<?> request) {
        var response = attempt(doing, () -> request.retrieve().toEntity(type));
        if (response.getBody() == null) {
            throw new TrackerException("Could not " + doing + ": " + tracker + "'s answer was empty");
        }
        return response;
    }

    /** One request that changes something. It may have been done although its answer was lost, or was a 5xx. */
    void change(String doing, RestClient.RequestHeadersSpec<?> request) {
        try {
            attempt(doing, () -> request.retrieve().toBodilessEntity());
        } catch (TrackerException e) {
            throw e.status() != null && e.status() < 500
                    ? e
                    : new TrackerException(e.getMessage() + ". It " + WorkItemProvider.MAY_BE_DONE, e.status(), e);
        }
    }

    /** Runs one request, and says what was being attempted if it fails. */
    <T> T attempt(String doing, Supplier<T> request) {
        var could = "Could not " + doing + " in " + place + ". ";
        try {
            return request.get();
        } catch (TrackerException e) {
            throw new TrackerException(could + e.getMessage(), e.status(), e);
        } catch (ResourceAccessException e) {
            throw new TrackerException(could + e.getMessage(), null, e);
        } catch (RestClientException _) {
            // Without the cause, which quotes the answer, and the answer may repeat a secret.
            throw new TrackerException(could + tracker + "'s answer could not be read");
        }
    }

    /** Never the tracker's words, because the detail is shown in a browser. */
    ProviderHealth health(Runnable check) {
        try {
            check.run();
            return ProviderHealth.up("can read issues in " + place + "; permission to write is not checked");
        } catch (TrackerException e) {
            return ProviderHealth.down("cannot read issues in " + place + ": " + tracker + " "
                    + (e.status() == null ? "gave no usable answer" : "answered " + e.status()));
        } catch (Exception e) {
            return ProviderHealth.down("cannot read issues in " + place, e);
        }
    }
}
