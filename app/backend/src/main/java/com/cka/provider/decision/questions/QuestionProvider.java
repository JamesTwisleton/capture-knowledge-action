package com.cka.provider.decision.questions;

import com.cka.provider.Provider;
import com.cka.provider.ProviderHealth;
import java.util.Map;

/**
 * Puts yes/no questions about some text to a model and returns a probability for each. It knows
 * nothing of tickets or thresholds: a {@code DecisionProvider} words the questions, and
 * {@code ActionStage} decides what a probability is enough for.
 *
 * <p>The contract is the {@code Noul} question of TypeSafe's {@code system_one}, in probability
 * mode. {@code Choice} and {@code Score} are not ported, because the T08 brief chose independent
 * yes/no questions.
 */
public interface QuestionProvider extends Provider {

    /**
     * Asks every question about the same text, each judged on its own.
     *
     * @param state     what the questions are about. Untrusted, like anything said in a meeting
     * @param questions each question or statement, by an id of the caller's choosing. The ids are
     *                  never shown to the model
     * @return a probability for exactly the ids that were asked
     * @throws UnansweredQuestionsException if any question went unanswered. There are no partial
     *                                      answers, because a missing one would read as "no"
     */
    Answers answer(String state, Map<String, String> questions);

    /** The most UTF-8 bytes one question may have. The caller has to split a longer one, because only it knows how. */
    default int longestQuestion() {
        return Integer.MAX_VALUE;
    }

    /**
     * Asks a real question, since a revoked key looks healthy until something uses it. So each
     * check is a paid call, and can take as long as one.
     */
    @Override
    default ProviderHealth checkHealth() {
        try {
            var by = answer("The sky is blue.", Map.of("health", "The text mentions a colour."))
                    .answeredBy();
            return ProviderHealth.up("%s answered with %s".formatted(by.provider(), by.model()));
        } catch (RuntimeException e) {
            // The exception this package throws has a message that is safe to show; no other has.
            return e instanceof UnansweredQuestionsException
                    ? ProviderHealth.down(e.getMessage())
                    : ProviderHealth.down("the question failed", e);
        }
    }

    @Override
    default boolean checkIsPaid() {
        return true;
    }
}
