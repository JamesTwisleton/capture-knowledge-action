package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cka.pipeline.FailedStep;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.eventbus.FailedEvent.State;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** What each one does is {@code FailedStepsTest}'s. This is which request reaches which, and under whose name. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"cka.provider.eventbus=none", "cka.user-name=Sam", "cka.api.allowed-origin=http://localhost:3000"
        })
@DisplayName("Failed steps can be listed, retried, switched and dismissed over HTTP (T17)")
class FailedStepsControllerTest {

    @LocalServerPort
    private int port;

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
        when(steps.retry(eq(1L), any())).thenReturn(step(State.RETRYING));
        when(steps.switchProvider(eq(1L), any())).thenReturn(step(State.DONE));
        when(steps.dismiss(eq(1L), any())).thenReturn(step(State.DISMISSED));
    }

    @Test
    @DisplayName("Each does its own thing under the installation's name, whatever the request says")
    void eachReachesItsOwn() throws Exception {
        var list = send(request("").header("Origin", "http://localhost:3000"));
        assertThat(list.body()).contains("\"state\":\"FAILED\"");
        assertThat(list.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");

        assertThat(send(json("/1/retry")).body()).contains("\"state\":\"RETRYING\"");
        assertThat(send(json("/1/switch")).body()).contains("\"state\":\"DONE\"");
        assertThat(send(json("/1/dismiss")).body()).contains("\"state\":\"DISMISSED\"");

        verify(steps).retry(1, "Sam");
        verify(steps).switchProvider(1, "Sam");
        verify(steps).dismiss(1, "Sam");
    }

    @ParameterizedTest
    @DisplayName("Neither a form on another website nor a nameless installation can do any of them")
    @ValueSource(strings = {"retry", "switch", "dismiss"})
    void nobodyElseCan(String path) throws Exception {
        for (var type : List.of("text/plain", "application/x-www-form-urlencoded")) {
            var form =
                    request("/1/" + path).header("Content-Type", type).POST(HttpRequest.BodyPublishers.ofString("{}"));
            assertThat(send(form).statusCode()).isEqualTo(415);
        }
        assertThat(send(request("/1/" + path).POST(HttpRequest.BodyPublishers.noBody()))
                        .statusCode())
                .isEqualTo(415);
        var nameless = new FailedStepsController(steps, new DecidingPerson(" "));
        assertThatThrownBy(() -> {
                    switch (path) {
                        case "retry" -> nameless.retry(1);
                        case "switch" -> nameless.switchProvider(1);
                        default -> nameless.dismiss(1);
                    }
                })
                .hasMessageContaining("CKA_USER_NAME");
        verifyNoInteractions(steps);
    }

    private static FailedStep step(State state) {
        return new FailedStep(1, null, null, "action", "x", Instant.EPOCH, state, null, "x");
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/failed-steps" + path));
    }

    private HttpRequest.Builder json(String path) {
        return request(path)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"person\":\"Mallory\"}"));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
