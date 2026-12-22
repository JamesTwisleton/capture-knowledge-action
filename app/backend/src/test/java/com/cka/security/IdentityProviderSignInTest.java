package com.cka.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.provider.capture.CapturedItems;
import com.cka.testsupport.Browser;
import com.cka.testsupport.FakeIdentityProvider;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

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
        return "{\"title\":\"" + title + "\"}";
    }

    @ParameterizedTest(name = "{0}: read {1}, retry {2}, administer {3}")
    @CsvSource({
        "viewer@example.com,        200, 403, 403",
        "approver@example.com,      200, 404, 403",
        "both@example.com,          200, 404, 403",
        "administrator@example.com, 200, 404, 200",
        "stranger@example.com,      403, 403, 403",
    })
    @DisplayName("Each role reaches its own endpoints and nothing above them")
    void rolesStopWhereTheyShould(String email, int read, int retry, int administer) {
        var browser = signedInAs(email);

        assertThat(browser.get("/api/captures/unstored").statusCode()).isEqualTo(read);
        // 404 is the endpoint's own answer: it was reached, and no such meeting is waiting.
        assertThat(browser.post("/api/captures/unstored/retry", retry("Never captured"))
                        .statusCode())
                .isEqualTo(retry);
        assertThat(browser.get("/actuator/flyway").statusCode()).isEqualTo(administer);
    }

    @Test
    @DisplayName("The name later code is given is the verified address, in one spelling")
    void theNameIsTheVerifiedAddress() {
        assertThat(signedInAs("APPROVER@example.com").get("/api/me").body())
                .contains("\"name\":\"approver@example.com\"", "\"role\":\"APPROVER\"");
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
        captured.remember("Forged 2026-12-22");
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
        assertThat(approver.post(path, retry("Forged 2026-12-22")).statusCode()).isEqualTo(204);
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

    @Test
    @DisplayName("The browser's question before a JSON change from the front end is answered yes")
    void preflightIsAnswered() {
        var browser = new Browser(port);

        var answer = browser.send(browser.to("/api/captures/unstored/retry")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", Browser.FRONT_END)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "content-type,x-csrf-token"));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.headers().firstValue("Access-Control-Allow-Headers").orElseThrow())
                .containsIgnoringCase("content-type")
                .containsIgnoringCase("x-csrf-token");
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
