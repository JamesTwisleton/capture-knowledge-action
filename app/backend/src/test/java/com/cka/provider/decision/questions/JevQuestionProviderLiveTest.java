package com.cka.provider.decision.questions;

import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;

/** Built from {@code application.yaml}, so this is the URL, version and timeout CKA ships with. */
class JevQuestionProviderLiveTest extends LiveQuestions {

    @Override
    QuestionProvider provider() {
        key("TYPESAFE_API_KEY");
        var shipped = new StandardEnvironment();
        ConfigDataEnvironmentPostProcessor.applyTo(shipped);
        return new JevQuestionProvider(shipped);
    }
}
