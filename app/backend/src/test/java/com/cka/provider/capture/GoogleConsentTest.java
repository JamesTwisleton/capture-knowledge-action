package com.cka.provider.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.auth.oauth2.ClientId;
import com.google.auth.oauth2.UserAuthorizer;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;

/** The consent flow against a fake Google that, like the real one, ties a code to the request it was issued for. */
@DisplayName("Google consent")
@Timeout(20)
class GoogleConsentTest {

    private final ByteArrayOutputStream shown = new ByteArrayOutputStream();
    private FakeGoogle google;

    @BeforeEach
    void startGoogle() throws IOException {
        google = new FakeGoogle();
    }

    @AfterEach
    void stopGoogle() {
        google.server.stop(0);
    }

    @Test
    @DisplayName("approving in the browser yields the refresh token, which is not shown")
    void approval() throws Exception {
        var token = consent(Duration.ofSeconds(10));
        var request = requestShown();

        assertThat(request.getFirst("scope")).endsWith("/auth/drive.readonly").doesNotContain(" ", "+", "%20");
        // Otherwise the token would also carry whatever this account once granted the same client.
        assertThat(request.get("include_granted_scopes")).containsExactly("false");
        assertThat(answer(request, google.approve(request), request.getFirst("state")))
                .isEqualTo(200);

        assertThat(token.get()).isEqualTo("token-for-4/code-1");
        assertThat(shown.toString()).doesNotContain("token-for", "the-client-secret");
    }

    @Test
    @DisplayName("an answer without this run's state is refused, and the real one still works")
    void forgedAnswer() throws Exception {
        var token = consent(Duration.ofSeconds(10));
        var request = requestShown();
        var strangersCode = google.approve(request);

        assertThat(answer(request, strangersCode, null)).isEqualTo(400);
        assertThat(answer(request, strangersCode, "guessed")).isEqualTo(400);
        assertThat(token).isNotDone();

        answer(request, google.approve(request), request.getFirst("state"));
        assertThat(token.get()).isEqualTo("token-for-4/code-2");
    }

    @Test
    @DisplayName("a code issued for another request is refused by Google, even with the right state")
    void codeFromAnotherRequest() throws Exception {
        var other = consent(Duration.ofSeconds(10));
        var otherRequest = requestShown();
        shown.reset();
        var token = consent(Duration.ofSeconds(10));
        var request = requestShown();

        assertThat(request.getFirst("state")).isNotEqualTo(otherRequest.getFirst("state"));
        answer(request, google.approve(otherRequest), request.getFirst("state"));

        assertThatThrownBy(token::get).hasMessageContaining("invalid_grant");
        other.cancel(true);
    }

    @Test
    @DisplayName("the answer is accepted once: a second one is refused while the first is exchanged")
    void replayedAnswer() throws Exception {
        google.pause = new CountDownLatch(1);
        var token = consent(Duration.ofSeconds(10));
        var request = requestShown();
        var state = request.getFirst("state");

        assertThat(answer(request, google.approve(request), state)).isEqualTo(200);
        assertThat(answer(request, google.approve(request), state)).isEqualTo(400);

        google.pause.countDown();
        assertThat(token.get()).isEqualTo("token-for-4/code-1");
        assertThatThrownBy(() -> answer(request, "code", state)).isInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("a connection left hanging does not hold up the real answer")
    void hangingConnection() throws Exception {
        var token = consent(Duration.ofSeconds(5));
        var request = requestShown();

        try (var hanging = new Socket(
                "127.0.0.1", URI.create(request.getFirst("redirect_uri")).getPort())) {
            hanging.getOutputStream().write("GET / HT".getBytes(StandardCharsets.US_ASCII));
            Thread.sleep(200);
            answer(request, google.approve(request), request.getFirst("state"));
            assertThat(token.get()).isEqualTo("token-for-4/code-1");
        }
    }

    @Test
    @DisplayName("declining in the browser ends the wait and says so")
    void declined() throws Exception {
        var token = consent(Duration.ofSeconds(10));
        var request = requestShown();

        get(request.getFirst("redirect_uri") + "?error=access_denied&state=" + request.getFirst("state"));

        assertThatThrownBy(token::get).hasMessageContaining("not approved");
    }

    @Test
    @DisplayName("nobody answering ends the wait and says so")
    void unanswered() {
        var token = consent(Duration.ofMillis(200));

        assertThatThrownBy(token::get).hasMessageContaining("Nothing came back in time");
    }

    @Test
    @DisplayName("Google withholding the refresh token is an error, with what to do about it")
    void noRefreshToken() throws Exception {
        google.withholdsToken = true;
        var token = consent(Duration.ofSeconds(10));
        var request = requestShown();

        answer(request, google.approve(request), request.getFirst("state"));

        assertThatThrownBy(token::get).hasMessageContaining("myaccount.google.com/permissions");
    }

    private CompletableFuture<String> consent(Duration patience) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var authorizer = UserAuthorizer.newBuilder()
                        .setClientId(ClientId.of("the-client-id", "the-client-secret"))
                        .setTokenServerUri(google.tokenUri());
                return GoogleConsent.refreshToken(
                        authorizer, listenOnLoopback(), new PrintStream(shown, true), patience);
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The parameters of the address the person is asked to open, once it has been shown. */
    private MultiValueMap<String, String> requestShown() throws InterruptedException {
        while (!shown.toString().contains("Waiting")) {
            Thread.sleep(10);
        }
        var url = shown.toString()
                .lines()
                .filter(line -> line.startsWith("https://"))
                .findFirst();
        var encoded =
                UriComponentsBuilder.fromUriString(url.orElseThrow()).build().getQueryParams();
        var decoded = new LinkedMultiValueMap<String, String>();
        encoded.forEach(
                (name, values) -> decoded.add(name, URLDecoder.decode(values.getFirst(), StandardCharsets.UTF_8)));
        return decoded;
    }

    private static int answer(MultiValueMap<String, String> request, String code, String state) throws Exception {
        return get(request.getFirst("redirect_uri") + "?code=" + URLEncoder.encode(code, StandardCharsets.UTF_8)
                + (state == null ? "" : "&state=" + state));
    }

    private static int get(String url) throws Exception {
        try (var browser = HttpClient.newHttpClient()) {
            return browser.send(HttpRequest.newBuilder(URI.create(url)).build(), BodyHandlers.discarding())
                    .statusCode();
        }
    }

    private static HttpServer listenOnLoopback() throws IOException {
        return HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    }

    private static class FakeGoogle {
        private final HttpServer server = listenOnLoopback();
        private final Map<String, String> challenges = new ConcurrentHashMap<>();
        private volatile CountDownLatch pause = new CountDownLatch(0);
        private volatile boolean withholdsToken;

        FakeGoogle() throws IOException {
            server.createContext("/token", exchange -> {
                var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                var form =
                        UriComponentsBuilder.newInstance().query(body).build().getQueryParams();
                var code = URLDecoder.decode(form.getFirst("code"), StandardCharsets.UTF_8);
                var verifier = URLDecoder.decode(form.getFirst("code_verifier"), StandardCharsets.UTF_8);
                var issuedFor = challenges.remove(code);
                var good = issuedFor != null
                        && verifier.matches("[A-Za-z0-9._~-]{43,128}")
                        && issuedFor.equals(sha256(verifier));
                try {
                    pause.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                var reply = (!good
                                ? "{\"error\":\"invalid_grant\"}"
                                : "{\"access_token\":\"a\",\"expires_in\":3600"
                                        + (withholdsToken ? "" : ",\"refresh_token\":\"token-for-" + code + "\"")
                                        + "}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(good ? 200 : 400, reply.length);
                exchange.getResponseBody().write(reply);
                exchange.close();
            });
            server.start();
        }

        /** What pressing Allow does: a code for this request, usable once. */
        String approve(MultiValueMap<String, String> request) {
            assertThat(request.getFirst("code_challenge_method")).isEqualTo("S256");
            var code = "4/code-" + (challenges.size() + 1);
            challenges.put(code, request.getFirst("code_challenge"));
            return code;
        }

        URI tokenUri() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/token");
        }

        private static String sha256(String verifier) {
            try {
                return Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256")
                                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
