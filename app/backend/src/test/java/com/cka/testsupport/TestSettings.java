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
        return PipelineSettings.from(
                new MockEnvironment()
                        .withProperty("cka.decision.trigger-phrase", triggerPhrase)
                        .withProperty("cka.decision.max-automatic-comments", "" + maxAutomaticComments)
                        .withProperty("cka.comment.include-excerpt", "" + includeExcerpt),
                Map.of());
    }
}
