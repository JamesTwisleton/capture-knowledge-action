package com.cka.provider.decision.questions;

import java.time.Duration;

/** The version CKA ships with, on the real API. */
class JevQuestionProviderLiveTest extends LiveQuestions {

    @Override
    QuestionProvider provider() {
        return new JevQuestionProvider(
                "https://api.typesafe.ai",
                key("TYPESAFE_API_KEY"),
                "jev-1.16.0",
                Duration.ofSeconds(10),
                Duration.ofMillis(500));
    }
}
