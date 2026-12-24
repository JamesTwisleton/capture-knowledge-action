package com.cka.provider;

import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;

/** The providers one pipeline uses to handle an event. Each is {@code null} when its setting is {@code none}. */
public record ProviderSet(
        LlmProvider llm, KnowledgeProvider knowledge, DecisionProvider decision, WorkItemProvider workItems) {

    /** @param setting what a person would change, so that the reason an event failed says what to do */
    public static <P extends Provider> P required(P provider, String setting) {
        if (provider == null) {
            throw new IllegalStateException("There is no provider for this step: " + setting + " is none");
        }
        return provider;
    }
}
