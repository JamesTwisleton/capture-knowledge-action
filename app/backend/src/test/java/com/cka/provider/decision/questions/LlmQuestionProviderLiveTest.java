package com.cka.provider.decision.questions;

import dev.langchain4j.model.anthropic.AnthropicChatModel;

/** The model and token limit CKA ships with, on the real API. */
class LlmQuestionProviderLiveTest extends LiveQuestions {

    @Override
    QuestionProvider provider() {
        return new LlmQuestionProvider(AnthropicChatModel.builder()
                .apiKey(key("LLM_API_KEY"))
                .modelName("claude-sonnet-5")
                .maxTokens(8192)
                .build());
    }
}
