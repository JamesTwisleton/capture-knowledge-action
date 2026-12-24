package com.cka.config;

import com.cka.provider.PipelineProviders;
import com.cka.provider.Provider;
import com.cka.provider.ProviderFactory;
import com.cka.provider.ProviderSet;
import com.cka.provider.UnknownProvider;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.Locale;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Builds the one pipeline's providers from the settings, once. T25-2 and T25-3 let them change. */
@Slf4j
@Configuration
class ProvidersConfiguration {

    @Bean
    PipelineProviders pipelineProviders(
            Environment settings,
            ObjectProvider<ProviderFactory<LlmProvider>> llm,
            ObjectProvider<ProviderFactory<KnowledgeProvider>> knowledge,
            ObjectProvider<ProviderFactory<DecisionProvider>> decision,
            ObjectProvider<ProviderFactory<WorkItemProvider>> workItems) {
        var chosen = new ProviderSet(
                chosen(LlmProvider.class, "llm", llm, settings),
                chosen(KnowledgeProvider.class, "knowledge", knowledge, settings),
                chosen(DecisionProvider.class, "decision", decision, settings),
                chosen(WorkItemProvider.class, "workitem", workItems, settings));
        return pipelineId -> {
            if (!pipelineId.equals(PipelineConfiguration.PIPELINE_ID)) {
                throw new IllegalStateException("There is no pipeline called " + pipelineId);
            }
            return chosen;
        };
    }

    /**
     * {@code null} for none. A provider that is known but cannot be built stops CKA from starting, because
     * a missing credential is the likely reason and the person who left it out is there to read it.
     */
    private static <P extends Provider> P chosen(
            Class<P> type, String capability, ObjectProvider<ProviderFactory<P>> factories, Environment settings) {
        var name = settings.getProperty("cka.provider." + capability, "").strip();
        if (name.isEmpty() || name.equalsIgnoreCase("none")) {
            return null;
        }
        return factories.stream()
                .filter(factory -> factory.name().equalsIgnoreCase(name))
                .findFirst()
                .map(factory -> factory.create().apply(settings))
                .orElseGet(() -> {
                    // Not what it does say: a key pasted on the wrong line would be in every log and failure.
                    var reason = "CKA_PROVIDER_" + capability.toUpperCase(Locale.ROOT)
                            + " names a provider that CKA does not have. It can be none, or one of: "
                            + factories.stream()
                                    .map(ProviderFactory::name)
                                    .sorted()
                                    .collect(Collectors.joining(", "));
                    log.warn("Every meeting that reaches this step will fail: {}", reason);
                    return UnknownProvider.of(type, reason);
                });
    }
}
