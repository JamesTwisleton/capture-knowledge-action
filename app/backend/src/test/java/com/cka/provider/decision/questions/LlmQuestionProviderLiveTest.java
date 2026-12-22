package com.cka.provider.decision.questions;

import dev.langchain4j.model.anthropic.AnthropicChatModel;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Built like {@code AnthropicChatModelConfiguration} builds it, on the model CKA ships with. */
@EnabledIfEnvironmentVariable(named = "LLM_API_KEY", matches = ".+")
class LlmQuestionProviderLiveTest extends LiveQuestions {

    @Override
    QuestionProvider provider() {
        return new LlmQuestionProvider(AnthropicChatModel.builder()
                .apiKey(System.getenv("LLM_API_KEY"))
                .modelName("claude-sonnet-5")
                .maxTokens(8192)
                .build());
    }
}
