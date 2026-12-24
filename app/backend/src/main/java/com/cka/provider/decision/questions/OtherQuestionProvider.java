package com.cka.provider.decision.questions;

import com.cka.provider.decision.DecisionProvider;
import com.cka.provider.decision.QuestionDecisionProvider;
import dev.langchain4j.model.chat.ChatModel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The question provider that is not selected, if it is set up all the same, so that a person can send it a
 * meeting the selected one could not judge (T17). It is not a {@link QuestionProvider} bean, because there
 * must be one of those.
 */
@Component
@RequiredArgsConstructor
public class OtherQuestionProvider {

    private final Environment settings;
    private final ObjectProvider<ChatModel> chat;

    /**
     * @param name     what {@code CKA_PROVIDER_DECISION} calls it, or {@code null} if there is none
     * @param provider {@code null} if there is none
     * @param whyNot   why there is none, for a person to read, or {@code null}
     */
    public record Other(String name, DecisionProvider provider, String whyNot) {}

    public Other find() {
        var selected = settings.getProperty("cka.provider.decision", "none");
        if (selected.equalsIgnoreCase("jev")) {
            var model = chat.getIfAvailable();
            return model == null
                    ? none("No other decision provider is set up. The LLM needs CKA_PROVIDER_LLM")
                    : new Other("langchain4j", new QuestionDecisionProvider(new LlmQuestionProvider(model)), null);
        }
        try {
            return new Other("jev", new QuestionDecisionProvider(new JevQuestionProvider(settings)), null);
        } catch (IllegalStateException noKey) {
            return none("No other decision provider is set up. Jev needs TYPESAFE_API_KEY");
        }
    }

    private static Other none(String whyNot) {
        return new Other(null, null, whyNot);
    }
}
