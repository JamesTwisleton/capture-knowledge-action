package com.cka.testsupport;

import com.cka.provider.Provider;
import com.cka.provider.ProviderFactory;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Makes the name {@code test} choose the provider a test put in the context, usually with
 * {@code @MockitoBean}: import this and set, for example, {@code cka.provider.workitem=test}.
 */
@TestConfiguration
public class TestProviders {

    @Bean
    ProviderFactory<LlmProvider> testLlm(ObjectProvider<LlmProvider> own) {
        return named(own);
    }

    @Bean
    ProviderFactory<KnowledgeProvider> testKnowledge(ObjectProvider<KnowledgeProvider> own) {
        return named(own);
    }

    @Bean
    ProviderFactory<DecisionProvider> testDecision(ObjectProvider<DecisionProvider> own) {
        return named(own);
    }

    @Bean
    ProviderFactory<WorkItemProvider> testWorkItems(ObjectProvider<WorkItemProvider> own) {
        return named(own);
    }

    private static <P extends Provider> ProviderFactory<P> named(ObjectProvider<P> own) {
        return new ProviderFactory<>("test", _ -> own.getObject());
    }
}
