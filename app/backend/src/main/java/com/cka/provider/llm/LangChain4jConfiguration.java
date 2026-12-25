package com.cka.provider.llm;

import com.cka.provider.ProviderFactory;
import com.cka.provider.prompt.PromptStore;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertyResolver;

/**
 * {@link LangChain4jLlmProvider}, and the one vendor behind it: Claude.
 *
 * <p>Gemini, OpenAI and a local Ollama model are all {@link ChatModel}s in LangChain4j, so another vendor
 * is a dependency and a case in {@link #connect}, chosen by {@code cka.llm.vendor}. The provider never
 * learns which it got, and asks the model itself for the attribution it records.
 */
@Configuration
class LangChain4jConfiguration {

    @Bean
    ProviderFactory<LlmProvider> langChain4j(ChatModels models, ObjectProvider<PromptStore> prompts) {
        return new ProviderFactory<>(
                "langchain4j", settings -> new LangChain4jLlmProvider(models.create(settings), prompts.getObject()));
    }

    @Bean
    ChatModels chatModels() {
        return LangChain4jConfiguration::connect;
    }

    private static ChatModel connect(PropertyResolver settings) {
        if (!"anthropic".equalsIgnoreCase(settings.getProperty("cka.llm.vendor"))) {
            throw new IllegalStateException("LLM_VENDOR names a vendor CKA cannot reach. It can be: anthropic");
        }
        var apiKey = settings.getProperty("cka.llm.api-key");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("No LLM API key: put it in app/data/secrets/cka.llm.api-key. "
                    + "Without it there is nothing to summarise with — set "
                    + "CKA_PROVIDER_LLM=none to start the stack without an LLM provider at all.");
        }
        // A stray line ending is common in a file.
        var key = apiKey.strip();
        if (!key.matches("[!-~]+")) {
            // Checked here because the HTTP client's own complaint about a bad header quotes the whole value.
            throw new IllegalStateException(
                    "The LLM API key (app/data/secrets/cka.llm.api-key, or LLM_API_KEY in app/.env) "
                            + "has a character in it that no key has.");
        }
        var claude = AnthropicChatModel.builder()
                .apiKey(key)
                // The exact ID, which is recorded against every summary for the audit trail.
                .modelName(settings.getProperty("cka.llm.model", "claude-sonnet-5"))
                .maxTokens(settings.getProperty("cka.llm.max-tokens", Integer.class, 8192))
                // Generous, because summarising a 40-minute transcript is not a quick call.
                .timeout(Duration.ofSeconds(settings.getProperty("cka.llm.timeout-seconds", Long.class, 180L)))
                .listeners(new ModelCalls())
                .build();
        return withoutRepeating(key, claude);
    }

    /** The same model, whose errors never hold the key: a vendor may quote the one it refused. */
    static ChatModel withoutRepeating(String key, ChatModel model) {
        return (ChatModel) Proxy.newProxyInstance(
                ChatModel.class.getClassLoader(), new Class<?>[] {ChatModel.class}, (_, method, args) -> {
                    try {
                        return method.invoke(model, args);
                    } catch (InvocationTargetException e) {
                        var error = e.getCause();
                        var everything = new StringWriter();
                        error.printStackTrace(new PrintWriter(everything));
                        if (everything.toString().contains(key)) {
                            // This type, because its name is what a person sees when a summary fails.
                            throw new AuthenticationException("The answer repeated the key, so it is not shown: "
                                    + error.getClass().getSimpleName());
                        }
                        throw error;
                    }
                });
    }
}
