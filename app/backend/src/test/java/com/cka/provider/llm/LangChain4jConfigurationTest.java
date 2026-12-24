package com.cka.provider.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** No model is called: building one sends nothing. */
@DisplayName("The connection to the LLM follows the settings and never repeats the key")
class LangChain4jConfigurationTest {

    private static final String KEY = "synthetic-key";

    @Test
    @DisplayName("The configured model and length are what is asked for")
    void followsTheSettings() {
        var settings = new MockEnvironment()
                .withProperty("cka.llm.vendor", "anthropic")
                // As an editor leaves it.
                .withProperty("cka.llm.api-key", KEY + "\n")
                .withProperty("cka.llm.model", "claude-test")
                .withProperty("cka.llm.max-tokens", "123");

        var model = new LangChain4jConfiguration().chatModels().create(settings);
        var asked = model.defaultRequestParameters();

        assertThat(asked.modelName()).isEqualTo("claude-test");
        assertThat(asked.maxOutputTokens()).isEqualTo(123);
        assertThat(model).as("wrapped, so that it cannot repeat the key").isNotInstanceOf(AnthropicChatModel.class);
    }

    @Test
    @DisplayName("An error that repeats the key is replaced, and any other is passed on")
    void theKeyIsNotRepeated() {
        var vendor = mock(ChatModel.class);
        var tooMany = new RateLimitException("slow down");
        when(vendor.chat("hello"))
                .thenThrow(new InvalidRequestException("refused", new IllegalStateException("bad key " + KEY)))
                .thenThrow(tooMany);
        var model = LangChain4jConfiguration.withoutRepeating(KEY, vendor);

        assertThatThrownBy(() -> model.chat("hello"))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("InvalidRequestException")
                .satisfies(error -> assertThat(Throwables.getStackTrace(error)).doesNotContain(KEY));
        assertThatThrownBy(() -> model.chat("hello")).isSameAs(tooMany);
    }
}
