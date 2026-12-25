package com.cka.testsupport;

import com.cka.provider.PipelineSettings;
import java.util.Map;
import org.springframework.mock.env.MockEnvironment;

/** The settings of a {@code ProviderSet}, for a test that builds one itself. */
public final class TestSettings {

    private TestSettings() {}

    /** With the trigger phrase that the test meetings use. */
    public static PipelineSettings rules(int maxAutomaticComments, boolean includeExcerpt) {
        return rules("for the rubber duck", maxAutomaticComments, includeExcerpt);
    }

    public static PipelineSettings rules(String triggerPhrase, int maxAutomaticComments, boolean includeExcerpt) {
        return PipelineSettings.from(environment(triggerPhrase, maxAutomaticComments, includeExcerpt), Map.of());
    }

    /** With a comment on each ticket CKA closes. */
    public static PipelineSettings explainingCloses(boolean includeExcerpt, boolean includeApprover) {
        return PipelineSettings.from(
                environment("for the rubber duck", 10, includeExcerpt)
                        .withProperty("cka.comment.on-close", "true")
                        .withProperty("cka.comment.include-approver", "" + includeApprover),
                Map.of());
    }

    private static MockEnvironment environment(String triggerPhrase, int maxAutomaticComments, boolean includeExcerpt) {
        return new MockEnvironment()
                .withProperty("cka.decision.trigger-phrase", triggerPhrase)
                .withProperty("cka.decision.max-automatic-comments", "" + maxAutomaticComments)
                .withProperty("cka.comment.include-excerpt", "" + includeExcerpt);
    }
}
