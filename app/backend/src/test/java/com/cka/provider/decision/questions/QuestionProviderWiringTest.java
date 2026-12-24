package com.cka.provider.decision.questions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.QuestionDecisionProvider;
import dev.langchain4j.model.chat.ChatModel;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Reads the shipped {@code application.yaml}, and no variable of the machine it runs on. */
@DisplayName("CKA_PROVIDER_DECISION chooses who answers the questions")
class QuestionProviderWiringTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(it -> it.getEnvironment().getPropertySources().remove("systemEnvironment"))
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(
                    LlmQuestionProvider.class, JevQuestionProvider.class, QuestionDecisionProvider.class);

    @ParameterizedTest
    @DisplayName("Nobody, as shipped, or when it is blank or says none")
    @ValueSource(strings = {"ignored=", "cka.provider.decision=", "cka.provider.decision=None"})
    void offByDefault(String setting) {
        context.withPropertyValues(setting)
                .run(it -> assertThat(it)
                        .hasNotFailed()
                        .doesNotHaveBean(QuestionProvider.class)
                        .doesNotHaveBean(DecisionProvider.class));
    }

    @Test
    @DisplayName("The model that summarises, with langchain4j")
    void langchain4j() {
        context.withPropertyValues("cka.provider.decision=langchain4j")
                .withBean(ChatModel.class, () -> mock(ChatModel.class))
                .run(it ->
                        assertThat(it).hasSingleBean(LlmQuestionProvider.class).hasSingleBean(DecisionProvider.class));
    }

    @Test
    @DisplayName("Without that model, startup fails and names the variable to set")
    void langchain4jNeedsAModel() {
        context.withPropertyValues("cka.provider.decision=langchain4j")
                .run(it -> assertThat(it).getFailure().hasStackTraceContaining("set CKA_PROVIDER_LLM=langchain4j too"));
    }

    @Test
    @DisplayName("Jev, with jev and a key")
    void jev() {
        context.withPropertyValues("cka.provider.decision=jev", "TYPESAFE_API_KEY=a-key")
                .run(it ->
                        assertThat(it).hasSingleBean(JevQuestionProvider.class).hasSingleBean(DecisionProvider.class));
    }

    @Test
    @DisplayName("The other one is found when it is set up too, and otherwise a person is told what it needs (T17)")
    void theOtherOne() {
        var both = context.withUserConfiguration(OtherQuestionProvider.class);
        var withModel = both.withBean(ChatModel.class, () -> mock(ChatModel.class));

        withModel
                .withPropertyValues("cka.provider.decision=langchain4j", "TYPESAFE_API_KEY=a-key")
                .run(it -> {
                    var other = it.getBean(OtherQuestionProvider.class).find();
                    assertThat(other.name()).isEqualTo("jev");
                    assertThat(other.provider()).extracting("questions").isInstanceOf(JevQuestionProvider.class);
                    assertThat(other.whyNot()).isNull();
                });
        withModel
                .withPropertyValues("cka.provider.decision=langchain4j")
                .run(it -> assertThat(it.getBean(OtherQuestionProvider.class).find())
                        .isEqualTo(new OtherQuestionProvider.Other(
                                null, null, "No other decision provider is set up. Jev needs TYPESAFE_API_KEY")));
        withModel
                .withPropertyValues("cka.provider.decision=Jev", "TYPESAFE_API_KEY=a-key")
                .run(it -> assertThat(
                                it.getBean(OtherQuestionProvider.class).find().name())
                        .isEqualTo("langchain4j"));
        both.withPropertyValues("cka.provider.decision=jev", "TYPESAFE_API_KEY=a-key")
                .run(it -> assertThat(it.getBean(OtherQuestionProvider.class).find())
                        .isEqualTo(new OtherQuestionProvider.Other(
                                null, null, "No other decision provider is set up. The LLM needs CKA_PROVIDER_LLM")));
    }

    @Test
    @DisplayName("A name nobody answers to stops the start, instead of leaving meetings unscored")
    void aNameNobodyAnswersTo() {
        context.withPropertyValues("cka.provider.decision=jevv")
                .run(it -> assertThat(it).getFailure().hasStackTraceContaining(QuestionProvider.class.getName()));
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
                    .run(it -> assertThat(it.getBean(QuestionProvider.class)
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

    @Test
    @DisplayName("Without a key, startup fails and names the variable to set")
    void jevNeedsAKey() {
        context.withPropertyValues("cka.provider.decision=jev", "TYPESAFE_API_KEY=")
                .run(it -> assertThat(it).getFailure().hasStackTraceContaining("needs TYPESAFE_API_KEY"));
    }
}
