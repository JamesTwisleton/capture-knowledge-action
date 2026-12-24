package com.cka.provider.capture;

import com.google.auth.oauth2.ClientId;
import com.google.auth.oauth2.PKCEProvider;
import com.google.auth.oauth2.UserAuthorizer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The one-time consent flow (T09): approve in a browser, and CKA gets the refresh token it then
 * uses to read Drive with nobody present. Run it through {@code app/scripts/google-consent.sh},
 * which starts it in the backend's image and stores the token as a secret.
 *
 * <p>The refresh token is the only thing written to standard output, so the script can capture it
 * without showing it. Everything for the person goes to standard error.
 *
 * <p>Any page open in the browser can send a request to the callback, and so can another container.
 * An unchecked one could connect CKA to a stranger's Drive, whose "meetings" it would then trust.
 * So the callback acts only on the answer to this run's own request, once: {@code state} is random
 * and must come back unchanged, and PKCE makes Google refuse a code issued for any other request.
 */
public final class GoogleConsent {

    /**
     * Read-only, and the narrowest scope that can list a folder and export a Doc. CKA never
     * writes to Drive: a recording is the one thing in the pipeline that cannot be regenerated,
     * so the credential it holds should not be able to touch one.
     */
    private static final List<String> SCOPES = List.of("https://www.googleapis.com/auth/drive.readonly");

    private GoogleConsent() {}

    /** Takes the port to listen on, which the script publishes under the same number. */
    public static void main(String[] args) throws Exception {
        var port = Integer.parseInt(args[0]);
        try {
            var google =
                    UserAuthorizer.newBuilder().setClientId(ClientId.of(secret("client-id"), secret("client-secret")));
            // Every interface of the container, because Docker's published port arrives on its
            // network one. What the host exposes is the script's --publish, on 127.0.0.1.
            var server = HttpServer.create(new InetSocketAddress(port), 0);
            System.out.println(refreshToken(google, server, System.err, Duration.ofMinutes(5)));
        } catch (IllegalStateException | IOException e) {
            System.err.println("\n" + e.getMessage());
            System.exit(1);
        }
    }

    static String refreshToken(UserAuthorizer.Builder google, HttpServer server, PrintStream person, Duration patience)
            throws IOException, InterruptedException {
        var callback = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var state = random();
        var authorizer = google.setScopes(SCOPES)
                .setCallbackUri(callback)
                .setPKCEProvider(new Pkce(random()))
                .build();

        var answer = new CompletableFuture<String>();
        server.createContext("/", exchange -> receive(exchange, state, answer));
        // A thread each, so that a connection left hanging cannot hold up the real answer.
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        try {
            // Permissions this account gave the same client earlier are left out of the token.
            // Nothing else is added. UserAuthorizer already sets access_type=offline, which is what
            // asks for a refresh token at all, and approval_prompt=force, which makes Google issue a
            // new one even for an account that has approved before. Adding prompt=consent for that
            // second job is both redundant and rejected: Google returns "Conflict params:
            // approval_prompt and prompt".
            person.println("Open this in a browser on this computer and approve:\n\n"
                    + authorizer.getAuthorizationUrl(null, state, callback, Map.of("include_granted_scopes", "false"))
                    + "\n\nWaiting for Google to send you back…");

            var code = answer.get(patience.toMillis(), TimeUnit.MILLISECONDS);
            var token = authorizer.getCredentialsFromCode(code, callback).getRefreshToken();
            if (token == null) {
                // Google can still withhold one for an account that has approved before — worth
                // saying, because the flow otherwise looks successful.
                throw new IllegalStateException("Google returned no refresh token. Remove CKA from "
                        + "myaccount.google.com/permissions and run this again.");
            }
            return token;
        } catch (TimeoutException e) {
            throw new IllegalStateException("Nothing came back in time. Nothing has changed; run it again.");
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause().getMessage());
        } finally {
            // Up to a second, so that the browser gets the reply it is still being sent.
            server.stop(1);
        }
    }

    private static void receive(HttpExchange exchange, String state, CompletableFuture<String> answer)
            throws IOException {
        var query =
                UriComponentsBuilder.fromUri(exchange.getRequestURI()).build().getQueryParams();
        var code = query.getFirst("code");
        var ours = MessageDigest.isEqual(bytes(state), bytes(query.getFirst("state")));

        // A request that is not ours is refused and the wait goes on, so that it cannot end the flow.
        var accepted = ours
                && (code != null
                        ? answer.complete(URLDecoder.decode(code, StandardCharsets.UTF_8))
                        : answer.completeExceptionally(
                                new IllegalStateException("Google access was not approved. Nothing has changed.")));
        var reply = bytes(
                accepted
                        ? "CKA has Google's answer. Close this tab and go back to the terminal."
                        : "This is not the answer CKA is waiting for.");
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(accepted ? 200 : 400, reply.length);
        try (var out = exchange.getResponseBody()) {
            out.write(reply);
        }
    }

    private static String random() {
        var random = new byte[32];
        new SecureRandom().nextBytes(random);
        return base64(random);
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Not the library's {@code DefaultPKCEProvider}: its verifier is 172 characters and ends in
     * {@code ==}, where RFC 7636 allows at most 128 and no {@code =}.
     */
    private record Pkce(String getCodeVerifier) implements PKCEProvider {

        @Override
        public String getCodeChallengeMethod() {
            return "S256";
        }

        @Override
        public String getCodeChallenge() {
            try {
                return base64(MessageDigest.getInstance("SHA-256").digest(bytes(getCodeVerifier)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static byte[] bytes(String text) {
        return text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
    }

    /** Read from the file {@code setup.sh} writes, because no Spring application is running here. */
    private static String secret(String name) throws IOException {
        var file = Path.of("/run/secrets/cka/cka.capture.google-drive." + name);
        if (!Files.isReadable(file)) {
            throw new IllegalStateException("CKA cannot read " + file.getFileName()
                    + ". Run app/setup.sh. On Linux, see \"Secrets\" in docs/docker-environment.md.");
        }
        return Files.readString(file).strip();
    }
}
