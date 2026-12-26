package com.cka.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import com.cka.core.CapturedContent;
import com.cka.core.ChainId;
import com.cka.core.Provenance;
import com.cka.core.Summary;
import com.cka.core.event.ContentCaptured;
import com.cka.pipeline.FailedSteps;
import com.cka.provider.ProviderHealth;
import com.cka.provider.eventbus.FailedEvents;
import com.cka.provider.llm.LlmProvider;
import com.cka.testsupport.Browser;
import com.cka.testsupport.InMemoryEventBus;
import com.cka.testsupport.TestProviders;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** What Prometheus gets, read over HTTP from CKA as it is wired. Every test shares the counters, so none assumes 0. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "cka.provider.eventbus=none",
            "cka.provider.llm=test",
            "cka.access.local-password=made-up-for-this-test",
            "cka.api.allowed-origin=" + Browser.FRONT_END,
            "cka.metrics.key=" + MetricsTest.KEY
        })
@Import(TestProviders.class)
@DisplayName("An operator can see how CKA is doing, and nothing about any meeting")
class MetricsTest {

    static final String KEY = "made-up-for-this-test-0123456789";

    /** In everything a meeting, a person or a failure can carry. */
    private static final String PRIVATE = "Hollyhock";

    @TempDir
    private static Path directory;

    @TestConfiguration
    static class ABus {
        @Bean
        InMemoryEventBus bus() {
            return new InMemoryEventBus();
        }

        @Bean
        Model model() {
            return new Model();
        }
    }

    /** Not a mock: CKA checks it on another thread, and a check while a mock is being told what to do spoils that. */
    static class Model implements LlmProvider {
        private volatile Supplier<Summary> answer;

        @Override
        public Summary summarise(CapturedContent content) {
            return answer.get();
        }

        @Override
        public ProviderHealth checkHealth() {
            return ProviderHealth.up("fine");
        }
    }

    @Autowired
    private Model llm;

    @LocalServerPort
    private int port;

    @Autowired
    private InMemoryEventBus bus;

    @Autowired
    private FailedEvents failed;

    @Autowired
    private FailedSteps steps;

    @DynamicPropertySource
    static void files(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("cka.db"));
        registry.add("cka.vault.path", directory::toString);
        registry.add("cka.backup.marker", () -> directory.resolve("backed-up").toString());
    }

    @BeforeEach
    void aWorkingModel() {
        llm.answer = () -> Summary.builder()
                .text(PRIVATE)
                .producedBy(new Provenance("test", PRIVATE))
                .promptVersion(1)
                .build();
    }

    @Test
    @DisplayName("How many meetings got how far, and how long each step took")
    void stepsAreTimed() {
        var summarised = value("cka_events_published_total{event=\"ContentSummarised\"}");
        var stored = value("cka_step_seconds_count{error=\"none\",step=\"knowledge\"}");

        bus.publish(meeting());

        assertThat(value("cka_step_seconds_count{error=\"none\",step=\"knowledge\"}"))
                .isEqualTo(stored + 1);
        assertThat(value("cka_step_seconds_sum{error=\"none\",step=\"knowledge\"}"))
                .isPositive();
        assertThat(value("cka_events_published_total{event=\"ContentSummarised\"}"))
                .isEqualTo(summarised + 1);
    }

    @Test
    @DisplayName("How many are being handled at this moment")
    void theOneBeingHandledIsSeen() throws InterruptedException {
        var asked = new CountDownLatch(1);
        var answered = new CompletableFuture<Void>();
        var working = llm.answer;
        llm.answer = () -> {
            asked.countDown();
            answered.join();
            return working.get();
        };

        var step = Thread.startVirtualThread(() -> bus.publish(meeting()));
        asked.await();

        assertThat(value("cka_step_active_seconds_count{step=\"summarise\"}")).isEqualTo(1);
        answered.complete(null);
        step.join();
        assertThat(value("cka_step_active_seconds_count{step=\"summarise\"}")).isZero();
    }

    @Test
    @DisplayName("What failed and waits for a person, and a retry that works")
    void failuresAreCounted() {
        llm.answer = () -> {
            throw new IllegalStateException(PRIVATE);
        };
        var before = value("cka_step_seconds_count{error=\"IllegalStateException\",step=\"summarise\"}");
        var meeting = meeting();
        fail(meeting);

        assertThat(value("cka_step_seconds_count{error=\"IllegalStateException\",step=\"summarise\"}"))
                .isEqualTo(before + 1);
        eventually("cka_events_failed{step=\"summarise\"}", 1);

        aWorkingModel();
        var worked = value("cka_step_seconds_count{error=\"none\",step=\"summarise\"}");
        steps.retry(steps.open().getFirst().id(), PRIVATE);

        await().untilAsserted(() -> assertThat(value("cka_step_seconds_count{error=\"none\",step=\"summarise\"}"))
                .isEqualTo(worked + 1));
    }

    @Test
    @DisplayName("When each connection last worked, and none for one that is switched off")
    void connectionsAreDated() {
        await().untilAsserted(() ->
                assertThat(value("cka_connection_up{connection=\"knowledge\"}")).isEqualTo(1));
        assertThat(value("cka_connection_last_success_timestamp_seconds{connection=\"knowledge\"}"))
                .isBetween(
                        Instant.now().minusSeconds(300).getEpochSecond() * 1.0,
                        Instant.now().getEpochSecond() + 1.0);
        assertThat(scrape()).doesNotContain("connection=\"workitem\"");
    }

    @Test
    @DisplayName("When the last backup succeeded, and 0 before there was one")
    void theBackupIsDated() throws IOException {
        assertThat(value("cka_backup_last_success_timestamp_seconds")).isZero();

        Files.setLastModifiedTime(
                Files.createFile(directory.resolve("backed-up")), FileTime.from(Instant.ofEpochSecond(1_700_000_000)));

        assertThat(value("cka_backup_last_success_timestamp_seconds")).isEqualTo(1_700_000_000);
    }

    @Test
    @DisplayName("Nothing a meeting, a person or a failure holds is in any metric")
    void nothingPrivate() {
        bus.publish(meeting());
        llm.answer = () -> {
            throw new IllegalStateException(PRIVATE);
        };
        fail(meeting());
        var administrator = new Browser(port).signInAsLocal("made-up-for-this-test");
        administrator.get("/api/meetings/" + PRIVATE + "/note");
        administrator.get("/" + PRIVATE + "?title=" + PRIVATE);
        administrator.post("/api/prompts", "{\"contentType\":\"" + PRIVATE + "\",\"text\":\"" + PRIVATE + "\"}");
        new Browser(port).get("/" + PRIVATE);
        eventually("cka_events_failed{step=\"summarise\"}", 1);

        assertThat(scrape())
                .contains("http_server_requests")
                .doesNotContain(PRIVATE)
                .doesNotContain(System.getProperty("user.dir"))
                .doesNotContain(KEY);
    }

    @Test
    @DisplayName("The key reads the metrics and opens nothing else")
    void theKeyOpensOneThing() {
        assertThat(get("/actuator/prometheus", "Bearer " + KEY).statusCode()).isEqualTo(200);
        assertThat(get("/actuator/flyway", "Bearer " + KEY).statusCode()).isEqualTo(401);
        assertThat(get("/api/meetings", "Bearer " + KEY).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer ", "Bearer wrong", KEY, "Bearer " + KEY + "x", "Bearer null"})
    @DisplayName("Any other key is refused")
    void otherKeysAreRefused(String header) {
        assertThat(get("/actuator/prometheus", header).statusCode()).isEqualTo(401);
    }

    private static ContentCaptured meeting() {
        return ContentCaptured.builder()
                .pipelineId("default")
                .chainId(ChainId.next())
                .content(CapturedContent.builder()
                        .title(PRIVATE + " " + ChainId.next())
                        .contentType(PRIVATE)
                        .sourceUri("memory://" + PRIVATE)
                        .transcript(PRIVATE + ": the login bug is fixed.")
                        .build())
                .build();
    }

    /** Publishes a meeting, and keeps the failure as the real bus does. */
    private void fail(ContentCaptured meeting) {
        var error = catchThrowable(() -> bus.publish(meeting));
        assertThat(error).isNotNull();
        var properties = new MessageProperties();
        properties.setMessageId(meeting.chainId().toString());
        properties.setHeader("__TypeId__", "ContentCaptured");
        failed.add("summarise", new Message(new JsonMapper().writeValueAsBytes(meeting), properties), error);
    }

    /** Counted on a timer. */
    private void eventually(String metric, double atLeast) {
        await().atMost(Duration.ofSeconds(40))
                .untilAsserted(() -> assertThat(value(metric)).isGreaterThanOrEqualTo(atLeast));
    }

    /** @return 0 if there is no such line, as a counter has none before it first counts */
    private double value(String metric) {
        return Arrays.stream(scrape().split("\n"))
                .filter(line -> line.startsWith(metric + " "))
                .mapToDouble(line -> Double.parseDouble(line.substring(metric.length() + 1)))
                .findFirst()
                .orElse(0);
    }

    private String scrape() {
        return get("/actuator/prometheus", "Bearer " + KEY).body();
    }

    private HttpResponse<String> get(String path, String authorization) {
        try (var http = HttpClient.newHttpClient()) {
            return http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                            .header("Authorization", authorization)
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
