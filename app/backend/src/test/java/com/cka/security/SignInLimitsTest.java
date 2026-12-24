package com.cka.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.cka.testsupport.Browser;
import com.cka.testsupport.FakeIdentityProvider;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;

/** Over HTTP with a clock the test moves, because what ends a session is the order the filters run in. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.access.local-password=" + SignInLimitsTest.PASSWORD,
            "cka.access.viewers=viewer@example.com"
        })
@DisplayName("A sign-in ends after 30 minutes without a person, and after 12 hours whatever happens")
class SignInLimitsTest {

    static final String PASSWORD = "made-up-for-this-test";

    private static final FakeIdentityProvider PROVIDER = new FakeIdentityProvider();
    private static Duration later = Duration.ZERO;

    @TempDir
    private static Path directory;

    @TestBean
    private Clock clock;

    @LocalServerPort
    private int port;

    static Clock clock() {
        return new Clock() {
            @Override
            public Instant instant() {
                return Instant.now().plus(later);
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                throw new UnsupportedOperationException();
            }
        };
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        var client = "spring.security.oauth2.client.";
        registry.add(client + "registration.company.client-id", () -> FakeIdentityProvider.CLIENT_ID);
        registry.add(client + "registration.company.client-secret", () -> "made-up-for-this-test");
        registry.add(client + "registration.company.scope", () -> "openid,email");
        registry.add(client + "provider.company.issuer-uri", PROVIDER::issuer);
    }

    private static void pass(Duration time) {
        later = later.plus(time);
    }

    private Browser signedIn() {
        return new Browser(port).signInAsLocal(PASSWORD);
    }

    /** What an open page asks by itself. */
    private static HttpResponse<String> refresh(Browser browser) {
        return browser.get("/api/me");
    }

    /** The same question from a page that somebody has just touched. */
    private static HttpResponse<String> touch(Browser browser) {
        return browser.send(browser.to("/api/me").header("X-Person-Active", "true"));
    }

    private static void assertEnded(HttpResponse<String> response, String because) {
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).isEqualTo("{\"endedBecause\":\"" + because + "\"}");
    }

    @Test
    @DisplayName("A page that only refreshes itself is signed out after 30 minutes")
    void refreshingIsNotActivity() {
        var page = signedIn();
        for (var minutes = 0; minutes < 29; minutes++) {
            pass(Duration.ofMinutes(1));
            assertThat(refresh(page).statusCode()).isEqualTo(200);
        }

        pass(Duration.ofMinutes(1));

        assertEnded(refresh(page), "IDLE");
    }

    @Test
    @DisplayName("Somebody who uses the page stays signed in, until 12 hours after signing in")
    void activityLastsTwelveHours() {
        var page = signedIn();
        for (var minutes = 20; minutes < 12 * 60; minutes += 20) {
            pass(Duration.ofMinutes(20));
            assertThat(touch(page).statusCode()).isEqualTo(200);
        }

        pass(Duration.ofMinutes(20));

        assertEnded(touch(page), "LONGEST");
    }

    @Test
    @DisplayName("Touching the page after the time is up does not bring the sign-in back")
    void tooLate() {
        var page = signedIn();
        pass(Duration.ofMinutes(31));

        assertEnded(touch(page), "IDLE");
        assertEnded(touch(page), "IDLE");
    }

    @Test
    @DisplayName("A change sent after the time is up is refused, even with its forged-request token")
    void changesAreRefused() {
        var page = signedIn();
        pass(Duration.ofMinutes(31));

        assertThat(page.change("PUT", "/api/thresholds", "{\"mention\":0.7,\"from\":0.9}")
                        .statusCode())
                .isEqualTo(401);
    }

    @Test
    @DisplayName("The page is told how long is left, and which limit comes first")
    void timeLeft() {
        var page = signedIn();
        pass(Duration.ofMinutes(26));
        assertLeft(refresh(page), 4, "IDLE");
        assertLeft(touch(page), 30, "IDLE");

        for (var minutes = 26; minutes < 11 * 60 + 46; minutes += 20) {
            pass(Duration.ofMinutes(20));
            touch(page);
        }
        assertLeft(refresh(page), 14, "LONGEST");
    }

    private static void assertLeft(HttpResponse<String> response, int minutes, String endsBecause) {
        assertThat(response.body()).contains("\"endsBecause\":\"" + endsBecause + "\"");
        var seconds = Integer.parseInt(response.body().replaceAll(".*\"secondsLeft\":(\\d+).*", "$1"));
        assertThat(seconds).isBetween(minutes * 60 - 30, minutes * 60);
    }

    @ParameterizedTest
    @ValueSource(ints = {31, 13 * 60})
    @DisplayName("Signing in again starts both limits again, whether or not the last sign-in had ended")
    void signingInAgain(int minutes) {
        var page = signedIn();
        pass(Duration.ofMinutes(minutes));
        assertThat(refresh(page).statusCode()).isEqualTo(401);

        page.signInAsLocal(PASSWORD);
        assertLeft(refresh(page), 30, "IDLE");

        pass(Duration.ofMinutes(20));
        page.signInAsLocal(PASSWORD);
        assertLeft(refresh(page), 30, "IDLE");
    }

    @Test
    @DisplayName("Signing in again before the 12 hours are up starts another 12")
    void renewing() {
        var page = signedIn();
        for (var minutes = 0; minutes < 11 * 60 + 40; minutes += 20) {
            pass(Duration.ofMinutes(20));
            touch(page);
        }
        assertLeft(refresh(page), 20, "LONGEST");

        page.signInAsLocal(PASSWORD);

        assertLeft(refresh(page), 30, "IDLE");
    }

    @Test
    @DisplayName("A sign-in page opened before the time was up still works after it")
    void signInPageOpenedEarlier() {
        var page = signedIn().openSignInPage();
        pass(Duration.ofMinutes(31));
        refresh(page);

        page.submitSignIn("local", PASSWORD);

        assertThat(refresh(page).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("Somebody signed in through an identity provider has the same limits")
    void identityProvider() {
        PROVIDER.nextPersonIs(Map.of("email", "viewer@example.com", "email_verified", true), Map.of());
        var page = new Browser(port);
        assertThat(page.signInThrough("company")).isEqualTo(Browser.FRONT_END);

        pass(Duration.ofMinutes(31));

        assertEnded(refresh(page), "IDLE");
    }

    @Test
    @DisplayName(
            "Tomcat, which this clock does not move, keeps the session past both limits, so the reason is not lost")
    void tomcatKeepsTheReason() {
        var session = new MockHttpSession();

        new SignInLimits(clock).start(session);

        assertThat(Duration.ofSeconds(session.getMaxInactiveInterval())).isGreaterThan(SignInLimits.LONGEST);
    }

    @Test
    @DisplayName("Somebody who was never signed in, or who signed out, is given no reason")
    void noReason() {
        var page = signedIn();
        assertThat(page.post("/logout", "").statusCode()).isEqualTo(204);

        assertThat(refresh(page).body()).isEmpty();
        assertThat(refresh(new Browser(port)).body()).isEmpty();
    }

    @Test
    @DisplayName("The browser lets the front end say that a person did something")
    void preflight() {
        var browser = new Browser(port);
        var answer = browser.send(browser.to("/api/status")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", Browser.FRONT_END)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "x-person-active"));

        assertThat(answer.headers().firstValue("Access-Control-Allow-Headers").orElse(""))
                .containsIgnoringCase("x-person-active");
    }
}
