package com.cka.provider;

import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What one pipeline uses to handle an event: one version of its settings, and the providers built from
 * them. A provider is {@code null} when its setting is {@code none}.
 */
public record ProviderSet(
        LlmProvider llm,
        KnowledgeProvider knowledge,
        DecisionProvider decision,
        WorkItemProvider workItems,
        PipelineSettings settings) {

    /** Each of the four, {@code null} included, by the last word of the setting that chooses it. */
    public Map<String, Provider> byCapability() {
        var four = new LinkedHashMap<String, Provider>();
        four.put("knowledge", knowledge);
        four.put("llm", llm);
        four.put("decision", decision);
        four.put("workitem", workItems);
        return four;
    }

    /** @param setting what a person would change, so that the reason an event failed says what to do */
    public static <P extends Provider> P required(P provider, String setting) {
        if (provider == null) {
            throw new IllegalStateException("There is no provider for this step: " + setting + " is none");
        }
        return provider;
    }
}
