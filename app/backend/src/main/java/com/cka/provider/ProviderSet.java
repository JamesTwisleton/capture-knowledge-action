package com.cka.provider;

import com.cka.provider.capture.ContentListener;
import com.cka.provider.capture.FolderWatcher;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.knowledge.KnowledgeProvider;
import com.cka.provider.llm.LlmProvider;
import com.cka.provider.workitem.WorkItemProvider;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What one pipeline uses to handle an event: one version of its settings, and the providers built from
 * them. A provider is {@code null} when its setting is {@code none}.
 */
public record ProviderSet(
        ContentListener capture,
        LlmProvider llm,
        KnowledgeProvider knowledge,
        DecisionProvider decision,
        WorkItemProvider workItems,
        PipelineSettings settings) {

    /** Each of the five, {@code null} included, by the last word of the setting that chooses it. */
    public Map<String, Provider> byCapability() {
        var five = new LinkedHashMap<String, Provider>();
        five.put("capture", capture);
        five.put("knowledge", knowledge);
        five.put("llm", llm);
        five.put("decision", decision);
        five.put("workitem", workItems);
        return five;
    }

    /** What watches a folder, if that is how this pipeline captures. */
    public Optional<FolderWatcher> watcher() {
        return capture instanceof FolderWatcher watcher ? Optional.of(watcher) : Optional.empty();
    }

    /** @param setting what a person would change, so that the reason an event failed says what to do */
    public static <P extends Provider> P required(P provider, String setting) {
        if (provider == null) {
            throw new IllegalStateException("There is no provider for this step: " + setting + " is none");
        }
        return provider;
    }
}
