package com.cka.provider.knowledge;

import com.cka.provider.ProviderFactory;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ConfluenceConfiguration {

    private static final String SETTINGS = "cka.knowledge.confluence.";

    @Bean
    ProviderFactory<KnowledgeProvider> confluence(Clock clock) {
        return new ProviderFactory<>(
                "confluence",
                settings -> new ConfluenceKnowledgeProvider(
                        settings.getRequiredProperty(SETTINGS + "api-url"),
                        settings.getRequiredProperty(SETTINGS + "cloud-id"),
                        settings.getRequiredProperty(SETTINGS + "space-key"),
                        settings.getRequiredProperty(SETTINGS + "email"),
                        settings.getRequiredProperty(SETTINGS + "token"),
                        new ConfluencePage(
                                settings.getRequiredProperty(SETTINGS + "include-transcript", Boolean.class)),
                        settings.getRequiredProperty(SETTINGS + "recapture-deleted-pages", Boolean.class),
                        clock));
    }
}
