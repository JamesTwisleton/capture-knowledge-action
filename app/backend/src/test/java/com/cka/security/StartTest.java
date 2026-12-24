package com.cka.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cka.CaptureKnowledgeActionApplication;
import com.cka.testsupport.Browser;
import com.cka.testsupport.FakeIdentityProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.commons.util.ExceptionUtils;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts the real application with each configuration, because refusing to start is the behaviour. */
@DisplayName("Which configurations start, and who can sign in to them")
class StartTest {

    private static final String LOCAL_ACCOUNT = "--cka.access.local-password=made-up-for-this-test";
    private static final String ASSISTANT_KEY = "--cka.mcp.assistant-key=made-up-for-this-test-0123456789";
    private static final String PRODUCTION = "--spring.profiles.active=production";

    @TempDir
    private Path directory;

    private ConfigurableApplicationContext start(String... arguments) {
        return start(0, arguments);
    }

    private ConfigurableApplicationContext start(int port, String... arguments) {
        var all = new ArrayList<>(List.of(
                "--server.port=" + port,
                "--cka.provider.eventbus=none",
                // Named because the container running these tests may have its own.
                "--cka.api.allowed-origin=" + Browser.FRONT_END,
                "--spring.datasource.url=jdbc:sqlite:" + directory.resolve("cka.db")));
        all.addAll(List.of(arguments));
        if (!all.contains(LOCAL_ACCOUNT)) {
            all.add("--cka.access.local-password=");
        }
        if (all.stream().noneMatch(argument -> argument.startsWith("--cka.mcp.assistant-key="))) {
            all.add("--cka.mcp.assistant-key=");
        }
        return new SpringApplicationBuilder(CaptureKnowledgeActionApplication.class)
                // What DevTools does to every development start.
                .properties("server.servlet.session.persistent=true")
                .run(all.toArray(String[]::new));
    }

    private static String[] identityProvider(String... others) {
        var client = "--spring.security.oauth2.client.";
        var all = new ArrayList<>(List.of(others));
        all.add(client + "registration.company.client-id=" + FakeIdentityProvider.CLIENT_ID);
        all.add(client + "registration.company.client-secret=made-up-for-this-test");
        all.add(client + "registration.company.scope=openid,email");
        all.add(client + "provider.company.issuer-uri=" + new FakeIdentityProvider().issuer());
        return all.toArray(String[]::new);
    }

    private static int port(ConfigurableApplicationContext application) {
        return application.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    }

    @Test
    @DisplayName("Production refuses to start with the local account, even beside an identity provider")
    void productionRefusesTheLocalAccount() {
        assertThatThrownBy(() -> start(identityProvider(PRODUCTION, LOCAL_ACCOUNT)))
                .hasStackTraceContaining("no local account (cka.access.local-password)");
    }

    @Test
    @DisplayName("Production refuses to start with no identity provider")
    void productionNeedsAnIdentityProvider() {
        assertThatThrownBy(() -> start(PRODUCTION)).hasStackTraceContaining("needs an identity provider");
    }

    @Test
    @DisplayName("Production refuses to start with the assistants' shared key, and does not print it")
    void productionRefusesTheAssistantKey() {
        assertThatThrownBy(() -> start(identityProvider(PRODUCTION, ASSISTANT_KEY)))
                .hasStackTraceContaining("does not allow an assistant key")
                .satisfies(StartTest::doesNotPrintTheKey);
    }

    @Test
    @DisplayName("A key that is short enough to guess, or badly formed, stops the start and is not printed")
    void weakAssistantKey() {
        for (var key :
                List.of("made-up-for-this-test-012345678", "made-up-for-this-test 0123456789", "made-up-".repeat(10))) {
            assertThatThrownBy(() -> start("--cka.mcp.assistant-key=" + key))
                    .hasStackTraceContaining("cka.mcp.assistant-key, must be 32 to 72")
                    .satisfies(StartTest::doesNotPrintTheKey);
        }
    }

    private static void doesNotPrintTheKey(Throwable failure) {
        assertThat(ExceptionUtils.readStackTrace(failure)).doesNotContain("made-up");
    }

    @Test
    @DisplayName("With no assistant key set, nobody can call /mcp")
    void noAssistantKey() {
        try (var application = start()) {
            var caller = new Browser(port(application));
            assertThat(caller.send(caller.to("/mcp")
                                    .header("Authorization", "Bearer made-up-for-this-test-0123456789")
                                    .POST(HttpRequest.BodyPublishers.ofString("{}")))
                            .statusCode())
                    .isEqualTo(401);
        }
    }

    @Test
    @DisplayName("Production starts with an identity provider, and its cookie is for HTTPS only")
    void productionStarts() throws Exception {
        try (var application = start(identityProvider(PRODUCTION))) {
            var signIn = HttpClient.newHttpClient()
                    .send(
                            HttpRequest.newBuilder(URI.create(
                                            "http://localhost:" + port(application) + "/oauth2/authorization/company"))
                                    .build(),
                            HttpResponse.BodyHandlers.discarding());

            assertThat(signIn.headers().firstValue("Set-Cookie").orElseThrow())
                    .contains("Secure", "HttpOnly", "SameSite=Lax");
        }
    }

    @Test
    @DisplayName("A fresh clone starts, and nobody can sign in until a password is set")
    void nothingConfiguredMeansNobody() {
        try (var application = start()) {
            assertThat(new Browser(port(application)).get("/login").statusCode())
                    .isEqualTo(401);
        }
    }

    @Test
    @DisplayName("The local account signs in with its password, and there is no other account")
    void localAccount() {
        // Boot's own way of adding an account, which would otherwise be a second one.
        try (var application = start(
                LOCAL_ACCOUNT,
                "--spring.security.user.password=another",
                "--spring.security.user.roles=ADMINISTRATOR")) {
            var second = new Browser(port(application)).signIn("user", "another");
            assertThat(second.get("/api/me").statusCode()).isEqualTo(401);

            var guesser = new Browser(port(application)).signInAsLocal("a guess");
            assertThat(guesser.get("/api/me").statusCode()).isEqualTo(401);

            var owner = new Browser(port(application)).openSignInPage();
            var sessionBefore = owner.sessionId();
            owner.signInAsLocal("made-up-for-this-test");
            assertThat(owner.sessionId())
                    .as("a new session, so one planted in the browser beforehand is useless")
                    .isNotEqualTo(sessionBefore);
            assertThat(owner.get("/api/me").body()).contains("\"name\":\"local\"", "\"role\":\"ADMINISTRATOR\"");
        }
    }

    @Test
    @DisplayName("A restart signs everyone out, so a removed role is gone even under DevTools")
    void restartEndsSessions() {
        Browser owner;
        int port;
        try (var application = start(LOCAL_ACCOUNT)) {
            port = port(application);
            owner = new Browser(port).signInAsLocal("made-up-for-this-test");
        }
        try (var restarted = start(port, LOCAL_ACCOUNT)) {
            assertThat(owner.get("/api/me").statusCode()).isEqualTo(401);
        }
    }
}
