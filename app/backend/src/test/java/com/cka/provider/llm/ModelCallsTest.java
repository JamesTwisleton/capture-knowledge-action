package com.cka.provider.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("Calls to the LLM are counted, with their failures and tokens, and without the model's name")
class ModelCallsTest {

    private final SimpleMeterRegistry counted = new SimpleMeterRegistry();

    @BeforeEach
    void count() {
        Metrics.addRegistry(counted);
    }

    @AfterEach
    void stopCounting() {
        Metrics.removeRegistry(counted);
    }

    @Test
    @DisplayName("An answer gives its time and its tokens")
    void anAnswer() {
        model(() -> answer(FinishReason.STOP)).chat("hello");

        assertThat(calls("none")).isEqualTo(1);
        assertThat(tokens("input")).isEqualTo(277);
        assertThat(tokens("output")).isEqualTo(20);
    }

    @Test
    @DisplayName("A refusal, which LangChain4j calls OTHER, is a failure, and its tokens were still used")
    void aRefusal() {
        model(() -> answer(FinishReason.OTHER)).chat("hello");

        assertThat(calls("OTHER")).isEqualTo(1);
        assertThat(tokens("input")).isEqualTo(277);
    }

    @Test
    @DisplayName("An error is counted by its kind, and nothing it says is a label")
    void anError() {
        assertThat(catchThrowable(() -> model(() -> {
                            throw new RateLimitException("bad key sk-secret");
                        })
                        .chat("hello")))
                .isNotNull();

        assertThat(calls("RateLimitException")).isEqualTo(1);
        assertThat(counted.getMetersAsString()).doesNotContain("sk-secret").doesNotContain("claude-pasted-key");
    }

    @Test
    @DisplayName("The model CKA connects to is counted")
    void theRealConnectionIsCounted() {
        var settings = new MockEnvironment()
                .withProperty("cka.llm.vendor", "anthropic")
                .withProperty("cka.llm.api-key", "synthetic-key");

        assertThat(new LangChain4jConfiguration().chatModels().create(settings).listeners())
                .hasOnlyElementsOfType(ModelCalls.class)
                .hasSize(1);
    }

    private static ChatResponse answer(FinishReason end) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from("hi"))
                .modelName("claude-pasted-key")
                .tokenUsage(new TokenUsage(277, 20))
                .finishReason(end)
                .build();
    }

    private static ChatModel model(Supplier<ChatResponse> answer) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return answer.get();
            }

            @Override
            public List<ChatModelListener> listeners() {
                return List.of(new ModelCalls());
            }

            @Override
            public ModelProvider provider() {
                return ModelProvider.ANTHROPIC;
            }
        };
    }

    private long calls(String error) {
        return counted.get("cka.model.calls")
                .tags("vendor", "anthropic", "error", error)
                .timer()
                .count();
    }

    private double tokens(String direction) {
        return counted.get("cka.model.tokens")
                .tags("vendor", "anthropic", "direction", direction)
                .counter()
                .count();
    }
}
