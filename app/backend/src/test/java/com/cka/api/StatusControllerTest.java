package com.cka.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.provider.ProviderChecks;
import com.cka.provider.ProviderChecks.State;
import com.cka.provider.ProviderHealth;
import com.cka.provider.capture.ContentListener;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.capture.PollingStatus;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.eventbus.EventBus;
import com.cka.provider.llm.LlmProvider;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.llm=test",
            "cka.provider.decision=test",
            "cka.provider.workitem=misspelt",
            "cka.api.allowed-origin=http://localhost:3999"
        })
@Import(TestProviders.class)
@DisplayName("Provider status is answered at once, and asking for it costs nothing")
class StatusControllerTest {

    /** The model never answers, as an unresponsive vendor does not for minutes. */
    private static final CountDownLatch NEVER = new CountDownLatch(1);

    private static final AtomicInteger CALLS = new AtomicInteger();

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private DecisionProvider decisions;

    @DynamicPropertySource
    static void ownFiles(DynamicPropertyRegistry registry) throws IOException {
        var folder = Files.createTempDirectory("cka-status-test");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + folder.resolve("cka.db"));
        Files.createDirectory(folder.resolve("vault"));
        registry.add("cka.vault.path", () -> folder.resolve("vault").toString());
    }

    @TestConfiguration
    static class AModelThatHangs {

        @Bean
        LlmProvider hangingModel() {
            var model = mock(LlmProvider.class);
            when(model.checkHealth()).thenAnswer(_ -> {
                CALLS.incrementAndGet();
                NEVER.await();
                return ProviderHealth.up("unreachable");
            });
            return model;
        }

        @Bean
        EventBus workingBus() {
            var bus = mock(EventBus.class);
            when(bus.checkHealth()).thenReturn(ProviderHealth.up("the bus"));
            return bus;
        }

        @Bean
        ContentListener workingCapture() {
            var capture = mock(ContentListener.class);
            when(capture.checkHealth()).thenReturn(ProviderHealth.up("the folder"));
            return capture;
        }

        @Bean
        DecisionProvider paidDecisions() {
            var decisions = mock(DecisionProvider.class);
            when(decisions.checkIsPaid()).thenReturn(true);
            return decisions;
        }
    }

    @Test
    @DisplayName("While a provider hangs, a hundred requests are all answered, and cost no call to any provider")
    void aHangingProviderHoldsNobodyUp() throws Exception {
        await().untilAsserted(() -> assertThat(CALLS).hasValue(1));
        for (var i = 0; i < 100; i++) {
            assertThat(ask().statusCode()).isEqualTo(200);
        }

        await().atMost(Duration.ofSeconds(8))
                .untilAsserted(() -> assertThat(ask().body())
                        .contains("\"capability\":\"llm\",\"state\":\"DOWN\",\"detail\":\"No answer in 5 seconds\""));
        var reply = json.readTree(ask().body());
        assertThat(reply.path("providers").valueStream())
                .extracting(it -> it.path("capability").asString() + " "
                        + it.path("state").asString())
                .containsExactly(
                        "capture UP",
                        "knowledge UP",
                        "llm DOWN",
                        "decision DOWN",
                        "workitem DOWN",
                        "eventbus UP",
                        "audit UP");
        assertThat(reply.at("/providers/0/detail").asString()).isEqualTo("the folder");
        assertThat(reply.at("/providers/3/detail").asString()).isEqualTo("Not checked yet");
        assertThat(reply.at("/providers/3/checkedAt").isNull()).isTrue();
        assertThat(reply.at("/providers/4/detail").asString()).startsWith("CKA_PROVIDER_WORKITEM names a provider");
        assertThat(reply.at("/providers/5/detail").asString()).isEqualTo("the bus");
        assertThat(reply.path("polling").isNull()).isTrue();
        assertThat(ask().body()).doesNotContain("pipeline");
        assertThat(ask().headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3999");
        assertThat(CALLS).hasValue(1);
        verify(decisions, never()).checkHealth();
    }

    @Test
    @DisplayName("The reply is exactly what the example JSON says")
    void theContractHolds() throws IOException {
        var checks = mock(ProviderChecks.class);
        var watcher = mock(FolderWatcher.class);
        var checkedAt = Instant.parse("2026-12-22T10:05:00Z");
        when(watcher.status()).thenReturn(new PollingStatus(42, 2, Instant.parse("2026-12-22T10:05:30Z")));
        when(checks.latest())
                .thenReturn(List.of(
                        new ProviderChecks.Status("capture", State.UP, "Can read the folder", checkedAt),
                        new ProviderChecks.Status("knowledge", State.UP, "Can write to the vault", checkedAt),
                        new ProviderChecks.Status("llm", State.UP, "The model answered", checkedAt),
                        new ProviderChecks.Status("decision", State.OFF, "Not configured", null),
                        new ProviderChecks.Status("workitem", State.DOWN, "GitHub answered 502", checkedAt),
                        new ProviderChecks.Status("eventbus", State.UP, "Connected", checkedAt),
                        new ProviderChecks.Status("audit", State.UP, "Connected", checkedAt)));

        var reply = new StatusController(checks, only(watcher)).status();

        assertThat(json.readTree(json.writeValueAsString(reply)))
                .isEqualTo(json.readTree(new ClassPathResource("api/status.json").getInputStream()));
    }

    private static ObjectProvider<FolderWatcher> only(FolderWatcher watcher) {
        return new ObjectProvider<>() {
            @Override
            public FolderWatcher getIfAvailable() {
                return watcher;
            }
        };
    }

    private HttpResponse<String> ask() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/status"))
                .header("Origin", "http://localhost:3999")
                .timeout(Duration.ofSeconds(2))
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }
}
