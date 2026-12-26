package com.cka.provider.decision.questions;

import com.cka.provider.ProviderFactory;
import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.llm.ChatModels;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.PropertyResolver;
import org.springframework.stereotype.Component;

/**
 * The question provider that is not selected, if it is set up all the same, so that a person can send it a
 * meeting the selected one could not judge (T17).
 */
@Component
@RequiredArgsConstructor
public class OtherQuestionProvider {

    private final ChatModels models;

    /**
     * @param name     what {@code CKA_PROVIDER_DECISION} calls it, or {@code null} if there is none
     * @param provider {@code null} if there is none
     * @param whyNot   why there is none, for a person to read, or {@code null}
     */
    public record Other(String name, DecisionProvider provider, String whyNot) {}

    /** @param settings those in use now */
    public Other find(PropertyResolver settings) {
        var selected = settings.getProperty("cka.provider.decision", "none");
        var factories = new QuestionsConfiguration();
        return selected.equalsIgnoreCase("jev")
                ? build(factories.askingTheLlm(models), settings, "The LLM needs CKA_PROVIDER_LLM")
                : build(factories.askingJev(), settings, "Jev needs TYPESAFE_API_KEY");
    }

    private Other build(ProviderFactory<DecisionProvider> other, PropertyResolver settings, String needs) {
        try {
            return new Other(other.name(), other.create().apply(settings), null);
        } catch (IllegalStateException notSetUp) {
            return new Other(null, null, "No other decision provider is set up. " + needs);
        }
    }
}
