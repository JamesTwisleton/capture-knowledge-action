package com.cka.provider.decision.questions;

import com.cka.provider.ProviderFactory;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.QuestionDecisionProvider;
import com.cka.provider.llm.ChatModels;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Who can answer the questions behind each decision. */
@Configuration
class QuestionsConfiguration {

    @Bean
    ProviderFactory<DecisionProvider> askingTheLlm(ChatModels models) {
        return new ProviderFactory<>("langchain4j", settings -> {
            // Only none: a name that is wrong must not stop CKA from starting.
            if (ProviderFactory.isNone(settings.getProperty("cka.provider.llm"))) {
                throw new IllegalStateException("CKA_PROVIDER_DECISION=langchain4j asks the same model that "
                        + "summarises, and there is none: set CKA_PROVIDER_LLM=langchain4j too.");
            }
            return new QuestionDecisionProvider(new LlmQuestionProvider(models.create(settings)));
        });
    }

    @Bean
    ProviderFactory<DecisionProvider> askingJev() {
        return new ProviderFactory<>(
                "jev", settings -> new QuestionDecisionProvider(new JevQuestionProvider(settings)));
    }
}
