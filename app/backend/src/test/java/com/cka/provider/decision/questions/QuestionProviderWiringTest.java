package com.cka.provider.decision.questions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cka.provider.PipelineSettings;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

/** Reads the shipped {@code application.yaml}, and no variable of the machine it runs on. */
@DisplayName("Jev is reached with the settings CKA ships and the ones a person changes")
class QuestionProviderWiringTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(it -> it.getEnvironment().getPropertySources().remove("systemEnvironment"))
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @ParameterizedTest
    @DisplayName("The other one is found when it is set up too, and otherwise a person is told what it needs (T17)")
    @CsvSource({
        "langchain4j, langchain4j, a-key, jev,",
        "langchain4j, langchain4j, '',    ,            Jev needs TYPESAFE_API_KEY",
        "misspelt,    langchain4j, a-key, jev,",
        "Jev,         langchain4j, a-key, langchain4j,",
        "jev,         none,        a-key, ,            The LLM needs CKA_PROVIDER_LLM"
    })
    void theOtherOne(String selected, String llm, String jevKey, String name, String needs) {
        context.withPropertyValues(
                        "cka.provider.decision=" + selected, "cka.provider.llm=" + llm, "cka.jev.api-key=" + jevKey)
                .run(it -> {
                    var names = Map.of("llm", List.of("langchain4j"), "decision", List.of("langchain4j", "jev"));
                    var other = new OtherQuestionProvider(
                                    PipelineSettings.from(it.getEnvironment(), names), _ -> mock(ChatModel.class))
                            .find();

                    assertThat(other.name()).isEqualTo(name);
                    if (needs == null) {
                        assertThat(other.whyNot()).isNull();
                        assertThat(other.provider())
                                .extracting("questions")
                                .isInstanceOf(
                                        name.equals("jev") ? JevQuestionProvider.class : LlmQuestionProvider.class);
                    } else {
                        assertThat(other)
                                .isEqualTo(new OtherQuestionProvider.Other(
                                        null, null, "No other decision provider is set up. " + needs));
                    }
                });
    }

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
    @DisplayName("Decisions by langchain4j are asked of the LLM, and nobody else")
    void langchain4jAsksTheLlm() {
        var llm = mock(ChatModel.class);
        when(llm.chat(any(ChatRequest.class))).thenThrow(new IllegalStateException("the LLM was asked"));
        var settings = new MockEnvironment().withProperty("cka.provider.llm", "langchain4j");

        var decisions =
                new QuestionsConfiguration().askingTheLlm(_ -> llm).create().apply(settings);

        assertThat(decisions.checkHealth().up()).isFalse();
        verify(llm).chat(any(ChatRequest.class));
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
