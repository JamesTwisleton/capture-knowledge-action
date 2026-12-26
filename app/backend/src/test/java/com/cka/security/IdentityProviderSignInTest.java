package com.cka.security;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import com.cka.provider.capture.CapturedItems;
import com.cka.testsupport.Browser;
import com.cka.testsupport.FakeIdentityProvider;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** The whole flow over HTTP, against {@link FakeIdentityProvider}. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.access.local-password=",
            "cka.access.viewers=viewer@example.com, both@example.com",
            "cka.access.approvers=Approver@Example.com,both@example.com",
            "cka.access.administrators=administrator@example.com,kate@example.com"
        })
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("People sign in through an identity provider and get the role their verified address is listed for")
class IdentityProviderSignInTest {

    private static final FakeIdentityProvider PROVIDER = new FakeIdentityProvider();

    @TempDir
    private static Path directory;

    @LocalServerPort
    private int port;

    @Autowired
    private CapturedItems captured;

    @Autowired
    private JdbcOperations jdbc;

    @Autowired
    private WebApplicationContext application;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        register(registry, "company", "openid,email");
        register(registry, "without-openid", "email");
    }

    private static void register(DynamicPropertyRegistry registry, String name, String scope) {
        var client = "spring.security.oauth2.client.";
        registry.add(client + "registration." + name + ".client-id", () -> FakeIdentityProvider.CLIENT_ID);
        registry.add(client + "registration." + name + ".client-secret", () -> "made-up-for-this-test");
        registry.add(client + "registration." + name + ".scope", () -> scope);
        registry.add(client + "provider." + name + ".issuer-uri", PROVIDER::issuer);
        registry.add(client + "provider." + name + ".user-name-attribute", () -> "sub");
    }

    private Browser signedInAs(String email) {
        PROVIDER.nextPersonIs(Map.of("email", email, "email_verified", true), Map.of());
        var browser = new Browser(port);
        assertThat(browser.signInThrough("company")).isEqualTo(Browser.FRONT_END);
        return browser;
    }

    private void assertRefused(Map<String, Object> idToken, Map<String, Object> userInfo) {
        PROVIDER.nextPersonIs(idToken, userInfo);
        var browser = new Browser(port);

        assertThat(browser.signInThrough("company")).contains("Invalid credentials");
        assertThat(browser.get("/api/me").statusCode()).isEqualTo(401);
    }

    private static String retry(String title) {
        return "{\"sourceId\":\"" + title + "\"}";
    }

    /** Every endpoint that needs a role, with the lowest that reaches it. */
    private static final Map<String, Role> LOWEST_ROLE = Map.ofEntries(
            entry("GET /api/actions", Role.VIEWER),
            entry("GET /api/captures/unstored", Role.VIEWER),
            entry("GET /api/failed-steps", Role.VIEWER),
            entry("GET /api/meetings", Role.VIEWER),
            entry("GET /api/meetings/{chainId}/chain", Role.VIEWER),
            entry("GET /api/meetings/{chainId}/note", Role.VIEWER),
            entry("GET /api/status", Role.VIEWER),
            entry("GET /api/trust", Role.VIEWER),
            entry("GET /api/unmatched-mentions", Role.VIEWER),
            entry("POST /api/actions/accept", Role.APPROVER),
            entry("POST /api/actions/reject", Role.APPROVER),
            entry("POST /api/actions/{id}/retry", Role.APPROVER),
            entry("POST /api/captures/unstored/retry", Role.APPROVER),
            entry("POST /api/failed-steps/{id}/retry", Role.APPROVER),
            entry("GET /actuator/flyway", Role.ADMINISTRATOR),
            entry("GET /actuator/prometheus", Role.ADMINISTRATOR),
            entry("GET /api/configuration", Role.ADMINISTRATOR),
            entry("GET /api/configuration/proposals", Role.ADMINISTRATOR),
            entry("GET /api/configuration/proposals/{id}", Role.ADMINISTRATOR),
            entry("GET /api/configuration/proposals/{id}/older-recordings", Role.ADMINISTRATOR),
            entry("GET /api/prompts", Role.ADMINISTRATOR),
            entry("GET /api/suggestions", Role.ADMINISTRATOR),
            entry("GET /api/thresholds", Role.ADMINISTRATOR),
            entry("GET /api/work-items", Role.ADMINISTRATOR),
            entry("POST /api/actions/{id}/dismiss", Role.ADMINISTRATOR),
            entry("POST /api/configuration/proposals", Role.ADMINISTRATOR),
            entry("POST /api/configuration/proposals/{id}/approve", Role.ADMINISTRATOR),
            entry("POST /api/configuration/proposals/{id}/discard", Role.ADMINISTRATOR),
            entry("POST /api/demo/reset", Role.ADMINISTRATOR),
            entry("POST /api/failed-steps/{id}/dismiss", Role.ADMINISTRATOR),
            entry("POST /api/failed-steps/{id}/switch", Role.ADMINISTRATOR),
            entry("POST /api/prompts", Role.ADMINISTRATOR),
            entry("POST /api/unmatched-mentions/{id}/dismiss", Role.ADMINISTRATOR),
            entry("POST /api/unmatched-mentions/{id}/link", Role.ADMINISTRATOR),
            entry("PUT /api/thresholds", Role.ADMINISTRATOR));

    @Test
    @DisplayName("Every endpoint is reached by the role it was given and those above it, and by nobody below")
    void everyEndpointHasItsRole() {
        var existing = EveryEndpointTest.endpointsOf(application);
        // These need no role: anybody may ask whether CKA is up, and whoever is signed in who they are.
        existing.removeAll(Set.of("GET /actuator/health", "GET /api/me"));
        existing.removeIf(endpoint -> endpoint.endsWith(" /error"));
        // Boot adds these two beside the ones CKA asks for, and nobody may call them.
        assertThat(existing.removeAll(Set.of("GET /actuator", "GET /actuator/health/**")))
                .isTrue();
        assertThat(signedInAs("administrator@example.com").get("/actuator").statusCode())
                .isEqualTo(403);
        assertThat(signedInAs("administrator@example.com")
                        .get("/actuator/health/ping")
                        .statusCode())
                .isEqualTo(403);
        assertThat(LOWEST_ROLE.keySet()).containsExactlyInAnyOrderElementsOf(existing);

        var people = new LinkedHashMap<String, Role>();
        people.put("stranger@example.com", null);
        people.put("viewer@example.com", Role.VIEWER);
        people.put("approver@example.com", Role.APPROVER);
        people.put("both@example.com", Role.APPROVER);
        people.put("administrator@example.com", Role.ADMINISTRATOR);
        people.forEach((email, role) -> {
            var browser = signedInAs(email);
            var may = browser.get("/api/me").body();
            LOWEST_ROLE.forEach((endpoint, lowest) -> {
                var call = endpoint.split(" ");
                // "none" is not a number or a meeting, and an empty request changes nothing, so each answers 400.
                var status = browser.change(call[0], call[1].replaceAll("\\{[^}]+}", "none"), "{}")
                        .statusCode();
                assertThat(status != 403)
                        .as("%s: %s gave %s", email, endpoint, status)
                        .isEqualTo(role != null && role.compareTo(lowest) >= 0);
                // What the front end is told, so that it offers nothing that would be refused.
                assertThat(may.contains("\"" + endpoint + "\""))
                        .as("%s is told that they may %s", email, endpoint)
                        .isEqualTo(status != 403 && call[1].startsWith("/api/"));
                assertThat(status).as(endpoint).isNotIn(401, 405, 415).isLessThan(500);
            });
        });
    }

    @Test
    @DisplayName("The name later code is given is the verified address, in one spelling")
    void theNameIsTheVerifiedAddress() {
        assertThat(signedInAs("APPROVER@example.com").get("/api/me").body())
                .contains("\"name\":\"approver@example.com\"", "\"role\":\"APPROVER\"");
    }

    @Test
    @DisplayName("me.json, which the front end is built against, is what an administrator gets")
    void theExampleIsReal() throws IOException {
        var json = JsonMapper.builder().build();
        var example = json.readTree(Path.of("src/test/resources/api/me.json"));

        var me = json.readTree(
                signedInAs("administrator@example.com").get("/api/me").body());

        assertThat(me.propertyNames()).containsExactlyElementsOf(example.propertyNames());
        assertThat(me.get("may")).isEqualTo(example.get("may"));
    }

    @Test
    @DisplayName("A decision is recorded under the address of whoever made it")
    void aDecisionCarriesTheirAddress() {
        var line = "{\"mention\":0.7,\"from\":0.9}";

        assertThat(signedInAs("administrator@example.com")
                        .change("PUT", "/api/thresholds", line)
                        .statusCode())
                .isEqualTo(200);

        assertThat(jdbc.queryForObject("SELECT decider_name FROM audit_entry", String.class))
                .isEqualTo("administrator@example.com");
    }

    @Test
    @DisplayName("Somebody nobody has listed is signed in, has no role, and can be told so")
    void signedInWithoutARole() {
        assertThat(signedInAs("stranger@example.com").get("/api/me").body())
                .contains("\"name\":\"stranger@example.com\"", "\"role\":null");
    }

    @Test
    @DisplayName("An address the provider has not verified does not sign in, listed or not")
    void unverifiedAddressIsRefused(CapturedOutput log) {
        assertRefused(Map.of("email", "administrator@example.com", "email_verified", false), Map.of());
        // What Microsoft Entra ID sends: an address, and nothing about whether it was verified.
        assertRefused(Map.of("email", "administrator@example.com"), Map.of());
        assertThat(log).contains("Sign-in failed: The identity provider gave no verified email address in plain ASCII");
    }

    @Test
    @DisplayName("One source's verified flag does not vouch for the other source's address")
    void verifiedFlagBelongsToItsOwnAddress() {
        assertRefused(Map.of("email_verified", true), Map.of("email", "administrator@example.com"));

        PROVIDER.nextPersonIs(
                Map.of("email", "viewer@example.com", "email_verified", true),
                Map.of("email", "administrator@example.com"));
        var browser = new Browser(port);
        browser.signInThrough("company");
        assertThat(browser.get("/api/me").body()).contains("\"name\":\"viewer@example.com\"", "\"role\":\"VIEWER\"");
    }

    @Test
    @DisplayName("An address that only looks like a listed one once lower-cased is refused")
    void lookalikeAddressIsRefused() {
        // Lower-casing the Kelvin sign gives an ordinary k, and "kate" is on the list.
        assertRefused(Map.of("email", "\u212Aate@example.com", "email_verified", true), Map.of());
    }

    @Test
    @DisplayName("When both sources give a verified address, the signed ID token's is used")
    void idTokenWins() {
        PROVIDER.nextPersonIs(
                Map.of("email", "viewer@example.com", "email_verified", true),
                Map.of("email", "administrator@example.com", "email_verified", true));
        var browser = new Browser(port);
        browser.signInThrough("company");

        assertThat(browser.get("/api/me").body()).contains("\"name\":\"viewer@example.com\"", "\"role\":\"VIEWER\"");
    }

    @Test
    @DisplayName("The log gives the provider's reason for a refusal, and nobody can add a line of their own to it")
    void refusalIsLoggedOnOneLine(CapturedOutput log) {
        PROVIDER.nextSignInIsRefused("not today\r\u0085\u2028\nan invented log line");

        assertThat(new Browser(port).signInThrough("company")).contains("Invalid credentials");
        assertThat(log).contains("not today    an invented log line");
    }

    @Test
    @DisplayName("An address only the user info endpoint gives is accepted when it is verified there")
    void userInfoAddressIsAccepted() {
        PROVIDER.nextPersonIs(Map.of(), Map.of("email", "viewer@example.com", "email_verified", true));
        var browser = new Browser(port);
        browser.signInThrough("company");

        assertThat(browser.get("/api/me").body()).contains("\"role\":\"VIEWER\"");
    }

    @Test
    @DisplayName("A provider set up without the openid scope signs nobody in")
    void openidIsRequired(CapturedOutput log) {
        PROVIDER.nextPersonIs(Map.of(), Map.of("email", "administrator@example.com", "email_verified", true));
        var browser = new Browser(port);
        browser.signInThrough("without-openid");

        assertThat(browser.get("/api/me").statusCode()).isEqualTo(401);
        assertThat(log).contains("Sign-in failed: The registration must ask for the openid scope");
    }

    @Test
    @DisplayName("Another website cannot make a signed-in person's browser change anything")
    void forgedRequestsAreRefused() {
        captured.remember("Forged 2026-12-22", "Forged 2026-12-22");
        var approver = signedInAs("approver@example.com");
        var path = "/api/captures/unstored/retry";
        var body = HttpRequest.BodyPublishers.ofString(retry("Forged 2026-12-22"));

        // The browser adds the cookie to all three. Only the page CKA serves can read the token.
        var withoutToken = approver.send(approver.to(path).POST(body));
        var withAGuess =
                approver.send(approver.to(path).header("X-CSRF-TOKEN", "guess").POST(body));
        var signOut = approver.send(approver.to("/logout").POST(HttpRequest.BodyPublishers.noBody()));

        assertThat(withoutToken.statusCode()).isEqualTo(403);
        assertThat(withAGuess.statusCode()).isEqualTo(403);
        assertThat(signOut.statusCode()).isEqualTo(403);
        assertThat(captured.alreadyCaptured("Forged 2026-12-22")).isTrue();
        // With the token it gets as far as being refused for another reason: no folder is watched here.
        assertThat(approver.post(path, retry("Forged 2026-12-22")).statusCode()).isEqualTo(409);
    }

    @Test
    @DisplayName("Only the front end's origin may read an answer, the token included")
    void otherOriginsCannotRead() {
        var viewer = signedInAs("viewer@example.com");

        var fromFrontEnd = viewer.send(viewer.to("/api/me").header("Origin", Browser.FRONT_END));

        assertThat(fromFrontEnd.headers().firstValue("Access-Control-Allow-Origin"))
                .contains(Browser.FRONT_END);
        assertThat(fromFrontEnd.headers().firstValue("Access-Control-Allow-Credentials"))
                .contains("true");
        // The second is another program on the same laptop, which the cookie does reach.
        for (var origin : List.of("https://evil.example", "http://localhost:3001")) {
            var fromElsewhere = viewer.send(viewer.to("/api/me").header("Origin", origin));
            assertThat(fromElsewhere.statusCode()).as(origin).isEqualTo(403);
            assertThat(fromElsewhere.body()).as(origin).doesNotContain("viewer@example.com");
        }
    }

    @ParameterizedTest
    @CsvSource({"POST, /api/captures/unstored/retry", "PUT, /api/thresholds"})
    @DisplayName("The browser's question before a JSON change is answered yes for the front end only")
    void preflightIsAnswered(String method, String path) {
        assertThat(preflight(method, path, "https://evil.example").statusCode()).isEqualTo(403);

        var answer = preflight(method, path, Browser.FRONT_END);

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.headers().firstValue("Access-Control-Allow-Headers").orElseThrow())
                .containsIgnoringCase("content-type")
                .containsIgnoringCase("x-csrf-token");
    }

    private HttpResponse<String> preflight(String method, String path, String origin) {
        var browser = new Browser(port);
        return browser.send(browser.to(path)
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin)
                .header("Access-Control-Request-Method", method)
                .header("Access-Control-Request-Headers", "content-type,x-csrf-token"));
    }

    @Test
    @DisplayName("Signing out ends the session")
    void signingOut() {
        var viewer = signedInAs("viewer@example.com");

        assertThat(viewer.post("/logout", "").statusCode()).isEqualTo(204);
        assertThat(viewer.get("/api/me").statusCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("With no local password there is no password sign-in at all")
    void noLocalAccountUnlessAskedFor() {
        var response = new Browser(port).get("/login");

        assertThat(response.body()).contains("/oauth2/authorization/company").doesNotContain("password");
    }
}
