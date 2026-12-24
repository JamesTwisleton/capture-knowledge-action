package com.cka.provider.decision.questions;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Reads the shipped {@code application.yaml}, and no variable of the machine it runs on. */
@DisplayName("Jev is reached with the settings CKA ships and the ones a person changes")
class QuestionProviderWiringTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(it -> it.getEnvironment().getPropertySources().remove("systemEnvironment"))
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    @DisplayName("Jev as shipped is TypeSafe's own server, and one version, not a name that moves")
    void jevAsShipped() {
        context.run(it -> {
            var shipped = it.getEnvironment();
            assertThat(shipped.getProperty("cka.jev.url")).isEqualTo("https://api.typesafe.ai");
            assertThat(shipped.getProperty("cka.jev.model")).matches("jev-\\d+\\.\\d+\\.\\d+");
            assertThat(shipped.getProperty("cka.jev.timeout-seconds")).isEqualTo("10");
        });
    }

    @Test
    @DisplayName("Jev is called at the configured address, with the configured version and timeout")
    void jevUsesItsSettings() throws IOException {
        try (var server = new FakeModelServer()) {
            server.delay = Duration.ofSeconds(2);
            server.willReturn(200, "{\"answers\": {\"q1\": {\"noul\": 1}}}");
            var startedAt = System.nanoTime();

            context.withPropertyValues(
                            "cka.provider.decision=jev",
                            "TYPESAFE_API_KEY=a-key",
                            "JEV_MODEL=jev-9.9.9",
                            "JEV_TIMEOUT_SECONDS=1",
                            "cka.jev.url=" + server.url())
                    .run(it -> assertThat(new QuestionsConfiguration()
                                    .askingJev()
                                    .create()
                                    .apply(it.getEnvironment())
                                    .checkHealth()
                                    .detail())
                            .contains("HttpTimeoutException"));

            assertThat(server.requests).hasSize(3);
            assertThat(server.requests.getFirst().body().path("model").asString())
                    .isEqualTo("jev-9.9.9");
            assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                    .as("three timeouts, and waits of 0.5 and 1 second")
                    .isGreaterThanOrEqualTo(Duration.ofMillis(4500));
        }
    }
}
