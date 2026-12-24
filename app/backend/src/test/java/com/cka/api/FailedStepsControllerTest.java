package com.cka.api;

import static com.cka.testsupport.SignedInAsPat.PAT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cka.pipeline.FailedStep;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.eventbus.FailedEvent.State;
import com.cka.testsupport.Browser;
import com.cka.testsupport.SignedInAsPat;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** What each one does is {@code FailedStepsTest}'s. This is which request reaches which, and under whose name. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END
        })
@Import(SignedInAsPat.class)
@DisplayName("Failed steps can be listed, retried, switched and dismissed over HTTP (T17)")
class FailedStepsControllerTest {

    @LocalServerPort
    private int port;

    private Browser browser;

    @BeforeEach
    void signIn() {
        browser = new Browser(port).signInAsLocal("made-up-for-this-test");
    }

    @MockitoBean
    private FailedSteps steps;

    @DynamicPropertySource
    static void sqliteDatabase(DynamicPropertyRegistry registry) throws IOException {
        var database = Files.createTempDirectory("cka-failed-api-test").resolve("cka.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @BeforeEach
    void eachAnswersInItsOwnState() {
        when(steps.open()).thenReturn(List.of(step(State.FAILED)));
        when(steps.retry(eq(1L), anyString())).thenReturn(step(State.RETRYING));
        when(steps.switchProvider(eq(1L), any())).thenReturn(step(State.DONE));
        when(steps.dismiss(eq(1L), anyString())).thenReturn(step(State.DISMISSED));
    }

    @Test
    @DisplayName("Each does its own thing under the name of whoever is signed in, whatever the request says")
    void eachReachesItsOwn() throws Exception {
        var list = browser.get("/api/failed-steps");
        assertThat(list.body()).contains("\"state\":\"FAILED\"");

        assertThat(post("/1/retry").body()).contains("\"state\":\"RETRYING\"");
        assertThat(post("/1/switch").body()).contains("\"state\":\"DONE\"");
        assertThat(post("/1/dismiss").body()).contains("\"state\":\"DISMISSED\"");

        verify(steps).retry(1, PAT);
        verify(steps).switchProvider(1, PAT);
        verify(steps).dismiss(1, PAT);
    }

    @ParameterizedTest
    @DisplayName("A form on another website can do none of them")
    @ValueSource(strings = {"retry", "switch", "dismiss"})
    void aFormDoesNothing(String path) throws Exception {
        for (var type : List.of("text/plain", "application/x-www-form-urlencoded")) {
            assertThat(browser.postForm("/api/failed-steps/1/" + path, type, "{}")
                            .statusCode())
                    .isEqualTo(415);
        }
        assertThat(browser.postForm("/api/failed-steps/1/" + path, null, "").statusCode())
                .isEqualTo(415);
        verifyNoInteractions(steps);
    }

    private static FailedStep step(State state) {
        return new FailedStep(1, null, null, "action", "x", Instant.EPOCH, state, null, "x");
    }

    private HttpResponse<String> post(String path) {
        return browser.post("/api/failed-steps" + path, "{\"person\":\"Mallory\"}");
    }
}
